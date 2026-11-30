import asyncio
import json
from typing import AsyncIterator

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import StreamingResponse
import httpx

from app.core.config import Settings, get_settings
from app.schemas.chat import ChatRequest
from app.services.assistant_service import (
    ErrorStreamEvent,
    FinalResponseEvent,
    MobAssistantService,
    ReplyDeltaEvent,
)
from app.services.nvidia_client import HttpxNvidiaClient, NvidiaChatClient

router = APIRouter(prefix="/v1/ai", tags=["ai"])


def get_shared_http_client(request: Request) -> httpx.AsyncClient | None:
    return getattr(request.app.state, "nvidia_http_client", None)


def get_nvidia_client(
    settings: Settings = Depends(get_settings),
    http_client: httpx.AsyncClient | None = Depends(get_shared_http_client),
) -> NvidiaChatClient:
    return HttpxNvidiaClient(settings=settings, http_client=http_client)


def get_assistant_service(
    nvidia_client: NvidiaChatClient = Depends(get_nvidia_client),
) -> MobAssistantService:
    return MobAssistantService(nvidia_client=nvidia_client)


def format_sse_event(event_name: str, payload: dict[str, object]) -> str:
    return f"event: {event_name}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


@router.post("/chat")
async def chat_stream(
    request_body: ChatRequest,
    http_request: Request,
    settings: Settings = Depends(get_settings),
    nvidia_client: NvidiaChatClient = Depends(get_nvidia_client),
    assistant_service: MobAssistantService = Depends(get_assistant_service),
) -> StreamingResponse:
    # Enforce missing API key before opening SSE when using the real HttpxNvidiaClient
    if isinstance(nvidia_client, HttpxNvidiaClient) and not settings.has_nvidia_api_key:
        raise HTTPException(
            status_code=503,
            detail={
                "code": "nvidia_not_configured",
                "message": "Cloud AI is not configured on the backend (missing NVIDIA_API_KEY).",
            },
        )

    keepalive_seconds = settings.sse_keepalive_seconds

    async def event_generator() -> AsyncIterator[str]:
        stream_iter = assistant_service.stream_chat(request_body).__aiter__()
        pending_next: asyncio.Task[object] | None = None
        try:
            while True:
                if await http_request.is_disconnected():
                    break

                if pending_next is None:
                    pending_next = asyncio.create_task(stream_iter.__anext__())

                done, _ = await asyncio.wait(
                    {pending_next},
                    timeout=keepalive_seconds,
                )
                if pending_next not in done:
                    yield ": keepalive\n\n"
                    continue

                try:
                    event = pending_next.result()
                except StopAsyncIteration:
                    pending_next = None
                    break
                finally:
                    pending_next = None

                if isinstance(event, ReplyDeltaEvent):
                    yield format_sse_event(
                        "delta",
                        {"delta": event.delta, "reply": event.reply},
                    )
                elif isinstance(event, FinalResponseEvent):
                    yield format_sse_event(
                        "final",
                        event.response.model_dump(mode="json"),
                    )
                elif isinstance(event, ErrorStreamEvent):
                    yield format_sse_event(
                        "error",
                        {"code": event.code, "message": event.message},
                    )
        except asyncio.CancelledError:
            raise
        finally:
            if pending_next is not None and not pending_next.done():
                pending_next.cancel()
                try:
                    await pending_next
                except BaseException:
                    pass
            aclose = getattr(stream_iter, "aclose", None)
            if callable(aclose):
                try:
                    await aclose()
                except BaseException:
                    pass

    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-store",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        },
    )
