from contextlib import asynccontextmanager
import json
from typing import Any, Awaitable, Callable

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from app.api.routes.chat import router as chat_router
from app.api.routes.health import router as health_router
from app.core.config import Settings, get_settings
from app.services.nvidia_client import create_nvidia_http_client

ASGIReceive = Callable[[], Awaitable[dict[str, Any]]]
ASGISend = Callable[[dict[str, Any]], Awaitable[None]]
ASGIApp = Callable[[dict[str, Any], ASGIReceive, ASGISend], Awaitable[None]]


class RequestLimitAndSecurityHeadersMiddleware:
    """Pure ASGI middleware for streaming-safe request size enforcement and security headers."""

    def __init__(self, app: ASGIApp, settings: Settings) -> None:
        self.app = app
        self.settings = settings

    async def __call__(self, scope: dict[str, Any], receive: ASGIReceive, send: ASGISend) -> None:
        if scope.get("type") != "http":
            await self.app(scope, receive, send)
            return

        raw_headers = {
            k.decode("latin-1").lower(): v.decode("latin-1")
            for k, v in scope.get("headers", [])
        }
        is_https = (
            scope.get("scheme") == "https"
            or raw_headers.get("x-forwarded-proto", "").split(",")[0].strip().lower() == "https"
            or self.settings.environment in {"production", "staging"}
        )

        async def send_with_security_headers(message: dict[str, Any]) -> None:
            if message.get("type") == "http.response.start":
                headers = list(message.get("headers", []))
                existing_names = {name.lower() for name, _ in headers}
                defaults: list[tuple[bytes, bytes]] = [
                    (b"x-content-type-options", b"nosniff"),
                    (b"cache-control", b"no-store"),
                    (b"x-frame-options", b"DENY"),
                ]
                if is_https:
                    defaults.append(
                        (b"strict-transport-security", b"max-age=31536000; includeSubDomains")
                    )
                for key, value in defaults:
                    if key not in existing_names:
                        headers.append((key, value))
                message = {**message, "headers": headers}
            await send(message)

        max_bytes = self.settings.max_request_body_bytes
        content_length_raw = raw_headers.get("content-length")
        if content_length_raw is not None:
            try:
                content_length = int(content_length_raw)
            except ValueError:
                await _send_json_error(
                    send_with_security_headers,
                    status_code=400,
                    code="invalid_content_length",
                    message="Invalid Content-Length header.",
                )
                return
            if content_length > max_bytes:
                await _send_json_error(
                    send_with_security_headers,
                    status_code=413,
                    code="payload_too_large",
                    message=f"Request body exceeds limit of {max_bytes} bytes.",
                )
                return

        app_receive = receive
        if scope.get("method", "").upper() in {"POST", "PUT", "PATCH"}:
            chunks: list[bytes] = []
            total_bytes = 0
            while True:
                msg = await receive()
                msg_type = msg.get("type")
                if msg_type == "http.disconnect":
                    return
                if msg_type != "http.request":
                    continue
                chunk = msg.get("body", b"")
                total_bytes += len(chunk)
                if total_bytes > max_bytes:
                    await _send_json_error(
                        send_with_security_headers,
                        status_code=413,
                        code="payload_too_large",
                        message=f"Request body exceeds limit of {max_bytes} bytes.",
                    )
                    return
                chunks.append(chunk)
                if not msg.get("more_body", False):
                    break

            cached_body = b"".join(chunks)
            replayed = False

            async def replay_receive() -> dict[str, Any]:
                nonlocal replayed
                if not replayed:
                    replayed = True
                    return {"type": "http.request", "body": cached_body, "more_body": False}
                return await receive()

            app_receive = replay_receive

        await self.app(scope, app_receive, send_with_security_headers)


async def _send_json_error(
    send: ASGISend,
    *,
    status_code: int,
    code: str,
    message: str,
) -> None:
    body = json.dumps({"error": {"code": code, "message": message}}).encode("utf-8")
    await send(
        {
            "type": "http.response.start",
            "status": status_code,
            "headers": [
                (b"content-type", b"application/json; charset=utf-8"),
                (b"content-length", str(len(body)).encode("ascii")),
            ],
        }
    )
    await send({"type": "http.response.body", "body": body, "more_body": False})


def create_app(settings: Settings | None = None) -> FastAPI:
    active_settings = settings or get_settings()

    @asynccontextmanager
    async def lifespan(fastapi_app: FastAPI):
        http_client = create_nvidia_http_client(active_settings)
        fastapi_app.state.nvidia_http_client = http_client
        try:
            yield
        finally:
            await http_client.aclose()

    app = FastAPI(
        title=active_settings.app_name,
        version=active_settings.app_version,
        docs_url="/docs" if active_settings.environment == "development" else None,
        redoc_url=None,
        lifespan=lifespan,
    )

    if settings is not None:
        app.dependency_overrides[get_settings] = lambda: active_settings

    app.add_middleware(
        CORSMiddleware,
        allow_origins=active_settings.cors_allowed_origins,
        allow_credentials=False,
        allow_methods=["GET", "POST", "OPTIONS"],
        allow_headers=["Content-Type", "Authorization", "Accept"],
    )
    app.add_middleware(RequestLimitAndSecurityHeadersMiddleware, settings=active_settings)

    app.include_router(health_router)
    app.include_router(chat_router)
    return app


app = create_app()
