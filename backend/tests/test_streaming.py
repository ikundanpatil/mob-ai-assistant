import asyncio
import json
import os
from typing import AsyncIterator

import httpx
import pytest
from fastapi.testclient import TestClient

from app.api.routes.chat import get_nvidia_client
from app.core.config import Settings
from app.main import create_app
from app.services.nvidia_client import (
    HttpxNvidiaClient,
    NvidiaMalformedResponseError,
    NvidiaRateLimitError,
    NvidiaTimeoutError,
    NvidiaUpstreamError,
)


class FakeChunkNvidiaClient:
    def __init__(
        self,
        chunks: list[str] | None = None,
        error: Exception | None = None,
        delay_before_first_seconds: float = 0.0,
    ) -> None:
        self._chunks = chunks or []
        self._error = error
        self._delay_before_first_seconds = delay_before_first_seconds

    async def stream_chat_completion(
        self,
        *,
        messages: list[dict[str, str]],
        temperature: float | None = None,
        max_tokens: int | None = None,
    ) -> AsyncIterator[str]:
        if self._delay_before_first_seconds > 0:
            await asyncio.sleep(self._delay_before_first_seconds)
        for chunk in self._chunks:
            yield chunk
        if self._error is not None:
            raise self._error


def parse_sse_events(raw_body: str) -> list[tuple[str, dict[str, object]]]:
    events: list[tuple[str, dict[str, object]]] = []
    blocks = [block for block in raw_body.strip().split("\n\n") if block.strip()]
    for block in blocks:
        non_comment_lines = [line for line in block.splitlines() if not line.startswith(":")]
        if not non_comment_lines:
            continue
        event_name = ""
        data_lines: list[str] = []
        for line in non_comment_lines:
            if line.startswith("event:"):
                event_name = line[len("event:") :].strip()
            elif line.startswith("data:"):
                data_lines.append(line[len("data:") :].strip())
        assert event_name, f"Missing SSE event name in block: {block!r}"
        assert data_lines, f"Missing SSE data line in block: {block!r}"
        events.append((event_name, json.loads("\n".join(data_lines))))
    return events


def test_sse_streaming_incremental_reply_and_final_payload() -> None:
    app = create_app(Settings(nvidia_api_key=None))
    chunks = [
        '{"reply": "Namaste! ',
        'I have prepared ',
        'an 8:00 PM alarm ',
        'for your medicine.", ',
        '"mode": "COMMAND", ',
        '"actionType": "SET_ALARM", ',
        '"actionLabel": "Set Alarm", ',
        '"actionPayload": {"hour": 20, "minute": 0, "label": "Take medicine"}}',
    ]
    app.dependency_overrides[get_nvidia_client] = lambda: FakeChunkNvidiaClient(chunks=chunks)
    client = TestClient(app)

    response = client.post(
        "/v1/ai/chat",
        json={
            "messages": [{"role": "user", "content": "Remind me to take medicine at 8 PM"}],
            "language": "hinglish",
            "mode": "VOICE",
        },
    )

    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/event-stream")
    events = parse_sse_events(response.text)

    deltas = [payload for name, payload in events if name == "delta"]
    finals = [payload for name, payload in events if name == "final"]

    assert len(deltas) >= 3
    assert "".join(str(item["delta"]) for item in deltas) == (
        "Namaste! I have prepared an 8:00 PM alarm for your medicine."
    )
    # Action metadata stays out of delta frames
    for item in deltas:
        assert "actionType" not in item
        assert "actionPayload" not in item

    assert len(finals) == 1
    final_payload = finals[0]
    assert final_payload == {
        "reply": "Namaste! I have prepared an 8:00 PM alarm for your medicine.",
        "mode": "COMMAND",
        "actionType": "SET_ALARM",
        "actionLabel": "Set Alarm",
        "actionPayload": {
            "hour": 20,
            "minute": 0,
            "time24": "20:00",
            "label": "Take medicine",
        },
    }


