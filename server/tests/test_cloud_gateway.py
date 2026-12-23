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
    CloudProviderClient,
    MAX_CLOUD_CALLS_PER_BATCH,
    CloudProviderError,
    _chat_completions_request_body,
    _extract_gemini_text,
    _gemini_request_body,
)
from app.config import Settings
from app.credentials import ProviderCredentialStore
from app.lm_studio import SourceSegment
from app.main import create_app
from app.models import TranslationProvider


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

    with TestClient(app, base_url="http://127.0.0.1") as client:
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

    with TestClient(app, base_url="http://127.0.0.1") as client:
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
    with TestClient(app, base_url="http://127.0.0.1") as client:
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

    with TestClient(app, base_url="http://127.0.0.1") as client:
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
    with TestClient(app, base_url="http://127.0.0.1") as client:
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
    with TestClient(app, base_url="http://127.0.0.1") as client:
        saved = client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers=headers,
        )
        first = client.post("/v1/translate", json=payload, headers=headers)
        second = client.post("/v1/translate", json=payload, headers=headers)

    expected_namespace = build_cache_namespace(
        "provider:v1:openai:gpt-5.6-luna",
        "2",
    )
    assert saved.status_code == 200
    assert first.status_code == 200
    assert first.json() == {
        "translations": [{"id": "p-1", "text": "雲端譯文", "cached": False, "error": None}],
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
    with TestClient(app, base_url="http://127.0.0.1") as client:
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
        {"id": "p-1", "text": "OpenRouter 譯文", "cached": False, "error": None}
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
    with TestClient(app, base_url="http://127.0.0.1") as client:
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
        {"id": "p-1", "text": "本機譯文", "cached": False, "error": None}
    ]
    assert cloud.json()["translations"] == [
        {"id": "p-1", "text": "雲端譯文", "cached": False, "error": None}
    ]
    assert local.json()["cacheNamespace"] != cloud.json()["cacheNamespace"]
    assert len(local_requests) == 1
    assert len(cloud_requests) == 1


def test_cloud_request_body_temperature_skips_reasoning_models() -> None:
    gemini_body = _gemini_request_body("{}", model="gemini-2.5-flash")
    assert gemini_body["generationConfig"]["temperature"] == 0.1
    for gemini_default_temperature_model in ("gemini-3.5-flash", "gemini-3-flash-preview"):
        body = _gemini_request_body("{}", model=gemini_default_temperature_model)
        assert "temperature" not in body["generationConfig"]

    non_reasoning = _chat_completions_request_body(
        "grok-4.20-0309-non-reasoning", "{}"
    )
    assert non_reasoning["temperature"] == 0.1

    claude_openrouter = _chat_completions_request_body(
        "anthropic/claude-sonnet-4.6", "{}"
    )
    assert claude_openrouter["temperature"] == 0.1

    for reasoning_model in (
        "grok-4.20-0309-reasoning",
        "openai/o3-mini",
        "o1",
        "o4-mini",
    ):
        body = _chat_completions_request_body(reasoning_model, "{}")
        assert "temperature" not in body


