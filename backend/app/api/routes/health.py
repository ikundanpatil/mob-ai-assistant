from fastapi import APIRouter, Depends
from pydantic import BaseModel

from app.core.config import Settings, get_settings

router = APIRouter(tags=["health"])


class HealthResponse(BaseModel):
    status: str
    service: str
    version: str
    environment: str
    nvidiaConfigured: bool
    nvidiaModel: str


@router.get("/health", response_model=HealthResponse)
async def get_health(settings: Settings = Depends(get_settings)) -> HealthResponse:
    return HealthResponse(
        status="ok",
        service="mob-backend",
        version=settings.app_version,
        environment=settings.environment,
        nvidiaConfigured=settings.has_nvidia_api_key,
        nvidiaModel=settings.nvidia_model,
    )