def test_sse_handles_markdown_fences_and_split_escape_sequences() -> None:
    app = create_app(Settings(nvidia_api_key=None))
    chunks = [
        '```json\n{"reply": "Line 1\\',
        'nLine 2", "mode": "VOICE", ',
        '"actionType": "NONE", "actionLabel": "", "actionPayload": {}}\n```',
    ]
    app.dependency_overrides[get_nvidia_client] = lambda: FakeChunkNvidiaClient(chunks=chunks)
    client = TestClient(app)

    response = client.post(
        "/v1/ai/chat",
        json={"messages": [{"role": "user", "content": "Hello"}], "mode": "VOICE"},
    )
    assert response.status_code == 200
    events = parse_sse_events(response.text)
    deltas = [payload["delta"] for name, payload in events if name == "delta"]
    finals = [payload for name, payload in events if name == "final"]

    assert "".join(str(d) for d in deltas) == "Line 1\nLine 2"
    assert finals[0]["reply"] == "Line 1\nLine 2"
    assert finals[0]["actionType"] == "NONE"
    assert finals[0]["actionPayload"] == {}


@pytest.mark.parametrize(
    ("error", "expected_code"),
    [
        (NvidiaTimeoutError("Cloud AI request timed out."), "nvidia_timeout"),
        (NvidiaRateLimitError("Rate limited", retry_after_seconds=5), "nvidia_rate_limited"),
        (NvidiaUpstreamError("Upstream unavailable"), "nvidia_upstream_error"),
        (NvidiaMalformedResponseError("Interrupted stream"), "nvidia_malformed_response"),
    ],
)
def test_sse_emits_error_event_without_inventing_reply(
    error: Exception,
    expected_code: str,
) -> None:
    app = create_app(Settings(nvidia_api_key=None))
    app.dependency_overrides[get_nvidia_client] = lambda: FakeChunkNvidiaClient(
        chunks=['{"reply": "Partial'],
        error=error,
    )
    client = TestClient(app)

    response = client.post(
        "/v1/ai/chat",
        json={"messages": [{"role": "user", "content": "Hi"}]},
    )
    assert response.status_code == 200
    events = parse_sse_events(response.text)
    assert all(name != "final" for name, _ in events)
    error_events = [payload for name, payload in events if name == "error"]
    assert len(error_events) == 1
    assert error_events[0]["code"] == expected_code


def test_malformed_json_completion_emits_error_event() -> None:
    app = create_app(Settings(nvidia_api_key=None))
    app.dependency_overrides[get_nvidia_client] = lambda: FakeChunkNvidiaClient(
        chunks=["Not valid JSON at all"]
    )
    client = TestClient(app)

    response = client.post(
        "/v1/ai/chat",
        json={"messages": [{"role": "user", "content": "Hi"}]},
    )
    assert response.status_code == 200
    events = parse_sse_events(response.text)
    assert events[-1][0] == "error"
    assert events[-1][1]["code"] == "nvidia_malformed_response"


@pytest.mark.asyncio
async def test_httpx_nvidia_client_streaming_and_errors() -> None:
    secret = "nvapi-mock-secret-key"
    settings = Settings(nvidia_api_key=secret, nvidia_model="nvidia/nemotron-3-nano-omni-30b-a3b-reasoning")

    # 1. Valid OpenAI-compatible SSE stream (including reasoning_content ignored)
    captured_auth: list[str] = []

    def ok_handler(request: httpx.Request) -> httpx.Response:
        captured_auth.append(request.headers.get("authorization", ""))
        body = (
            'data: {"choices":[{"delta":{"reasoning_content":"internal thoughts"}}]}\n\n'
            'data: {"choices":[{"delta":{"content":"{\\"reply\\": \\"Hello!\\", "}}]}\n\n'
            'data: {"choices":[{"delta":{"content":"\\"mode\\": \\"VOICE\\", \\"actionType\\": \\"NONE\\", \\"actionLabel\\": \\"\\", \\"actionPayload\\": {}}"},"finish_reason":"stop"}]}\n\n'
            "data: [DONE]\n\n"
        ).encode("utf-8")
        return httpx.Response(200, content=body, headers={"content-type": "text/event-stream"})

    ok_client = HttpxNvidiaClient(settings, transport=httpx.MockTransport(ok_handler))
    collected = [
        chunk
        async for chunk in ok_client.stream_chat_completion(
            messages=[{"role": "user", "content": "Hi"}]
        )
    ]
    assert captured_auth == [f"Bearer {secret}"]
    parsed = json.loads("".join(collected))
    assert parsed["reply"] == "Hello!"

    # 2. Timeout handling
    def timeout_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("Timed out", request=request)

    timeout_client = HttpxNvidiaClient(settings, transport=httpx.MockTransport(timeout_handler))
    with pytest.raises(NvidiaTimeoutError):
        async for _ in timeout_client.stream_chat_completion(messages=[{"role": "user", "content": "Hi"}]):
            pass

    # 3. Rate limit (429) handling
    def rate_limit_handler(_: httpx.Request) -> httpx.Response:
        return httpx.Response(429, headers={"Retry-After": "12"}, json={"error": "rate_limit"})

    rl_client = HttpxNvidiaClient(settings, transport=httpx.MockTransport(rate_limit_handler))
    with pytest.raises(NvidiaRateLimitError) as rl_exc:
        async for _ in rl_client.stream_chat_completion(messages=[{"role": "user", "content": "Hi"}]):
            pass
    assert rl_exc.value.retry_after_seconds == 12

    # 4. Upstream 401 does not expose secret key
    def unauth_handler(_: httpx.Request) -> httpx.Response:
        return httpx.Response(401, text=f"Invalid key {secret}")

    unauth_client = HttpxNvidiaClient(settings, transport=httpx.MockTransport(unauth_handler))
    with pytest.raises(NvidiaUpstreamError) as unauth_exc:
        async for _ in unauth_client.stream_chat_completion(messages=[{"role": "user", "content": "Hi"}]):
            pass
    assert secret not in str(unauth_exc.value)

    # 5. Interrupted stream without [DONE] or finish_reason
    def interrupted_handler(_: httpx.Request) -> httpx.Response:
        body = 'data: {"choices":[{"delta":{"content":"{\\"reply\\": \\"Hi"}}]}\n\n'.encode("utf-8")
        return httpx.Response(200, content=body, headers={"content-type": "text/event-stream"})

    interrupted_client = HttpxNvidiaClient(settings, transport=httpx.MockTransport(interrupted_handler))
    with pytest.raises(NvidiaMalformedResponseError):
        async for _ in interrupted_client.stream_chat_completion(messages=[{"role": "user", "content": "Hi"}]):
            pass


