import pytest
from fastapi.testclient import TestClient

from app.core.config import Settings
from app.main import create_app


def test_health_endpoint_without_api_key() -> None:
    settings = Settings(
        nvidia_api_key=None,
        nvidia_model="nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
        environment="test",
    )
    client = TestClient(create_app(settings))

    response = client.get("/health")
    assert response.status_code == 200
    payload = response.json()
    assert payload == {
        "status": "ok",
        "service": "mob-backend",
        "version": settings.app_version,
        "environment": "test",
        "nvidiaConfigured": False,
        "nvidiaModel": "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
    }
    assert response.headers["x-content-options" if False else "x-content-type-options"] == "nosniff"
    assert response.headers["cache-control"] == "no-store"
    assert response.headers["x-frame-options"] == "DENY"


def test_health_endpoint_does_not_expose_configured_secret() -> None:
    secret_value = "nvapi-super-secret-do-not-leak-12345"
    settings = Settings(nvidia_api_key=secret_value)
    client = TestClient(create_app(settings))

    response = client.get("/health")
    assert response.status_code == 200
    assert response.json()["nvidiaConfigured"] is True
    assert secret_value not in response.text


def test_cors_rejects_wildcard_and_respects_allowlist() -> None:
    with pytest.raises(ValueError, match="Wildcard"):
        Settings(cors_allowed_origins="*")

    settings = Settings(cors_allowed_origins="https://mob.example.com")
    client = TestClient(create_app(settings))

    allowed = client.options(
        "/health",
        headers={
            "Origin": "https://mob.example.com",
            "Access-Control-Request-Method": "GET",
        },
    )
    assert allowed.headers.get("access-control-allow-origin") == "https://mob.example.com"

    disallowed = client.options(
        "/health",
        headers={
            "Origin": "https://evil.example.com",
            "Access-Control-Request-Method": "GET",
        },
    )
    assert disallowed.headers.get("access-control-allow-origin") is None


def test_production_hsts_and_lifespan_http_client_cleanup() -> None:
    settings = Settings(environment="production", nvidia_api_key=None)
    app = create_app(settings)

    with TestClient(app) as client:
        shared_client = app.state.nvidia_http_client
        assert shared_client is not None
        assert shared_client.is_closed is False

        response = client.get("/health")
        assert response.status_code == 200
        assert (
            response.headers["strict-transport-security"]
            == "max-age=31536000; includeSubDomains"
        )

    assert app.state.nvidia_http_client.is_closed is True

