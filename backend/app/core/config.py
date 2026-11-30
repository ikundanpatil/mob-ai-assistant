from functools import lru_cache
from pathlib import Path
from typing import Annotated
from urllib.parse import urlparse

from pydantic import Field, SecretStr, field_validator
from pydantic_settings import BaseSettings, NoDecode, SettingsConfigDict

BACKEND_DIR = Path(__file__).resolve().parents[2]
BACKEND_ENV_FILE = BACKEND_DIR / ".env"

DEFAULT_NVIDIA_MODEL = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"


def _parse_cors_origins(value: object) -> list[str]:
    if value is None:
        return []
    if isinstance(value, str):
        items = [item.strip() for item in value.split(",") if item.strip()]
    elif isinstance(value, (list, tuple, set)):
        items = [str(item).strip() for item in value if str(item).strip()]
    else:
        raise ValueError("CORS_ALLOWED_ORIGINS must be a comma-separated string or list.")

    for origin in items:
        if origin == "*":
            raise ValueError("Wildcard '*' is not permitted in CORS_ALLOWED_ORIGINS.")
        parsed = urlparse(origin)
        if parsed.scheme not in {"http", "https"} or not parsed.netloc:
            raise ValueError(f"Invalid CORS origin: {origin}")
    return items


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=str(BACKEND_ENV_FILE),
        env_file_encoding="utf-8",
        extra="ignore",
        case_sensitive=False,
    )

    app_name: str = "MOB V1 Backend"
    app_version: str = "0.1.0"
    environment: str = "development"
    host: str = "127.0.0.1"
    port: int = Field(default=8000, ge=1, le=65535)

    nvidia_api_key: SecretStr | None = None
    nvidia_base_url: str = "https://integrate.api.nvidia.com/v1"
    nvidia_model: str = DEFAULT_NVIDIA_MODEL
    nvidia_use_json_mode: bool = True
    nvidia_connect_timeout_seconds: float = Field(default=10.0, gt=0.0, le=60.0)
    nvidia_timeout_seconds: float = Field(default=45.0, gt=0.0, le=300.0)
    nvidia_max_tokens: int = Field(default=768, ge=64, le=4096)
    nvidia_temperature: float = Field(default=0.3, ge=0.0, le=1.5)

    sse_keepalive_seconds: float = Field(default=15.0, ge=0.01, le=120.0)
    cors_allowed_origins: Annotated[list[str], NoDecode] = Field(
        default_factory=lambda: ["http://localhost:3000", "http://127.0.0.1:3000"]
    )
    max_request_body_bytes: int = Field(default=65_536, ge=1024, le=1_048_576)

    @field_validator("environment")
    @classmethod
    def validate_environment(cls, value: str) -> str:
        cleaned = value.strip().lower()
        if cleaned not in {"development", "staging", "production", "test"}:
            raise ValueError(
                "ENVIRONMENT must be one of: development, staging, production, test."
            )
        return cleaned

    @field_validator("nvidia_base_url")
    @classmethod
    def validate_nvidia_base_url(cls, value: str) -> str:
        cleaned = value.strip().rstrip("/")
        parsed = urlparse(cleaned)
        if parsed.scheme == "https" and parsed.netloc:
            return cleaned
        if parsed.scheme == "http" and parsed.hostname in {"localhost", "127.0.0.1"}:
            return cleaned
        raise ValueError(
            "NVIDIA_BASE_URL must use https:// (or http://localhost / http://127.0.0.1 for local tests)."
        )

    @field_validator("nvidia_model")
    @classmethod
    def validate_nvidia_model(cls, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("NVIDIA_MODEL must not be empty.")
        return cleaned

    @field_validator("cors_allowed_origins", mode="before")
    @classmethod
    def validate_cors_origins(cls, value: object) -> list[str]:
        return _parse_cors_origins(value)

    @property
    def has_nvidia_api_key(self) -> bool:
        return bool(self.nvidia_api_key and self.nvidia_api_key.get_secret_value().strip())

    def get_nvidia_api_key(self) -> str | None:
        if not self.nvidia_api_key:
            return None
        val = self.nvidia_api_key.get_secret_value().strip()
        return val or None


@lru_cache
def get_settings() -> Settings:
    return Settings()
