import asyncio
from contextlib import asynccontextmanager
import json
from typing import Any, AsyncIterator, Protocol

import httpx

from app.core.config import Settings


class NvidiaClientError(Exception):
    code: str = "nvidia_error"
    status_code: int = 502

    def __init__(self, message: str, *, code: str | None = None, status_code: int | None = None) -> None:
        super().__init__(message)
        if code is not None:
            self.code = code
        if status_code is not None:
            self.status_code = status_code


class NvidiaConfigurationError(NvidiaClientError):
    code = "nvidia_not_configured"
    status_code = 503


class NvidiaTimeoutError(NvidiaClientError):
    code = "nvidia_timeout"
    status_code = 504


class NvidiaRateLimitError(NvidiaClientError):
    code = "nvidia_rate_limited"
    status_code = 429

    def __init__(self, message: str, retry_after_seconds: int | None = None) -> None:
        super().__init__(message)
        self.retry_after_seconds = retry_after_seconds


class NvidiaUpstreamError(NvidiaClientError):
    code = "nvidia_upstream_error"
    status_code = 502


class NvidiaMalformedResponseError(NvidiaClientError):
    code = "nvidia_malformed_response"
    status_code = 502


class NvidiaChatClient(Protocol):
    def stream_chat_completion(
        self,
        *,
        messages: list[dict[str, str]],
        temperature: float | None = None,
        max_tokens: int | None = None,
    ) -> AsyncIterator[str]: ...


def create_nvidia_http_client(
    settings: Settings,
    *,
    transport: httpx.AsyncBaseTransport | None = None,
) -> httpx.AsyncClient:
    timeout = httpx.Timeout(
        connect=settings.nvidia_connect_timeout_seconds,
        read=settings.nvidia_timeout_seconds,
        write=15.0,
        pool=10.0,
    )
    return httpx.AsyncClient(
        timeout=timeout,
        transport=transport,
        follow_redirects=False,
        limits=httpx.Limits(max_connections=100, max_keepalive_connections=20),
    )


class HttpxNvidiaClient:
    """Async OpenAI-compatible NVIDIA API client with shared connection pooling,
    strict timeouts, cancellation propagation, and sanitized error mapping.
    """

    def __init__(
        self,
        settings: Settings,
        *,
        http_client: httpx.AsyncClient | None = None,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self._settings = settings
        self._shared_client = http_client
        self._transport = transport

    @asynccontextmanager
    async def _borrow_client(self) -> AsyncIterator[httpx.AsyncClient]:
        if self._shared_client is not None and self._transport is None:
            yield self._shared_client
            return
        async with create_nvidia_http_client(
            self._settings, transport=self._transport
        ) as transient_client:
            yield transient_client

    async def stream_chat_completion(
        self,
        *,
        messages: list[dict[str, str]],
        temperature: float | None = None,
        max_tokens: int | None = None,
    ) -> AsyncIterator[str]:
        api_key = self._settings.get_nvidia_api_key()
        if not api_key:
            raise NvidiaConfigurationError(
                "NVIDIA API key is not configured on the backend."
            )

        url = f"{self._settings.nvidia_base_url}/chat/completions"
        payload: dict[str, Any] = {
            "model": self._settings.nvidia_model,
            "messages": messages,
            "temperature": (
                temperature if temperature is not None else self._settings.nvidia_temperature
            ),
            "max_tokens": (
                max_tokens if max_tokens is not None else self._settings.nvidia_max_tokens
            ),
            "stream": True,
        }
        if self._settings.nvidia_use_json_mode:
            payload["response_format"] = {"type": "json_object"}

        headers = {
            "Authorization": f"Bearer {api_key}",
            "Content-Type": "application/json",
            "Accept": "text/event-stream",
        }

        saw_done = False
        saw_finish_reason = False
        yielded_any_text = False

        try:
            async with self._borrow_client() as client:
                async with client.stream("POST", url, json=payload, headers=headers) as response:
                    if response.status_code == 429:
                        retry_after = _parse_retry_after(response.headers.get("retry-after"))
                        raise NvidiaRateLimitError(
                            "Cloud AI is receiving too many requests right now. Please wait a moment and try again.",
                            retry_after_seconds=retry_after,
                        )
                    if response.status_code in {401, 403}:
                        raise NvidiaUpstreamError(
                            "Cloud AI authentication failed on the backend.",
                        )
                    if response.status_code >= 400:
                        raise NvidiaUpstreamError(
                            f"Cloud AI upstream request failed with status {response.status_code}."
                        )

                    async for line in response.aiter_lines():
                        if not line:
                            continue
                        stripped = line.strip()
                        if not stripped or stripped.startswith(":"):
                            continue
                        if not stripped.startswith("data:"):
                            continue

                        data_part = stripped[5:].strip()
                        if data_part == "[DONE]":
                            saw_done = True
                            break

                        try:
                            chunk_obj = json.loads(data_part)
                        except json.JSONDecodeError as exc:
                            raise NvidiaMalformedResponseError(
                                "Received malformed JSON stream chunk from Cloud AI."
                            ) from exc

                        if not isinstance(chunk_obj, dict):
                            raise NvidiaMalformedResponseError(
                                "Received unexpected non-object stream chunk from Cloud AI."
                            )

                        if isinstance(chunk_obj.get("error"), dict):
                            raise NvidiaUpstreamError("Cloud AI returned an upstream stream error.")

                        choices = chunk_obj.get("choices")
                        if not isinstance(choices, list) or not choices:
                            continue

                        choice0 = choices[0]
                        if not isinstance(choice0, dict):
                            raise NvidiaMalformedResponseError(
                                "Received malformed choice payload from Cloud AI."
                            )

                        if choice0.get("finish_reason") is not None:
                            saw_finish_reason = True

                        delta = choice0.get("delta")
                        if not isinstance(delta, dict):
                            continue

                        content = delta.get("content")
                        if isinstance(content, str) and content:
                            yielded_any_text = True
                            yield content
        except asyncio.CancelledError:
            raise
        except NvidiaClientError:
            raise
        except httpx.TimeoutException as exc:
            raise NvidiaTimeoutError(
                "Cloud AI request timed out. Please try again."
            ) from exc
        except httpx.StreamError as exc:
            raise NvidiaMalformedResponseError(
                "Cloud AI response stream was interrupted before completion."
            ) from exc
        except httpx.HTTPError as exc:
            raise NvidiaUpstreamError(
                "Unable to reach Cloud AI upstream service."
            ) from exc

        if not yielded_any_text:
            raise NvidiaMalformedResponseError(
                "Cloud AI returned an empty response."
            )
        if not (saw_done or saw_finish_reason):
            raise NvidiaMalformedResponseError(
                "Cloud AI response stream terminated unexpectedly before completion."
            )


def _parse_retry_after(raw: str | None) -> int | None:
    if not raw:
        return None
    try:
        value = int(raw.strip())
        return value if value > 0 else None
    except ValueError:
        return None
