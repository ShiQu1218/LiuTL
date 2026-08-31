from __future__ import annotations

import json
import sqlite3
from pathlib import Path
from typing import Any

import httpx
import pytest
from cryptography.fernet import Fernet
from fastapi.testclient import TestClient

from app.cache import CacheIdentity, CacheWrite, build_cache_namespace
from app.cloud_providers import (
    CloudProviderError,
    _extract_gemini_text,
    _gemini_request_body,
)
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


@pytest.mark.parametrize(
    "payload",
    [
        {"candidates": [[]]},
        {"candidates": [{"content": {"parts": 1}}]},
    ],
)
def test_malformed_gemini_payload_returns_a_structured_provider_error(
    payload: dict[str, Any],
) -> None:
    with pytest.raises(CloudProviderError) as raised:
        _extract_gemini_text(payload)

    assert raised.value.status_code == 502
    assert raised.value.code == "invalid_cloud_provider_response"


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
            {"provider": "openrouter", "configured": False},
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


def test_grok_model_catalog_includes_builtin_text_models_without_credential(
    tmp_path: Path,
) -> None:
    app = create_app(make_settings(tmp_path))

    with TestClient(app) as client:
        catalog = client.get(
            "/v1/models?provider=grok",
            headers={"Authorization": "Bearer gateway-token"},
        )

    assert catalog.status_code == 200
    assert catalog.json()["defaultModel"] == "grok-4.6"
    assert [item["id"] for item in catalog.json()["models"]] == [
        "grok-4.6",
        "grok-4.5",
        "grok-4.3",
        "grok-4.20-0309-reasoning",
        "grok-4.20-0309-non-reasoning",
        "grok-4.20-multi-agent-0309",
    ]


def test_openrouter_catalog_does_not_fetch_its_large_remote_model_list(
    tmp_path: Path,
) -> None:
    requests: list[httpx.Request] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        requests.append(request)
        return httpx.Response(500)

    app = create_app(
        make_settings(tmp_path),
        cloud_transport=httpx.MockTransport(handler),
    )
    headers = {"Authorization": "Bearer gateway-token"}
    with TestClient(app) as client:
        saved = client.put(
            "/v1/providers/openrouter/credential",
            json={"apiKey": "openrouter-secret"},
            headers=headers,
        )
        catalog = client.get("/v1/models?provider=openrouter", headers=headers)

    assert saved.status_code == 200
    assert catalog.status_code == 200
    assert catalog.json()["defaultModel"] == "openrouter/auto"
    assert [item["id"] for item in catalog.json()["models"]] == [
        "openrouter/auto",
    ]
    assert requests == []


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

    expected_namespace = build_cache_namespace(
        "provider:v1:openai:gpt-5.6-luna",
        "1",
    )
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


def test_openrouter_translation_accepts_a_manually_entered_model_name(
    tmp_path: Path,
) -> None:
    requests: list[httpx.Request] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        requests.append(request)
        assert request.url == httpx.URL(
            "https://openrouter.ai/api/v1/chat/completions"
        )
        assert request.headers["authorization"] == "Bearer openrouter-secret"
        assert request.extensions["timeout"]["read"] == 600.0
        body = json.loads(request.content)
        assert body["model"] == "anthropic/claude-sonnet-4.6"
        assert body["response_format"]["type"] == "json_schema"
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "message": {
                            "content": json.dumps(
                                {
                                    "translations": [
                                        {"id": "segment-0", "text": "OpenRouter 譯文"},
                                    ]
                                },
                                ensure_ascii=False,
                            )
                        }
                    }
                ]
            },
        )

    app = create_app(
        make_settings(tmp_path),
        cloud_transport=httpx.MockTransport(handler),
    )
    headers = {"Authorization": "Bearer gateway-token"}
    payload = {
        "chapterKey": "openrouter-chapter",
        "provider": "openrouter",
        "model": "anthropic/claude-sonnet-4.6",
        "items": [{"id": "p-1", "text": "source"}],
    }
    with TestClient(app) as client:
        saved = client.put(
            "/v1/providers/openrouter/credential",
            json={"apiKey": "openrouter-secret"},
            headers=headers,
        )
        first = client.post("/v1/translate", json=payload, headers=headers)
        second = client.post("/v1/translate", json=payload, headers=headers)

    assert saved.status_code == 200
    assert first.status_code == 200
    assert first.json()["translations"] == [
        {"id": "p-1", "text": "OpenRouter 譯文", "cached": False}
    ]
    assert first.json()["model"] == "anthropic/claude-sonnet-4.6"
    assert second.json()["translations"][0]["cached"] is True
    assert len(requests) == 1
    assert "openrouter-secret" not in first.text


def test_local_model_id_cannot_collide_with_a_cloud_cache_identity(
    tmp_path: Path,
) -> None:
    local_requests: list[httpx.Request] = []
    cloud_requests: list[httpx.Request] = []

    async def local_handler(request: httpx.Request) -> httpx.Response:
        local_requests.append(request)
        body = json.loads(request.content)
        items = json.loads(body["messages"][-1]["content"])["items"]
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "content": json.dumps(
                                {
                                    "translations": [
                                        {"id": item["id"], "text": "本機譯文"}
                                        for item in items
                                    ]
                                },
                                ensure_ascii=False,
                            )
                        },
                    }
                ]
            },
        )

    async def cloud_handler(request: httpx.Request) -> httpx.Response:
        cloud_requests.append(request)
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

    app = create_app(
        make_settings(tmp_path, translation_model="openai:gpt-5.6-luna"),
        lm_transport=httpx.MockTransport(local_handler),
        cloud_transport=httpx.MockTransport(cloud_handler),
    )
    headers = {"Authorization": "Bearer gateway-token"}
    request = {
        "chapterKey": "same-chapter",
        "items": [{"id": "p-1", "text": "source"}],
    }
    with TestClient(app) as client:
        legacy_collision = CacheIdentity(
            chapter_key="same-chapter",
            model="openai:gpt-5.6-luna",
            prompt_version="1",
            source_language="auto",
            target_language="zh-Hant-TW",
            source_text="source",
        )
        client.app.state.cache._put_many_sync(
            (CacheWrite(legacy_collision, "舊碰撞譯文"),)
        )
        client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers=headers,
        )
        local = client.post(
            "/v1/translate",
            json={
                **request,
                "provider": "local_server",
                "model": "openai:gpt-5.6-luna",
            },
            headers=headers,
        )
        cloud = client.post(
            "/v1/translate",
            json={
                **request,
                "provider": "openai",
                "model": "gpt-5.6-luna",
            },
            headers=headers,
        )

    assert local.json()["translations"] == [
        {"id": "p-1", "text": "本機譯文", "cached": False}
    ]
    assert cloud.json()["translations"] == [
        {"id": "p-1", "text": "雲端譯文", "cached": False}
    ]
    assert local.json()["cacheNamespace"] != cloud.json()["cacheNamespace"]
    assert len(local_requests) == 1
    assert len(cloud_requests) == 1