def test_openrouter_retries_without_response_format_on_http_400(
    tmp_path: Path,
) -> None:
    seen_bodies: list[dict[str, Any]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        seen_bodies.append(body)
        if "response_format" in body:
            return httpx.Response(
                400, json={"error": {"message": "json_schema unsupported"}}
            )
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "message": {
                            "content": json.dumps(
                                {
                                    "translations": [
                                        {"id": "segment-0", "text": "回退成功"}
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
    with TestClient(app, base_url="http://127.0.0.1") as client:
        client.put(
            "/v1/providers/openrouter/credential",
            json={"apiKey": "openrouter-secret"},
            headers=headers,
        )
        response = client.post(
            "/v1/translate",
            json={
                "chapterKey": "fallback-400",
                "provider": "openrouter",
                "model": "vendor/no-schema-model",
                "items": [{"id": "p-1", "text": "hello"}],
            },
            headers=headers,
        )

    assert response.status_code == 200
    assert response.json()["translations"][0]["text"] == "回退成功"
    assert len(seen_bodies) == 2
    assert "response_format" in seen_bodies[0]
    assert "response_format" not in seen_bodies[1]


def test_cloud_provider_salvages_partial_batch_and_retries_only_missing(
    tmp_path: Path,
) -> None:
    import asyncio

    calls: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        user_payload = json.loads(body["input"])
        ids = [item["id"] for item in user_payload["items"]]
        calls.append(ids)
        if len(ids) == 4:
            # Return only 2 of 4 segments.
            returned = [{"id": i, "text": f"T-{i}"} for i in ids[:2]]
        else:
            returned = [{"id": i, "text": f"T-{i}"} for i in ids]
        return httpx.Response(
            200,
            json={
                "output_text": json.dumps(
                    {"translations": returned}, ensure_ascii=False
                )
            },
        )

    async def run() -> dict[str, str]:
        settings = make_settings(tmp_path)
        store = ProviderCredentialStore(
            settings.sqlite_path, settings.configured_credential_encryption_key
        )
        await store.initialize()
        await store.save(TranslationProvider.OPENAI, "openai-secret")
        client = CloudProviderClient(
            settings, store, transport=httpx.MockTransport(handler)
        )
        try:
            result = await client.translate(
                TranslationProvider.OPENAI,
                [SourceSegment(id=i, text=f"src {i}") for i in ("a", "b", "c", "d")],
                source_language="en",
                target_language="zh-Hant-TW",
                model="gpt-5.6-luna",
            )
            return dict(result.translations)
        finally:
            await client.close()

    translations = asyncio.run(run())
    assert list(translations.items()) == [
        ("a", "T-a"),
        ("b", "T-b"),
        ("c", "T-c"),
        ("d", "T-d"),
    ]
    assert calls == [["a", "b", "c", "d"], ["c", "d"]]


def test_cloud_provider_splits_on_malformed_and_simplifies_single_segment_retry(
    tmp_path: Path,
) -> None:
    import asyncio

    calls: list[tuple[list[str], bool]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        user_payload = json.loads(body["input"])
        ids = [item["id"] for item in user_payload["items"]]
        has_candidates = "termCandidates" in body["text"]["format"]["schema"]["properties"]
        calls.append((ids, has_candidates))
        if len(ids) > 1:
            return httpx.Response(200, json={"output_text": '{"translations": []}'})
        if ids == ["b"] and has_candidates:
            return httpx.Response(200, json={"output_text": '{"translations": []}'})
        return httpx.Response(
            200,
            json={
                "output_text": json.dumps(
                    {"translations": [{"id": ids[0], "text": f"T-{ids[0]}"}]},
                    ensure_ascii=False,
                )
            },
        )

    async def run() -> dict[str, str]:
        settings = make_settings(tmp_path)
        store = ProviderCredentialStore(
            settings.sqlite_path, settings.configured_credential_encryption_key
        )
        await store.initialize()
        await store.save(TranslationProvider.OPENAI, "openai-secret")
        client = CloudProviderClient(
            settings, store, transport=httpx.MockTransport(handler)
        )
        try:
            result = await client.translate(
                TranslationProvider.OPENAI,
                [SourceSegment(id="a", text="src a"), SourceSegment(id="b", text="src b")],
                source_language="en",
                target_language="zh-Hant-TW",
                model="gpt-5.6-luna",
                collect_term_candidates=True,
            )
            return dict(result.translations)
        finally:
            await client.close()

    translations = asyncio.run(run())
    assert translations == {"a": "T-a", "b": "T-b"}
    assert calls == [
        (["a", "b"], True),
        (["a"], True),
        (["b"], True),
        (["b"], False),
    ]


def _openai_client_run(tmp_path: Path, handler: Any, segments: list[SourceSegment]) -> Any:
    import asyncio

    async def run() -> Any:
        settings = make_settings(tmp_path)
        store = ProviderCredentialStore(
            settings.sqlite_path, settings.configured_credential_encryption_key
        )
        await store.initialize()
        await store.save(TranslationProvider.OPENAI, "openai-secret")
        client = CloudProviderClient(
            settings, store, transport=httpx.MockTransport(handler)
        )
        try:
            return await client.translate(
                TranslationProvider.OPENAI,
                segments,
                source_language="en",
                target_language="zh-Hant-TW",
                model="gpt-5.6-luna",
            )
        finally:
            await client.close()

    return asyncio.run(run())


def test_cloud_split_retry_is_bounded_per_original_batch(tmp_path: Path) -> None:
    calls: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        ids = [item["id"] for item in json.loads(json.loads(request.content)["input"])["items"]]
        calls.append(ids)
        if len(ids) > 1:
            return httpx.Response(200, json={"output_text": '{"translations": []}'})
        return httpx.Response(
            200,
            json={"output_text": json.dumps({"translations": [{"id": ids[0], "text": "T"}]})},
        )

    # Unbounded, halving 8 segments down to singles would cost 1 + 2 + 4 + 8 = 15 calls.
    segments = [SourceSegment(id=f"s{i}", text=f"src {i}") for i in range(8)]
    result = _openai_client_run(tmp_path, handler, segments)

    assert len(calls) == MAX_CLOUD_CALLS_PER_BATCH
    # Segments translated before the budget ran out are kept; the rest fail individually.
    assert set(result.translations) == {"s0", "s1", "s2", "s3"}
    assert set(result.failures) == {"s4", "s5", "s6", "s7"}
    assert {f.code for f in result.failures.values()} == {"cloud_retry_budget_exhausted"}


def test_cloud_single_segment_refusal_fails_instead_of_translating(
    tmp_path: Path,
) -> None:
    calls = 0

    async def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        return httpx.Response(
            200, json={"output_text": "I'm sorry, but I can't help with that request."}
        )

    with pytest.raises(CloudProviderError) as raised:
        _openai_client_run(tmp_path, handler, [SourceSegment(id="a", text="src a")])

    assert raised.value.code == "invalid_cloud_provider_response"
    assert calls <= MAX_CLOUD_CALLS_PER_BATCH


def test_cloud_refusal_is_not_cached_by_translate_endpoint(tmp_path: Path) -> None:
    calls = 0

    async def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        return httpx.Response(200, json={"output_text": "抱歉，我無法翻譯這段內容。"})

    app = create_app(
        make_settings(tmp_path), cloud_transport=httpx.MockTransport(handler)
    )
    headers = {"Authorization": "Bearer gateway-token"}
    request_body = {
        "chapterKey": "refusal",
        "provider": "openai",
        "model": "gpt-5.6-luna",
        "items": [{"id": "p-1", "text": "A violent scene."}],
    }
    with TestClient(app, base_url="http://127.0.0.1") as client:
        client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers=headers,
        )
        first = client.post("/v1/translate", json=request_body, headers=headers)
        calls_after_first = calls
        second = client.post("/v1/translate", json=request_body, headers=headers)

    assert first.status_code == 502
    assert second.status_code == 502
    assert calls > calls_after_first


def test_openrouter_does_not_drop_response_format_on_unrelated_http_400(
    tmp_path: Path,
) -> None:
    seen_bodies: list[dict[str, Any]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        seen_bodies.append(json.loads(request.content))
        return httpx.Response(
            400,
            json={"error": {"message": "This model's maximum context length is 8192 tokens"}},
        )

    app = create_app(
        make_settings(tmp_path), cloud_transport=httpx.MockTransport(handler)
    )
    headers = {"Authorization": "Bearer gateway-token"}
    with TestClient(app, base_url="http://127.0.0.1") as client:
        client.put(
            "/v1/providers/openrouter/credential",
            json={"apiKey": "openrouter-secret"},
            headers=headers,
        )
        response = client.post(
            "/v1/translate",
            json={
                "chapterKey": "unrelated-400",
                "provider": "openrouter",
                "model": "vendor/model",
                "items": [{"id": "p-1", "text": "hello"}],
            },
            headers=headers,
        )

    assert response.status_code == 502
    assert len(seen_bodies) == 1
    assert "response_format" in seen_bodies[0]


def test_cloud_batch_keeps_translated_segments_when_one_segment_fails(
    tmp_path: Path,
) -> None:
    calls: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        ids = [item["id"] for item in json.loads(json.loads(request.content)["input"])["items"]]
        calls.append(ids)
        if "c" in ids:
            return httpx.Response(200, json={"output_text": "I'm sorry, I can't help with that."})
        return httpx.Response(
            200,
            json={
                "output_text": json.dumps(
                    {"translations": [{"id": i, "text": f"T-{i}"} for i in ids]}
                )
            },
        )

    segments = [SourceSegment(id=i, text=f"src {i}") for i in ("a", "b", "c", "d")]
    result = _openai_client_run(tmp_path, handler, segments)

    assert result.translations == {"a": "T-a", "b": "T-b", "d": "T-d"}
    assert list(result.failures) == ["c"]
    assert result.failures["c"].code == "invalid_cloud_provider_response"
    assert len(calls) <= MAX_CLOUD_CALLS_PER_BATCH


def test_cloud_batch_stops_billing_after_a_non_segment_error(tmp_path: Path) -> None:
    calls: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        ids = [item["id"] for item in json.loads(json.loads(request.content)["input"])["items"]]
        calls.append(ids)
        if len(ids) > 1:
            return httpx.Response(200, json={"output_text": '{"translations": []}'})
        if ids == ["a"]:
            return httpx.Response(
                200,
                json={"output_text": json.dumps({"translations": [{"id": "a", "text": "T-a"}]})},
            )
        return httpx.Response(429, json={"error": {"message": "rate limited"}})

    segments = [SourceSegment(id=i, text=f"src {i}") for i in ("a", "b", "c", "d")]
    result = _openai_client_run(tmp_path, handler, segments)

    assert result.translations == {"a": "T-a"}
    assert {k: f.code for k, f in result.failures.items()} == {
        "b": "cloud_provider_rate_limited",
        "c": "cloud_provider_rate_limited",
        "d": "cloud_provider_rate_limited",
    }
    # After the 429 on "b" the remaining half is not sent again.
    assert calls == [["a", "b", "c", "d"], ["a", "b"], ["a"], ["b"]]


def test_cloud_batch_where_every_segment_fails_still_raises(tmp_path: Path) -> None:
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"output_text": "I'm sorry, I can't help with that."})

    segments = [SourceSegment(id=i, text=f"src {i}") for i in ("a", "b")]
    with pytest.raises(CloudProviderError) as raised:
        _openai_client_run(tmp_path, handler, segments)

    assert raised.value.code == "invalid_cloud_provider_response"


def test_translate_endpoint_returns_per_item_failures_and_retries_only_them(
    tmp_path: Path,
) -> None:
    sent_texts: list[list[str]] = []
    refuse = {"text": "src bad"}

    async def handler(request: httpx.Request) -> httpx.Response:
        items = json.loads(json.loads(request.content)["input"])["items"]
        sent_texts.append([item["text"] for item in items])
        if any(item["text"] == refuse["text"] for item in items):
            return httpx.Response(200, json={"output_text": "I'm sorry, I can't help with that."})
        return httpx.Response(
            200,
            json={
                "output_text": json.dumps(
                    {"translations": [{"id": i["id"], "text": f"T {i['text']}"} for i in items]}
                )
            },
        )

    app = create_app(make_settings(tmp_path), cloud_transport=httpx.MockTransport(handler))
    headers = {"Authorization": "Bearer gateway-token"}
    body = {
        "chapterKey": "partial",
        "provider": "openai",
        "model": "gpt-5.6-luna",
        "items": [
            {"id": "p-1", "text": "src good"},
            {"id": "p-2", "text": "src bad"},
        ],
    }
    with TestClient(app, base_url="http://127.0.0.1") as client:
        client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers=headers,
        )
        first = client.post("/v1/translate", json=body, headers=headers)
        refuse["text"] = "never"
        sent_texts.clear()
        second = client.post("/v1/translate", json=body, headers=headers)

    assert first.status_code == 200
    items = {item["id"]: item for item in first.json()["translations"]}
    assert items["p-1"]["text"] == "T src good"
    assert items["p-1"]["error"] is None
    assert items["p-2"]["text"] is None
    assert items["p-2"]["cached"] is False
    assert items["p-2"]["error"]["code"] == "invalid_cloud_provider_response"
    assert items["p-2"]["error"]["message"]

    assert second.status_code == 200
    # The good segment came from cache; only the failed one was billed again.
    assert sent_texts == [["src bad"]]
    second_items = {item["id"]: item for item in second.json()["translations"]}
    assert second_items["p-1"]["cached"] is True
    assert second_items["p-2"]["text"] == "T src bad"
    assert second_items["p-2"]["error"] is None


def _chat_completion_ok() -> httpx.Response:
    return httpx.Response(
        200,
        json={
            "choices": [
                {
                    "message": {
                        "content": json.dumps(
                            {"translations": [{"id": "segment-0", "text": "OK"}]}
                        )
                    }
                }
            ]
        },
    )


def _openrouter_post(tmp_path: Path, handler: Any) -> httpx.Response:
    app = create_app(make_settings(tmp_path), cloud_transport=httpx.MockTransport(handler))
    headers = {"Authorization": "Bearer gateway-token"}
    with TestClient(app, base_url="http://127.0.0.1") as client:
        client.put(
            "/v1/providers/openrouter/credential",
            json={"apiKey": "openrouter-secret"},
            headers=headers,
        )
        return client.post(
            "/v1/translate",
            json={
                "chapterKey": "openrouter-fallback",
                "provider": "openrouter",
                "model": "vendor/no-schema-model",
                "items": [{"id": "p-1", "text": "hello"}],
            },
            headers=headers,
        )


def test_openrouter_reply_cut_by_a_content_filter_is_not_a_translation(
    tmp_path: Path,
) -> None:
    async def handler(_: httpx.Request) -> httpx.Response:
        reply = _chat_completion_ok().json()
        reply["choices"][0]["finish_reason"] = "content_filter"
        return httpx.Response(200, json=reply)

    response = _openrouter_post(tmp_path, handler)

    assert response.status_code == 502
    assert response.json()["error"]["code"] == "incomplete_cloud_provider_response"


def test_openrouter_retries_without_response_format_when_no_endpoint_supports_it(
    tmp_path: Path,
) -> None:
    seen_bodies: list[dict[str, Any]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        seen_bodies.append(body)
        if "response_format" in body:
            # OpenRouter's routing error when no provider for the model accepts a parameter.
            return httpx.Response(
                404,
                json={
                    "error": {
                        "message": "No endpoints found that can handle the requested "
                        "parameters. To learn more about provider routing, visit: "
                        "https://openrouter.ai/docs/provider-routing",
                        "code": 404,
                    }
                },
            )
        return _chat_completion_ok()

    response = _openrouter_post(tmp_path, handler)

    assert response.status_code == 200
    assert response.json()["translations"][0]["text"] == "OK"
    assert len(seen_bodies) == 2
    assert "response_format" not in seen_bodies[1]


def test_openrouter_does_not_retry_on_unrelated_404(tmp_path: Path) -> None:
    seen_bodies: list[dict[str, Any]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        seen_bodies.append(json.loads(request.content))
        return httpx.Response(
            404, json={"error": {"message": "Model vendor/x does not exist", "code": 404}}
        )

    response = _openrouter_post(tmp_path, handler)

    assert response.status_code == 502
    assert len(seen_bodies) == 1


def test_openrouter_retries_without_response_format_on_wrapped_provider_400(
    tmp_path: Path,
) -> None:
    seen_bodies: list[dict[str, Any]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        seen_bodies.append(body)
        if "response_format" in body:
            # OpenRouter wraps the upstream provider's rejection in metadata.raw.
            return httpx.Response(
                400,
                json={
                    "error": {
                        "message": "Provider returned error",
                        "code": 400,
                        "metadata": {
                            "raw": '{"error":{"message":"response_format is not supported"}}',
                            "provider_name": "Example",
                        },
                    }
                },
            )
        return _chat_completion_ok()

    response = _openrouter_post(tmp_path, handler)

    assert response.status_code == 200
    assert len(seen_bodies) == 2


_LINKED_SOURCE = "Before [[NT_LINK_0_START]]linked phrase[[NT_LINK_0_END]] after."
_UNLINKED_TRANSLATION = "連結前方 已翻譯連結 連結後方。"


def _openai_output(items: list[dict[str, str]], text: Any) -> httpx.Response:
    return httpx.Response(
        200,
        json={
            "output_text": json.dumps(
                {"translations": [{"id": i["id"], "text": text(i)} for i in items]}
            )
        },
    )


def _openai_items(request: httpx.Request) -> list[dict[str, str]]:
    return json.loads(json.loads(request.content)["input"])["items"]


def _post_openai(
    app: Any, items: list[dict[str, str]], *, repeat: int = 1
) -> list[httpx.Response]:
    headers = {"Authorization": "Bearer gateway-token"}
    body = {
        "chapterKey": "wp1",
        "provider": "openai",
        "model": "gpt-5.6-luna",
        "items": items,
    }
    with TestClient(app, base_url="http://127.0.0.1") as client:
        client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers=headers,
        )
        return [
            client.post("/v1/translate", json=body, headers=headers)
            for _ in range(repeat)
        ]


def test_failed_link_repair_keeps_the_paid_translation_uncached(
    tmp_path: Path,
) -> None:
    calls: list[list[dict[str, str]]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        items = _openai_items(request)
        calls.append(items)
        if items[0]["text"] == _LINKED_SOURCE:
            return _openai_output(items, lambda _: _UNLINKED_TRANSLATION)
        return httpx.Response(429, json={"error": {"message": "slow down"}})

    app = create_app(make_settings(tmp_path), cloud_transport=httpx.MockTransport(handler))
    first, second = _post_openai(
        app, [{"id": "p-1", "text": _LINKED_SOURCE}], repeat=2
    )

    assert first.status_code == 200
    item = first.json()["translations"][0]
    assert item["text"] == _UNLINKED_TRANSLATION
    assert item["error"] is None
    # A translation with broken link boundaries is never persisted server side.
    assert second.json()["translations"][0]["cached"] is False
    # Each request billed the primary call and attempted one repair call.
    assert len(calls) == 4


def test_link_repair_shares_the_primary_translation_call_budget(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    import app.cloud_providers as cloud_providers

    monkeypatch.setattr(cloud_providers, "MAX_CLOUD_CALLS_PER_BATCH", 1)
    calls = 0

    async def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        return _openai_output(_openai_items(request), lambda _: _UNLINKED_TRANSLATION)

    app = create_app(make_settings(tmp_path), cloud_transport=httpx.MockTransport(handler))
    [response] = _post_openai(app, [{"id": "p-1", "text": _LINKED_SOURCE}])

    assert response.status_code == 200
    assert response.json()["translations"][0]["text"] == _UNLINKED_TRANSLATION
    assert calls == 1


def test_cache_write_failure_still_returns_the_paid_translation(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    from app.cache import TranslationCache

    async def handler(request: httpx.Request) -> httpx.Response:
        return _openai_output(_openai_items(request), lambda i: f"T {i['text']}")

    async def locked_put_many(self: Any, _: Any) -> None:
        raise sqlite3.OperationalError("database is locked")

    app = create_app(make_settings(tmp_path), cloud_transport=httpx.MockTransport(handler))
    monkeypatch.setattr(TranslationCache, "put_many", locked_put_many)
    [response] = _post_openai(app, [{"id": "p-1", "text": "hello"}])

    assert response.status_code == 200
    assert response.json()["translations"][0]["text"] == "T hello"


def test_request_deadline_with_nothing_translated_returns_a_structured_504(
    tmp_path: Path,
) -> None:
    import asyncio

    async def handler(request: httpx.Request) -> httpx.Response:
        await asyncio.sleep(5)
        return _openai_output(_openai_items(request), lambda _: "late")

    app = create_app(
        make_settings(tmp_path, request_deadline_seconds=0.2),
        cloud_transport=httpx.MockTransport(handler),
    )
    [response] = _post_openai(app, [{"id": "p-1", "text": "hello"}])

    assert response.status_code == 504
    assert response.json()["error"]["code"] == "request_deadline_exceeded"


def test_request_deadline_keeps_and_caches_the_paid_half_of_a_batch(
    tmp_path: Path,
) -> None:
    import asyncio

    calls: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        items = _openai_items(request)
        calls.append([item["text"] for item in items])
        if len(items) > 1:
            return httpx.Response(200, json={"output_text": "{not json"})
        if items[0]["text"] == "first":
            return _openai_output(items, lambda i: f"T {i['text']}")
        await asyncio.sleep(5)
        return _openai_output(items, lambda _: "late")

    app = create_app(
        make_settings(tmp_path, request_deadline_seconds=0.5),
        cloud_transport=httpx.MockTransport(handler),
    )
    first, second = _post_openai(
        app,
        [{"id": "p-1", "text": "first"}, {"id": "p-2", "text": "second"}],
        repeat=2,
    )

    assert first.status_code == 200
    translations = first.json()["translations"]
    assert translations[0]["text"] == "T first"
    assert translations[1]["text"] is None
    assert translations[1]["error"]["code"] == "request_deadline_exceeded"
    # The paid half was cached: the retry only sends the failed segment.
    assert second.status_code == 504
    assert calls[3:] == [["second"]]


def test_client_disconnect_cancels_the_in_flight_cloud_call(tmp_path: Path) -> None:
    import asyncio

    from app.main import _await_or_cancel_on_disconnect

    started = asyncio.Event()
    cancelled = asyncio.Event()
    calls = 0

    async def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        started.set()
        try:
            await asyncio.Event().wait()
        except asyncio.CancelledError:
            cancelled.set()
            raise
        raise AssertionError("unreachable")

    class DisconnectingRequest:
        async def is_disconnected(self) -> bool:
            return started.is_set()

    async def run() -> None:
        settings = make_settings(tmp_path)
        store = ProviderCredentialStore(
            settings.sqlite_path, settings.configured_credential_encryption_key
        )
        await store.initialize()
        await store.save(TranslationProvider.OPENAI, "openai-secret")
        client = CloudProviderClient(settings, store, transport=httpx.MockTransport(handler))
        try:
            with pytest.raises(asyncio.CancelledError):
                await _await_or_cancel_on_disconnect(
                    DisconnectingRequest(),  # type: ignore[arg-type]
                    client.translate(
                        TranslationProvider.OPENAI,
                        [SourceSegment(id="a", text="src a")],
                        source_language="en",
                        target_language="zh-Hant-TW",
                        model="gpt-5.6-luna",
                    ),
                )
        finally:
            await client.close()

    asyncio.run(run())

    assert cancelled.is_set()
    assert calls == 1


def test_cloud_translation_log_reports_calls_without_text_or_secrets(
    tmp_path: Path, caplog: pytest.LogCaptureFixture
) -> None:
    async def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "output_text": json.dumps(
                    {"translations": [{"id": "segment-0", "text": "雲端譯文"}]},
                    ensure_ascii=False,
                )
            },
        )

    caplog.set_level("INFO", logger="app.main")
    app = create_app(
        make_settings(tmp_path), cloud_transport=httpx.MockTransport(handler)
    )
    payload = {
        "chapterKey": "cloud-chapter",
        "provider": "openai",
        "model": "gpt-5.6-luna",
        "items": [{"id": "p-1", "text": "unique-source-sentence"}],
    }
    headers = {"Authorization": "Bearer gateway-token"}
    with TestClient(app, base_url="http://127.0.0.1") as client:
        client.put(
            "/v1/providers/openai/credential",
            json={"apiKey": "openai-secret"},
            headers=headers,
        )
        client.post("/v1/translate", json=payload, headers=headers)
        client.post("/v1/translate", json=payload, headers=headers)

    lines = [
        record.getMessage()
        for record in caplog.records
        if record.getMessage().startswith("translate ")
    ]
    assert len(lines) == 2
    assert "provider=openai" in lines[0]
    assert "calls=1" in lines[0]
    assert "calls=0" in lines[1]
    for leaked in ("雲端譯文", "unique-source-sentence", "openai-secret", "gateway-token"):
        assert leaked not in caplog.text
