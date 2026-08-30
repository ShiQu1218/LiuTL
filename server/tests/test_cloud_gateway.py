from __future__ import annotations

import json
import sqlite3
from pathlib import Path
from typing import Any

import httpx
from cryptography.fernet import Fernet
from fastapi.testclient import TestClient

from app.cache import build_cache_namespace
from app.cloud_providers import _gemini_request_body
from app.config import Settings
from app.main import create_app


def make_settings(tmp_path: Path, **overrides: Any) -> Settings:
    values: dict[str, Any] = {
        "sqlite_path": tmp_path / "translations.db",
        "lm_studio_base_url": "http://lm-studio.test/v1",
        "translation_model": "qwen3.5-9b",
        "api_bearer_token": "gateway-token",
        "credential_encryption_key": Fernet.generate_key().decode("ascii"),
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


def test_gemini_response_schema_omits_unsupported_additional_properties() -> None:
    body = _gemini_request_body("{}")
    schema = body["generationConfig"]["responseSchema"]

    serialized_schema = json.dumps(schema)

    assert "additionalProperties" not in serialized_schema
    assert schema["properties"]["translations"]["items"]["required"] == ["id", "text"]


def test_cloud_credential_requires_gateway_token_and_is_encrypted_at_rest(
    tmp_path: Path,
) -> None:
    settings = make_settings(tmp_path)
    app = create_app(settings)

    with TestClient(app) as client:
        missing = client.put(
            "/v1/providers/gemini/credential",
            json={"apiKey": "gemini-secret"},
        )
        saved = client.put(
            "/v1/providers/gemini/credential",
            json={"apiKey": "gemini-secret"},
            headers={"Authorization": "Bearer gateway-token"},
        )
        statuses = client.get(
            "/v1/providers",
            headers={"Authorization": "Bearer gateway-token"},
        )
        invalid_key = "private-key-" * 400
        invalid = client.put(
            "/v1/providers/gemini/credential",
            json={"apiKey": invalid_key},
            headers={"Authorization": "Bearer gateway-token"},
        )

    assert missing.status_code == 401
    assert saved.status_code == 200
    assert saved.json() == {"provider": "gemini", "configured": True}
    assert statuses.json() == {
        "providers": [
            {"provider": "gemini", "configured": True},
            {"provider": "openai", "configured": False},
            {"provider": "grok", "configured": False},
        ]
    }
    assert "gemini-secret" not in statuses.text
    assert invalid.status_code == 422
    assert invalid.json()["error"]["code"] == "invalid_provider_credential"
    assert invalid_key not in invalid.text

    connection = sqlite3.connect(settings.sqlite_path)
    try:
        encrypted = connection.execute(
            "SELECT encrypted_api_key FROM provider_credentials WHERE provider = 'gemini'"
        ).fetchone()[0]
    finally:
        connection.close()
    assert encrypted != "gemini-secret"
    assert "gemini-secret" not in encrypted


def test_cloud_credentials_require_an_explicit_server_bearer_token(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path, api_bearer_token=None))

    with TestClient(app) as client:
        response = client.put(
            "/v1/providers/gemini/credential",
            json={"apiKey": "gemini-secret"},
        )

    assert response.status_code == 503
    assert response.json()["error"]["code"] == "cloud_gateway_token_not_configured"


def test_cloud_model_catalog_uses_only_the_server_stored_credential(
    tmp_path: Path,
) -> None:
    requests: list[httpx.Request] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        requests.append(request)
        assert request.url == httpx.URL("https://api.openai.com/v1/models")
        assert request.headers["authorization"] == "Bearer openai-secret"
        return httpx.Response(
            200,
            json={
                "data": [
                    {"id": "gpt-6-luna"},
                    {"id": "gpt-realtime-2"},
                ]
            },
        )

    app = create_app(
        make_settings(tmp_path),
        cloud_transport=httpx.MockTransport(handler),
    )
    with TestClient(app) as client:
        saved = client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers={"Authorization": "Bearer gateway-token"},
        )
        catalog = client.get(
            "/v1/models?provider=openai",
            headers={"Authorization": "Bearer gateway-token"},
        )

    assert saved.status_code == 200
    assert catalog.status_code == 200
    model_ids = [item["id"] for item in catalog.json()["models"]]
    assert "gpt-5.6-luna" in model_ids
    assert "gpt-6-luna" in model_ids
    assert "gpt-realtime-2" not in model_ids
    assert len(requests) == 1
    assert "openai-secret" not in catalog.text


def test_openai_translation_is_proxied_and_cached_without_returning_its_key(
    tmp_path: Path,
) -> None:
    requests: list[httpx.Request] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        requests.append(request)
        assert request.url == httpx.URL("https://api.openai.com/v1/responses")
        assert request.headers["authorization"] == "Bearer openai-secret"
        body = json.loads(request.content)
        assert body["model"] == "gpt-5.6-luna"
        assert body["store"] is False
        return httpx.Response(
            200,
            json={
                "output_text": json.dumps(
                    {
                        "translations": [
                            {"id": "segment-0", "text": "雲端譯文"},
                        ]
                    },
                    ensure_ascii=False,
                )
            },
        )

    settings = make_settings(tmp_path)
    app = create_app(
        settings,
        cloud_transport=httpx.MockTransport(handler),
    )
    payload = {
        "chapterKey": "cloud-chapter",
        "provider": "openai",
        "model": "gpt-5.6-luna",
        "items": [{"id": "p-1", "text": "source"}],
    }
    headers = {"Authorization": "Bearer gateway-token"}
    with TestClient(app) as client:
        saved = client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers=headers,
        )
        first = client.post("/v1/translate", json=payload, headers=headers)
        second = client.post("/v1/translate", json=payload, headers=headers)

    expected_namespace = build_cache_namespace("openai:gpt-5.6-luna", "1")
    assert saved.status_code == 200
    assert first.status_code == 200
    assert first.json() == {
        "translations": [{"id": "p-1", "text": "雲端譯文", "cached": False}],
        "model": "gpt-5.6-luna",
        "cacheNamespace": expected_namespace,
    }
    assert second.status_code == 200
    assert second.json()["translations"][0]["cached"] is True
    assert len(requests) == 1
    assert "openai-secret" not in first.text