@pytest.mark.skipif(
    not (os.getenv("NVIDIA_API_KEY") and os.getenv("RUN_LIVE_NVIDIA_TESTS") == "1"),
    reason="Live NVIDIA API test runs only when NVIDIA_API_KEY and RUN_LIVE_NVIDIA_TESTS=1 are set.",
)
def test_live_nvidia_streaming_smoke() -> None:
    settings = Settings()
    client = TestClient(create_app(settings))
    response = client.post(
        "/v1/ai/chat",
        json={
            "messages": [{"role": "user", "content": "Set an alarm for 7 AM tomorrow"}],
            "language": "english",
            "mode": "VOICE",
        },
    )
    assert response.status_code == 200
    events = parse_sse_events(response.text)
    assert events[-1][0] == "final"
    assert events[-1][1]["reply"]


def test_sse_emits_keepalive_during_upstream_delay() -> None:
    app = create_app(Settings(nvidia_api_key=None, sse_keepalive_seconds=0.02))
    app.dependency_overrides[get_nvidia_client] = lambda: FakeChunkNvidiaClient(
        chunks=[
            '{"reply": "I am here.", "mode": "VOICE", "actionType": "NONE", "actionLabel": "", "actionPayload": {}}'
        ],
        delay_before_first_seconds=0.07,
    )
    client = TestClient(app)

    response = client.post(
        "/v1/ai/chat",
        json={"messages": [{"role": "user", "content": "Hello"}]},
    )
    assert response.status_code == 200
    assert ": keepalive" in response.text
    events = parse_sse_events(response.text)
    assert events[-1][0] == "final"
    assert events[-1][1]["reply"] == "I am here."


@pytest.mark.asyncio
async def test_nvidia_client_respects_disable_json_mode_flag() -> None:
    sent_bodies: list[dict[str, object]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        sent_bodies.append(json.loads(request.content.decode("utf-8")))
        body = (
            b'data: {"choices":[{"delta":{"content":"{\\"reply\\": \\"Ok\\", \\"mode\\": \\"VOICE\\", \\"actionType\\": \\"NONE\\", \\"actionLabel\\": \\"\\", \\"actionPayload\\": {}}"},"finish_reason":"stop"}]}\n\n'
            b"data: [DONE]\n\n"
        )
        return httpx.Response(200, content=body, headers={"content-type": "text/event-stream"})

    settings = Settings(nvidia_api_key="nvapi-test", nvidia_use_json_mode=False)
    client = HttpxNvidiaClient(settings, transport=httpx.MockTransport(handler))
    _ = [
        chunk
        async for chunk in client.stream_chat_completion(
            messages=[{"role": "user", "content": "Hi"}]
        )
    ]
    assert len(sent_bodies) == 1
    assert "response_format" not in sent_bodies[0]

