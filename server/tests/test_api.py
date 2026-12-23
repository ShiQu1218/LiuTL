from __future__ import annotations

import asyncio
import json
from pathlib import Path
from typing import Any

import httpx
import pytest
from fastapi.testclient import TestClient

import app.cache as cache_module
from app.cache import build_cache_namespace
from app.config import Settings
from app.main import _model_ids_match, create_app


def make_settings(tmp_path: Path, **overrides: Any) -> Settings:
    values: dict[str, Any] = {
        "sqlite_path": tmp_path / "translations.db",
        "lm_studio_base_url": "http://lm-studio.test/v1",
        "translation_model": "qwen3.5-9b",
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


def translation_transport(
    call_log: list[list[dict[str, str]]],
    model_log: list[str] | None = None,
) -> httpx.MockTransport:
    async def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/v1/models":
            return httpx.Response(
                200,
                json={
                    "object": "list",
                    "data": [
                        {
                            "id": "qwen3.5-9b"
                        }
                    ],
                },
            )
        assert request.url.path == "/v1/chat/completions"
        body = json.loads(request.content)
        response_format = body["response_format"]
        assert response_format["type"] == "json_schema"
        schema = response_format["json_schema"]
        assert schema["strict"] is True
        assert schema["schema"]["required"] == ["translations"]
        if model_log is not None:
            model_log.append(body["model"])
        system_prompt = body["messages"][0]["content"]
        assert "only the complete, direct translation" in system_prompt
        assert "Do not add translator notes, comments, explanations" in system_prompt
        assert "[[NT_LINK_<number>_START]]" in system_prompt
        prompt = json.loads(body["messages"][-1]["content"])
        call_log.append(prompt["items"])
        translated = [
            {"id": item["id"], "text": f"繁中：{item['text']}"}
            for item in reversed(prompt["items"])
        ]
        return httpx.Response(
            200,
            json={
                "model": body["model"],
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "role": "assistant",
                            "content": (
                                "```json\n"
                                + json.dumps(
                                    {"translations": translated}, ensure_ascii=False
                                )
                                + "\n```"
                            ),
                        }
                    }
                ],
            },
        )

    return httpx.MockTransport(handler)


def marker_dropping_transport(
    call_log: list[list[dict[str, str]]],
) -> httpx.MockTransport:
    async def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/v1/chat/completions"
        body = json.loads(request.content)
        prompt = json.loads(body["messages"][-1]["content"])
        items = prompt["items"]
        call_log.append(items)
        if len(call_log) == 1:
            translated = [
                {
                    "id": item["id"],
                    "text": "連結前方 已翻譯連結 連結後方。",
                }
                for item in items
            ]
        else:
            translations = {
                "Before": "連結前方",
                "linked phrase": "已翻譯連結",
                "after.": "連結後方。",
            }
            translated = [
                {"id": item["id"], "text": translations[item["text"]]}
                for item in items
            ]
        return httpx.Response(
            200,
            json={
                "model": body["model"],
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "role": "assistant",
                            "content": json.dumps(
                                {"translations": translated},
                                ensure_ascii=False,
                            ),
                        },
                    }
                ],
            },
        )

    return httpx.MockTransport(handler)


def request_body() -> dict[str, Any]:
    return {
        "chapterKey": "https://novel.test/book/1/chapter/2",
        "sourceLanguage": "ja",
        "targetLanguage": "zh-Hant-TW",
        "items": [
            {"id": "p-1", "text": "第一段"},
            {"id": "p-2", "text": "第二段"},
        ],
    }


def test_default_bind_is_loopback_and_matches_android_port() -> None:
    settings = Settings(_env_file=None)

    assert settings.app_host == "127.0.0.1"
    assert settings.app_port == 8787


def test_health_and_ready(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    app = create_app(
        make_settings(tmp_path), lm_transport=translation_transport(calls)
    )

    with TestClient(app, base_url="http://127.0.0.1") as client:
        namespace = build_cache_namespace("qwen3.5-9b", "2")
        assert client.get("/health").json() == {
            "status": "ok",
            "version": "0.2.1",
            "model": "qwen3.5-9b",
            "cacheNamespace": namespace,
        }
        response = client.get("/ready")

    assert response.status_code == 200
    assert response.json() == {
        "status": "ready",
        "cache": "ready",
        "lmStudio": "reachable",
        "model": "qwen3.5-9b",
        "modelAdvertised": True,
        "cacheNamespace": namespace,
    }


def test_translate_preserves_order_and_persists_cache(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    models: list[str] = []
    settings = make_settings(tmp_path)

    with TestClient(
        create_app(settings, lm_transport=translation_transport(calls, models)),
        base_url="http://127.0.0.1",
    ) as client:
        first = client.post("/v1/translate", json=request_body())

    assert first.status_code == 200
    assert first.json() == {
        "translations": [
            {"id": "p-1", "text": "繁中：第一段", "cached": False, "error": None},
            {"id": "p-2", "text": "繁中：第二段", "cached": False, "error": None},
        ],
        "model": "qwen3.5-9b",
        "cacheNamespace": build_cache_namespace("qwen3.5-9b", "2"),
    }
    assert len(calls) == 1
    assert models == ["qwen3.5-9b"]

    with TestClient(
        create_app(settings, lm_transport=translation_transport(calls)),
        base_url="http://127.0.0.1",
    ) as client:
        second = client.post("/v1/translate", json=request_body())

    assert second.status_code == 200
    assert all(item["cached"] for item in second.json()["translations"])
    assert len(calls) == 1


def test_translate_repairs_link_markers_dropped_by_the_model(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    settings = make_settings(tmp_path)
    body = {
        "chapterKey": "https://novel.test/chapter/linked",
        "sourceLanguage": "en",
        "targetLanguage": "zh-Hant-TW",
        "items": [
            {
                "id": "p-linked",
                "text": (
                    "Before [[NT_LINK_0_START]]linked phrase"
                    "[[NT_LINK_0_END]] after."
                ),
            }
        ],
    }

    with TestClient(
        create_app(settings, lm_transport=marker_dropping_transport(calls)),
        base_url="http://127.0.0.1",
    ) as client:
        first = client.post("/v1/translate", json=body)
        second = client.post("/v1/translate", json=body)

    assert first.status_code == 200
    assert first.json()["translations"] == [
        {
            "id": "p-linked",
            "text": (
                "連結前方 [[NT_LINK_0_START]]已翻譯連結"
                "[[NT_LINK_0_END]] 連結後方。"
            ),
            "cached": False,
            "error": None,
        }
    ]
    assert second.json()["translations"][0]["cached"] is True
    assert len(calls) == 2
    assert [item["text"] for item in calls[1]] == [
        "Before",
        "linked phrase",
        "after.",
    ]


def test_ephemeral_translation_never_reads_or_writes_server_cache(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    app = create_app(make_settings(tmp_path), lm_transport=translation_transport(calls))
    ephemeral_body = {**request_body(), "cacheMode": "ephemeral"}

    with TestClient(app, base_url="http://127.0.0.1") as client:
        first = client.post("/v1/translate", json=ephemeral_body)
        second = client.post("/v1/translate", json=ephemeral_body)
        persistent = client.post("/v1/translate", json=request_body())
        cached = client.post("/v1/translate", json=request_body())

    assert first.status_code == 200
    assert second.status_code == 200
    assert persistent.status_code == 200
    assert all(not item["cached"] for item in first.json()["translations"])
    assert all(not item["cached"] for item in second.json()["translations"])
    assert all(not item["cached"] for item in persistent.json()["translations"])
    assert all(item["cached"] for item in cached.json()["translations"])
    assert len(calls) == 3


def test_translate_model_override_changes_response_and_cache_namespace(
    tmp_path: Path,
) -> None:
    calls: list[list[dict[str, str]]] = []
    models: list[str] = []
    body = request_body()
    body["model"] = "  alternate-model  "

    with TestClient(
        create_app(
            make_settings(tmp_path),
            lm_transport=translation_transport(calls, models),
        ),
        base_url="http://127.0.0.1",
    ) as client:
        response = client.post("/v1/translate", json=body)

    assert response.status_code == 200
    assert response.json()["model"] == "alternate-model"
    assert response.json()["cacheNamespace"] == build_cache_namespace(
        "alternate-model", "2"
    )
    assert models == ["alternate-model"]


def test_translate_cache_is_isolated_by_requested_model(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    models: list[str] = []
    default_body = request_body()
    alternate_body = {**request_body(), "model": "alternate-model"}

    with TestClient(
        create_app(
            make_settings(tmp_path),
            lm_transport=translation_transport(calls, models),
        ),
        base_url="http://127.0.0.1",
    ) as client:
        default_first = client.post("/v1/translate", json=default_body)
        alternate_first = client.post("/v1/translate", json=alternate_body)
        default_second = client.post("/v1/translate", json=default_body)
        alternate_second = client.post("/v1/translate", json=alternate_body)

    assert not any(item["cached"] for item in default_first.json()["translations"])
    assert not any(item["cached"] for item in alternate_first.json()["translations"])
    assert all(item["cached"] for item in default_second.json()["translations"])
    assert all(item["cached"] for item in alternate_second.json()["translations"])
    assert models == ["qwen3.5-9b", "alternate-model"]
    assert default_first.json()["cacheNamespace"] != alternate_first.json()[
        "cacheNamespace"
    ]


@pytest.mark.parametrize("model", ["", "   ", "x" * 257])
def test_translate_rejects_invalid_model_id(tmp_path: Path, model: str) -> None:
    calls: list[list[dict[str, str]]] = []
    body = {**request_body(), "model": model}
    with TestClient(
        create_app(
            make_settings(tmp_path),
            lm_transport=translation_transport(calls),
        ),
        base_url="http://127.0.0.1",
    ) as client:
        response = client.post("/v1/translate", json=body)

    assert response.status_code == 422
    assert calls == []


def test_models_lists_advertised_models_with_namespaces_without_token(
    tmp_path: Path,
) -> None:
    async def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/v1/models"
        return httpx.Response(
            200,
            json={
                "data": [
                    {"id": "qwen3.5-9b"},
                    {"id": "another-model"},
                    {"id": "another-model"},
                    {"id": "  trimmed-model  "},
                    {"id": "   "},
                    {"id": "x" * 257},
                ]
            },
        )

    app = create_app(
        make_settings(tmp_path, api_bearer_token="test-secret"),
        lm_transport=httpx.MockTransport(handler),
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.get("/v1/models")

    assert response.status_code == 200
    assert response.json() == {
        "defaultModel": "qwen3.5-9b",
        "models": [
            {
                "id": "qwen3.5-9b",
                "cacheNamespace": build_cache_namespace("qwen3.5-9b", "2"),
            },
            {
                "id": "another-model",
                "cacheNamespace": build_cache_namespace("another-model", "2"),
            },
            {
                "id": "trimmed-model",
                "cacheNamespace": build_cache_namespace("trimmed-model", "2"),
            },
        ],
    }


def test_models_always_includes_configured_default_model(tmp_path: Path) -> None:
    async def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/v1/models"
        return httpx.Response(
            200,
            json={"data": [{"id": "loaded-model"}]},
        )

    settings = make_settings(tmp_path, translation_model="configured-alias")
    app = create_app(settings, lm_transport=httpx.MockTransport(handler))
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.get("/v1/models")

    assert response.status_code == 200
    assert response.json()["defaultModel"] == "configured-alias"
    assert [item["id"] for item in response.json()["models"]] == [
        "configured-alias",
        "loaded-model",
    ]


def test_models_error_does_not_expose_upstream_detail(tmp_path: Path) -> None:
    upstream_secret = r"C:\private\models\secret-model.gguf"

    async def handler(_: httpx.Request) -> httpx.Response:
        return httpx.Response(
            500,
            json={"error": {"message": f"Failed to load {upstream_secret}"}},
        )

    app = create_app(
        make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.get("/v1/models")

    assert response.status_code == 503
    assert response.json() == {
        "error": {
            "code": "lm_studio_not_ready",
            "message": "LM Studio readiness check returned HTTP 500",
        }
    }
    assert upstream_secret not in response.text


def test_cache_key_changes_with_language_model_prompt_chapter_and_source(
    tmp_path: Path,
) -> None:
    calls: list[list[dict[str, str]]] = []
    body = request_body()

    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=translation_transport(calls)),
        base_url="http://127.0.0.1",
    ) as client:
        assert client.post("/v1/translate", json=body).status_code == 200
        changed_language = {**body, "targetLanguage": "zh-Hant-HK"}
        assert client.post("/v1/translate", json=changed_language).status_code == 200
        changed_chapter = {**body, "chapterKey": "another-chapter"}
        assert client.post("/v1/translate", json=changed_chapter).status_code == 200
        changed_source = {
            **body,
            "items": [{"id": "p-1", "text": "已修改"}],
        }
        assert client.post("/v1/translate", json=changed_source).status_code == 200

    with TestClient(
        create_app(
            make_settings(tmp_path, translation_model="another-model"),
            lm_transport=translation_transport(calls),
        ),
        base_url="http://127.0.0.1",
    ) as client:
        assert client.post("/v1/translate", json=body).status_code == 200

    with TestClient(
        create_app(
            make_settings(tmp_path, prompt_version="3"),
            lm_transport=translation_transport(calls),
        ),
        base_url="http://127.0.0.1",
    ) as client:
        assert client.post("/v1/translate", json=body).status_code == 200

    assert len(calls) == 6


def test_blank_text_is_cached_without_calling_lm_studio(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    body = {
        "chapterKey": "blank",
        "items": [{"id": "space", "text": " \n"}],
    }
    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=translation_transport(calls)),
        base_url="http://127.0.0.1",
    ) as client:
        first = client.post("/v1/translate", json=body)
        second = client.post("/v1/translate", json=body)

    assert first.json()["translations"] == [
        {"id": "space", "text": " \n", "cached": False, "error": None}
    ]
    assert second.json()["translations"][0]["cached"] is True
    assert calls == []


def test_non_translatable_symbols_and_numbers_bypass_lm_studio(
    tmp_path: Path,
) -> None:
    calls: list[list[dict[str, str]]] = []
    body = {
        "chapterKey": "symbols",
        "sourceLanguage": "ja",
        "targetLanguage": "zh-Hant-TW",
        "items": [
            {"id": "stars", "text": "***"},
            {"id": "dashes", "text": "———"},
            {"id": "ornament", "text": "◆◇◆"},
            {"id": "ellipsis", "text": "..."},
            {"id": "date", "text": "2026/01/01"},
            {"id": "number", "text": "123"},
            {
                "id": "linked-number",
                "text": "[[NT_LINK_0_START]]42[[NT_LINK_0_END]]",
            },
            {"id": "prose", "text": "第一段"},
        ],
    }
    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=translation_transport(calls)),
        base_url="http://127.0.0.1",
    ) as client:
        first = client.post("/v1/translate", json=body)
        second = client.post("/v1/translate", json=body)

    assert first.status_code == 200
    assert first.json()["translations"] == [
        {"id": "stars", "text": "***", "cached": False, "error": None},
        {"id": "dashes", "text": "———", "cached": False, "error": None},
        {"id": "ornament", "text": "◆◇◆", "cached": False, "error": None},
        {"id": "ellipsis", "text": "...", "cached": False, "error": None},
        {"id": "date", "text": "2026/01/01", "cached": False, "error": None},
        {"id": "number", "text": "123", "cached": False, "error": None},
        {
            "id": "linked-number",
            "text": "[[NT_LINK_0_START]]42[[NT_LINK_0_END]]",
            "cached": False,
            "error": None,
        },
        {"id": "prose", "text": "繁中：第一段", "cached": False, "error": None},
    ]
    assert len(calls) == 1
    assert [item["text"] for item in calls[0]] == ["第一段"]
    assert second.status_code == 200
    assert all(item["cached"] for item in second.json()["translations"])
    assert len(calls) == 1


def test_optional_bearer_token(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    app = create_app(
        make_settings(tmp_path, api_bearer_token="test-secret"),
        lm_transport=translation_transport(calls),
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        missing = client.post("/v1/translate", json=request_body())
        wrong = client.post(
            "/v1/translate",
            json=request_body(),
            headers={"Authorization": "Bearer wrong"},
        )
        accepted = client.post(
            "/v1/translate",
            json=request_body(),
            headers={"Authorization": "Bearer test-secret"},
        )

    assert missing.status_code == 401
    assert missing.headers["www-authenticate"] == "Bearer"
    assert wrong.status_code == 401
    assert accepted.status_code == 200


@pytest.mark.parametrize(
    ("method", "path"),
    [
        ("GET", "/v1/providers"),
        ("GET", "/v1/models?provider=openai"),
        ("POST", "/v1/translate"),
    ],
)
def test_non_ascii_bearer_token_is_rejected_with_401(
    tmp_path: Path, method: str, path: str
) -> None:
    app = create_app(
        make_settings(tmp_path, api_bearer_token="test-secret"),
        lm_transport=translation_transport([]),
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.request(
            method,
            path,
            json=request_body() if method == "POST" else None,
            headers=[(b"Authorization", "Bearer é".encode("utf-8"))],
        )

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"


@pytest.mark.parametrize(
    ("method", "path"),
    [("GET", "/v1/providers"), ("POST", "/v1/translate")],
)
def test_non_ascii_configured_token_matches_its_utf8_header_bytes(
    tmp_path: Path, method: str, path: str
) -> None:
    app = create_app(
        make_settings(tmp_path, api_bearer_token="sécret-token"),
        lm_transport=translation_transport([]),
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.request(
            method,
            path,
            json=request_body() if method == "POST" else None,
            headers=[
                (b"Authorization", "Bearer sécret-token".encode("utf-8"))
            ],
        )

    assert response.status_code == 200


def test_bearer_auth_happens_before_large_or_malformed_body(tmp_path: Path) -> None:
    app = create_app(
        make_settings(
            tmp_path,
            api_bearer_token="test-secret",
            max_request_bytes=1024,
        ),
        lm_transport=translation_transport([]),
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post(
            "/v1/translate",
            content=b"{" * 2048,
            headers={"Content-Type": "application/json"},
        )

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"


def test_request_body_limit_applies_before_json_parsing(tmp_path: Path) -> None:
    app = create_app(
        make_settings(tmp_path, max_request_bytes=1024),
        lm_transport=translation_transport([]),
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        content_length_response = client.post(
            "/v1/translate",
            content=b"x" * 1025,
            headers={"Content-Type": "application/json"},
        )

    assert content_length_response.status_code == 413
    assert content_length_response.json()["error"]["code"] == "request_too_large"


def test_request_body_limit_counts_chunked_asgi_messages(tmp_path: Path) -> None:
    app = create_app(
        make_settings(tmp_path, max_request_bytes=1024),
        lm_transport=translation_transport([]),
    )
    incoming = iter(
        [
            {"type": "http.request", "body": b"x" * 600, "more_body": True},
            {"type": "http.request", "body": b"y" * 600, "more_body": False},
        ]
    )
    outgoing: list[dict[str, Any]] = []

    async def receive() -> dict[str, Any]:
        return next(incoming)

    async def send(message: dict[str, Any]) -> None:
        outgoing.append(message)

    scope = {
        "type": "http",
        "asgi": {"version": "3.0"},
        "http_version": "1.1",
        "method": "POST",
        "scheme": "http",
        "path": "/v1/translate",
        "raw_path": b"/v1/translate",
        "query_string": b"",
        "headers": [
            (b"host", b"127.0.0.1:8787"),
            (b"content-type", b"application/json"),
        ],
        "client": ("127.0.0.1", 12345),
        "server": ("testserver", 80),
        "root_path": "",
    }

    asyncio.run(app(scope, receive, send))

    response_start = next(
        message for message in outgoing if message["type"] == "http.response.start"
    )
    response_body = next(
        message for message in outgoing if message["type"] == "http.response.body"
    )
    assert response_start["status"] == 413
    assert json.loads(response_body["body"])["error"]["code"] == "request_too_large"


def test_configured_batch_limits_return_clear_error(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    app = create_app(
        make_settings(tmp_path, max_batch_items=1),
        lm_transport=translation_transport(calls),
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post("/v1/translate", json=request_body())

    assert response.status_code == 413
    assert response.json()["error"]["code"] == "batch_too_large"
    assert calls == []


@pytest.mark.parametrize(
    ("overrides", "items", "expected_code"),
    [
        (
            {"max_item_chars": 2},
            [{"id": "p-1", "text": "abc"}],
            "item_too_large",
        ),
        (
            {"max_batch_chars": 4},
            [
                {"id": "p-1", "text": "abc"},
                {"id": "p-2", "text": "de"},
            ],
            "batch_text_too_large",
        ),
    ],
)
def test_configured_character_limits_return_413(
    tmp_path: Path,
    overrides: dict[str, int],
    items: list[dict[str, str]],
    expected_code: str,
) -> None:
    calls: list[list[dict[str, str]]] = []
    app = create_app(
        make_settings(tmp_path, **overrides),
        lm_transport=translation_transport(calls),
    )
    body = request_body()
    body["items"] = items
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post("/v1/translate", json=body)

    assert response.status_code == 413
    assert response.json()["error"]["code"] == expected_code
    assert calls == []


def test_item_count_above_schema_legacy_cap_uses_runtime_413(tmp_path: Path) -> None:
    calls: list[list[dict[str, str]]] = []
    app = create_app(
        make_settings(tmp_path),
        lm_transport=translation_transport(calls),
    )
    body = request_body()
    body["items"] = [
        {"id": f"p-{index}", "text": "x"} for index in range(201)
    ]
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post("/v1/translate", json=body)

    assert response.status_code == 413
    assert response.json()["error"]["code"] == "batch_too_large"
    assert calls == []


def test_malformed_lm_studio_output_returns_bad_gateway(tmp_path: Path) -> None:
    async def handler(_: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {"content": "not translation json"},
                    }
                ]
            },
        )

    app = create_app(
        make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post("/v1/translate", json=request_body())

    assert response.status_code == 502
    assert response.json()["error"]["code"] == "invalid_lm_studio_response"


def test_truncated_lm_output_is_never_cached(tmp_path: Path) -> None:
    calls = 0
    requested_models: list[str] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        requested_models.append(json.loads(request.content)["model"])
        translated = {
            "translations": [
                {"id": "segment-0", "text": "繁中：第一段"},
                {"id": "segment-1", "text": "繁中：第二段"},
            ]
        }
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "finish_reason": "length",
                        "message": {"content": json.dumps(translated)},
                    }
                ]
            },
        )

    app = create_app(
        make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)
    )
    body = {**request_body(), "model": "alternate-model"}
    with TestClient(app, base_url="http://127.0.0.1") as client:
        first = client.post("/v1/translate", json=body)
        second = client.post("/v1/translate", json=body)

    assert first.status_code == 502
    assert second.status_code == 502
    assert first.json()["error"]["code"] == "incomplete_lm_studio_response"
    # Each request tries the pair, then each segment alone.
    assert calls == 6
    assert requested_models == ["alternate-model"] * 6


def test_ready_rejects_unavailable_model(tmp_path: Path) -> None:
    async def handler(_: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"data": [{"id": "another-model"}]})

    app = create_app(
        make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.get("/ready")

    assert response.status_code == 503
    assert response.json() == {
        "error": {
            "code": "model_not_available",
            "message": (
                "The configured translation model is not advertised by LM Studio"
            ),
        }
    }


def test_model_matching_requires_the_identifier_sent_to_inference() -> None:
    assert _model_ids_match("qwen3.5-9b", "qwen3.5-9b")
    assert not _model_ids_match(
        "qwen3.5-9b",
        "lmstudio-community/qwen3.5-9b-GGUF/qwen3.5-9b-Q4_K_M.gguf",
    )
    assert not _model_ids_match("model-1", "publisher/model-10-Q4_K_M.gguf")


def test_cache_namespace_changes_with_model_and_prompt_version(tmp_path: Path) -> None:
    transport = translation_transport([])
    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=transport),
        base_url="http://127.0.0.1",
    ) as client:
        original = client.get("/health").json()["cacheNamespace"]

    with TestClient(
        create_app(
            make_settings(tmp_path, translation_model="new-model"),
            lm_transport=translation_transport([]),
        ),
        base_url="http://127.0.0.1",
    ) as client:
        model_changed = client.get("/health").json()["cacheNamespace"]

    with TestClient(
        create_app(
            make_settings(tmp_path, prompt_version="3"),
            lm_transport=translation_transport([]),
        ),
        base_url="http://127.0.0.1",
    ) as client:
        prompt_changed = client.get("/health").json()["cacheNamespace"]

    assert len({original, model_changed, prompt_changed}) == 3
    assert original.startswith("sha256:")
    assert "qwen" not in original


def test_prompt_revision_expires_both_caches_without_env_changes(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    def keys() -> tuple[str, str]:
        identity = cache_module.CacheIdentity("chapter", "model", "1", "ja", "zh-TW", "text")
        return build_cache_namespace("model", "1"), identity.key

    before = keys()
    monkeypatch.setattr(cache_module, "PROMPT_REVISION", 999)

    assert all(old != new for old, new in zip(before, keys(), strict=True))


def test_cache_namespace_changes_with_cache_schema(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    original = build_cache_namespace("model", "prompt-v1")
    monkeypatch.setattr(
        cache_module,
        "CACHE_SCHEMA_VERSION",
        cache_module.CACHE_SCHEMA_VERSION + 1,
    )

    assert build_cache_namespace("model", "prompt-v1") != original


def test_lm_studio_error_does_not_expose_upstream_detail(tmp_path: Path) -> None:
    secret_path = r"C:\private\models\secret-model.gguf"

    async def handler(_: httpx.Request) -> httpx.Response:
        return httpx.Response(
            400,
            json={"error": {"message": f"Failed to load {secret_path}"}},
        )

    app = create_app(
        make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post("/v1/translate", json=request_body())

    assert response.status_code == 502
    assert response.json() == {
        "error": {
            "code": "lm_studio_error",
            "message": "LM Studio request failed with HTTP 400",
        }
    }
    assert secret_path not in response.text


def test_preceding_context_is_forwarded_without_affecting_cache_identity(
    tmp_path: Path,
) -> None:
    user_payloads: list[dict[str, Any]] = []
    system_prompts: list[str] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        system_prompts.append(body["messages"][0]["content"])
        prompt = json.loads(body["messages"][-1]["content"])
        user_payloads.append(prompt)
        translated = [
            {"id": item["id"], "text": f"繁中：{item['text']}"}
            for item in prompt["items"]
        ]
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "content": json.dumps(
                                {"translations": translated}, ensure_ascii=False
                            )
                        },
                    }
                ]
            },
        )

    app = create_app(
        make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)
    )
    with_context = {
        **request_body(),
        "precedingContext": [
            {"source": "Aria looked up.", "translation": "艾莉亞抬起頭。"},
            {"source": "The wind shifted."},
        ],
    }
    with_different_context = {
        **request_body(),
        "precedingContext": [
            {"source": "Another entry point.", "translation": "另一個進入點。"}
        ],
    }

    with TestClient(app, base_url="http://127.0.0.1") as client:
        first = client.post("/v1/translate", json=with_context)
        second = client.post("/v1/translate", json=with_different_context)
        third = client.post("/v1/translate", json=request_body())
        too_many = client.post(
            "/v1/translate",
            json={
                **request_body(),
                "precedingContext": [{"source": f"s-{i}"} for i in range(7)],
            },
        )

    assert first.status_code == 200
    assert second.status_code == 200
    assert third.status_code == 200
    assert too_many.status_code == 422
    assert len(user_payloads) == 1
    assert user_payloads[0]["precedingContext"] == [
        {"source": "Aria looked up.", "translation": "艾莉亞抬起頭。"},
        {"source": "The wind shifted."},
    ]
    assert "never translate or include precedingContext" in system_prompts[0]
    assert all(item["cached"] for item in second.json()["translations"])
    assert all(item["cached"] for item in third.json()["translations"])


def test_loopback_server_rejects_a_rebinding_host_header(tmp_path: Path) -> None:
    app = create_app(make_settings(tmp_path), lm_transport=translation_transport([]))

    with TestClient(app, base_url="http://127.0.0.1") as client:
        rejected = client.get("/health", headers={"Host": "evil.example:8787"})
        allowed = [
            client.get("/health", headers={"Host": host}).status_code
            for host in ("127.0.0.1:8787", "localhost:8787", "[::1]:8787")
        ]

    assert rejected.status_code == 400
    assert allowed == [200, 200, 200]


def test_tailscale_serve_host_is_trusted(tmp_path: Path) -> None:
    app = create_app(
        make_settings(
            tmp_path,
            api_exposure_host="node.tail0000.ts.net",
            api_bearer_token="x" * 32,
            tailscale_serve_enabled=True,
        ),
        lm_transport=translation_transport([]),
    )

    with TestClient(app, base_url="http://127.0.0.1") as client:
        serve = client.get("/health", headers={"Host": "node.tail0000.ts.net"})
        local = client.get("/health", headers={"Host": "127.0.0.1:8787"})
        rejected = client.get("/health", headers={"Host": "evil.example"})

    assert (serve.status_code, local.status_code) == (200, 200)
    assert rejected.status_code == 400


def test_container_loopback_publication_trusts_host_loopback(tmp_path: Path) -> None:
    app = create_app(
        make_settings(tmp_path, app_host="0.0.0.0", api_exposure_host="127.0.0.1"),
        lm_transport=translation_transport([]),
    )

    with TestClient(app, base_url="http://127.0.0.1") as client:
        published = client.get("/health", headers={"Host": "127.0.0.1:8787"})
        rejected = client.get("/health", headers={"Host": "evil.example"})

    assert published.status_code == 200
    assert rejected.status_code == 400


def test_token_protected_wildcard_bind_accepts_any_host(tmp_path: Path) -> None:
    app = create_app(
        make_settings(tmp_path, app_host="0.0.0.0", api_bearer_token="x" * 32),
        lm_transport=translation_transport([]),
    )

    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.get("/health", headers={"Host": "100.64.0.10:8787"})

    assert response.status_code == 200


def test_translate_returns_per_item_failures_for_local_server(tmp_path: Path) -> None:
    calls: list[list[str]] = []
    refuse = {"text": "第二段"}

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        items = json.loads(body["messages"][-1]["content"])["items"]
        calls.append([item["text"] for item in items])
        if any(item["text"] == refuse["text"] for item in items):
            translated: list[dict[str, str]] = []
        else:
            translated = [{"id": i["id"], "text": f"繁中：{i['text']}"} for i in items]
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "content": json.dumps(
                                {"translations": translated}, ensure_ascii=False
                            )
                        },
                    }
                ]
            },
        )

    settings = make_settings(tmp_path)
    with TestClient(
        create_app(settings, lm_transport=httpx.MockTransport(handler)),
        base_url="http://127.0.0.1",
    ) as client:
        first = client.post("/v1/translate", json=request_body())
        refuse["text"] = "never"
        calls.clear()
        second = client.post("/v1/translate", json=request_body())

    assert first.status_code == 200
    items = {item["id"]: item for item in first.json()["translations"]}
    assert items["p-1"] == {
        "id": "p-1",
        "text": "繁中：第一段",
        "cached": False,
        "error": None,
    }
    assert items["p-2"]["text"] is None
    assert items["p-2"]["error"]["code"] == "invalid_lm_studio_response"

    assert second.status_code == 200
    # The translated segment was cached; only the failed one is sent again.
    assert calls == [["第二段"]]
    assert second.json()["translations"][1]["text"] == "繁中：第二段"


def _translation_log_lines(caplog: pytest.LogCaptureFixture) -> list[str]:
    return [
        record.getMessage()
        for record in caplog.records
        if record.name == "app.main" and record.getMessage().startswith("translate ")
    ]


def test_translate_logs_one_summary_line_without_text(
    tmp_path: Path, caplog: pytest.LogCaptureFixture
) -> None:
    refuse = {"text": "第二段"}

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        items = json.loads(body["messages"][-1]["content"])["items"]
        translated = [
            {"id": i["id"], "text": f"譯文{i['text']}"}
            for i in items
            if i["text"] != refuse["text"]
        ]
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "content": json.dumps(
                                {"translations": translated}, ensure_ascii=False
                            )
                        },
                    }
                ]
            },
        )

    caplog.set_level("INFO", logger="app.main")
    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)),
        base_url="http://127.0.0.1",
    ) as client:
        client.post("/v1/translate", json=request_body())
        refuse["text"] = "never"
        client.post("/v1/translate", json=request_body())

    first, second = _translation_log_lines(caplog)
    assert "provider=local_server" in first
    assert "model='qwen3.5-9b'" in first
    assert "outcome=ok" in first
    assert "items=2 cached=0 failed=1" in first
    assert "failed_codes=invalid_lm_studio_response:1" in first
    assert "elapsed_ms=" in first
    assert "items=2 cached=1 failed=0 failed_codes=-" in second
    for text in ("第一段", "第二段", "譯文"):
        assert text not in caplog.text


def test_translate_logs_failed_request_with_error_code(
    tmp_path: Path, caplog: pytest.LogCaptureFixture
) -> None:
    async def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("refused", request=request)

    caplog.set_level("INFO", logger="app.main")
    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)),
        base_url="http://127.0.0.1",
    ) as client:
        response = client.post("/v1/translate", json=request_body())

    (line,) = _translation_log_lines(caplog)
    code = response.json()["error"]["code"]
    assert "outcome=error" in line
    assert f"status={response.status_code}" in line
    assert f"code={code}" in line
    assert "第一段" not in caplog.text


def test_translate_logs_a_cancelled_request(
    tmp_path: Path, caplog: pytest.LogCaptureFixture, monkeypatch: pytest.MonkeyPatch
) -> None:
    import app.main as main_module

    async def cancelled(*_: Any, **__: Any) -> Any:
        raise asyncio.CancelledError

    monkeypatch.setattr(main_module, "_await_or_cancel_on_disconnect", cancelled)
    caplog.set_level("INFO", logger="app.main")
    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=translation_transport([])),
        base_url="http://127.0.0.1",
    ) as client:
        with pytest.raises(BaseException):
            client.post("/v1/translate", json=request_body())

    (line,) = _translation_log_lines(caplog)
    assert "outcome=cancelled" in line


def test_lm_studio_request_deadline_keeps_the_finished_segment(tmp_path: Path) -> None:
    import asyncio

    calls: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        items = json.loads(body["messages"][-1]["content"])["items"]
        calls.append([item["text"] for item in items])
        if len(items) > 1:
            content = "not json"
        elif items[0]["text"] == "第一段":
            content = json.dumps(
                {"translations": [{"id": items[0]["id"], "text": "譯一"}]},
                ensure_ascii=False,
            )
        else:
            await asyncio.sleep(5)
            content = "late"
        return httpx.Response(
            200,
            json={"choices": [{"finish_reason": "stop", "message": {"content": content}}]},
        )

    app = create_app(
        make_settings(tmp_path, request_deadline_seconds=0.5),
        lm_transport=httpx.MockTransport(handler),
    )
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post("/v1/translate", json=request_body())

    assert response.status_code == 200
    first, second = response.json()["translations"]
    assert first["text"] == "譯一"
    assert second["text"] is None
    assert second["error"]["code"] == "request_deadline_exceeded"


def _completion(items: list[dict[str, str]], texts: dict[str, str]) -> httpx.Response:
    translated = [{"id": item["id"], "text": texts[item["text"]]} for item in items]
    content = json.dumps({"translations": translated}, ensure_ascii=False)
    return httpx.Response(
        200,
        json={"choices": [{"finish_reason": "stop", "message": {"content": content}}]},
    )


def test_cancelled_request_still_caches_segments_already_paid_for(
    tmp_path: Path,
) -> None:
    calls: list[list[str]] = []
    cancel_unfinished = [True]

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        items = json.loads(body["messages"][-1]["content"])["items"]
        calls.append([item["text"] for item in items])
        if cancel_unfinished[0] and len(items) > 1:
            # Malformed reply: the batch is split and retried in halves.
            return httpx.Response(
                200,
                json={"choices": [{"finish_reason": "stop", "message": {"content": "x"}}]},
            )
        if cancel_unfinished[0] and items[0]["text"] == "第二段":
            # The client disconnects while the second half is still running.
            raise asyncio.CancelledError
        return _completion(items, {"第一段": "譯一", "第二段": "譯二"})

    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)),
        base_url="http://127.0.0.1",
    ) as client:
        with pytest.raises(BaseException):
            client.post("/v1/translate", json=request_body())
        cancel_unfinished[0] = False
        calls.clear()
        response = client.post("/v1/translate", json=request_body())

    assert response.status_code == 200
    first, second = response.json()["translations"]
    assert (first["text"], first["cached"]) == ("譯一", True)
    assert (second["text"], second["cached"]) == ("譯二", False)
    assert calls == [["第二段"]]


def test_cancel_during_link_repair_caches_valid_segments_but_not_broken_links(
    tmp_path: Path,
) -> None:
    linked = "Before [[NT_LINK_0_START]]linked phrase[[NT_LINK_0_END]] after."
    calls: list[list[str]] = []
    cancel_repair = [True]

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        items = json.loads(body["messages"][-1]["content"])["items"]
        calls.append([item["text"] for item in items])
        if cancel_repair[0] and items[0]["text"] == "Before":
            raise asyncio.CancelledError
        return _completion(
            items,
            {
                "Plain.": "純文字。",
                # Markers dropped: the segment needs link repair.
                linked: "連結前方 已翻譯連結 連結後方。",
                "Before": "連結前方",
                "linked phrase": "已翻譯連結",
                "after.": "連結後方。",
            },
        )

    body = {
        "chapterKey": "https://novel.test/chapter/linked",
        "sourceLanguage": "en",
        "targetLanguage": "zh-Hant-TW",
        "items": [{"id": "p-plain", "text": "Plain."}, {"id": "p-linked", "text": linked}],
    }
    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)),
        base_url="http://127.0.0.1",
    ) as client:
        with pytest.raises(BaseException):
            client.post("/v1/translate", json=body)
        cancel_repair[0] = False
        calls.clear()
        response = client.post("/v1/translate", json=body)

    assert response.status_code == 200
    plain, repaired = response.json()["translations"]
    assert (plain["text"], plain["cached"]) == ("純文字。", True)
    assert repaired["cached"] is False
    assert "[[NT_LINK_0_START]]" in repaired["text"]
    assert calls[0] == [linked]


def test_unexpected_glossary_error_after_translation_keeps_paid_segments_cached(
    tmp_path: Path,
) -> None:
    calls: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        items = json.loads(body["messages"][-1]["content"])["items"]
        calls.append([item["text"] for item in items])
        translated = [{"id": item["id"], "text": "譯" + item["text"]} for item in items]
        content = json.dumps(
            {"translations": translated, "termCandidates": []}, ensure_ascii=False
        )
        return httpx.Response(
            200,
            json={"choices": [{"finish_reason": "stop", "message": {"content": content}}]},
        )

    app = create_app(
        make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)
    )
    with TestClient(
        app, base_url="http://127.0.0.1", raise_server_exceptions=False
    ) as client:
        glossary = app.state.glossary

        async def collect(*_: Any, **__: Any) -> bool:
            return True

        async def explode(*_: Any, **__: Any) -> bool:
            raise RuntimeError("glossary bug")

        original_collect = glossary.should_collect_candidate_analysis
        original_record = glossary.record_successful_candidate_analysis
        glossary.should_collect_candidate_analysis = collect
        glossary.record_successful_candidate_analysis = explode
        failed = client.post("/v1/translate", json=request_body())
        glossary.should_collect_candidate_analysis = original_collect
        glossary.record_successful_candidate_analysis = original_record
        retried = client.post("/v1/translate", json=request_body())

    assert failed.status_code == 500
    assert [item["cached"] for item in retried.json()["translations"]] == [True, True]
    assert len(calls) == 1


def test_cancel_during_link_repair_caches_segments_whose_repair_parts_were_paid(
    tmp_path: Path,
) -> None:
    first = "A0 [[NT_LINK_0_START]]A1[[NT_LINK_0_END]] A2."
    second = "B0 [[NT_LINK_0_START]]B1[[NT_LINK_0_END]] B2."
    calls: list[list[str]] = []
    cancel_repair = [True]

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        items = json.loads(body["messages"][-1]["content"])["items"]
        texts = [item["text"] for item in items]
        calls.append(texts)
        if cancel_repair[0] and texts == ["A0", "A1", "A2.", "B0", "B1", "B2."]:
            # Malformed reply: the repair batch is split and retried in halves.
            return httpx.Response(
                200,
                json={"choices": [{"finish_reason": "stop", "message": {"content": "x"}}]},
            )
        if cancel_repair[0] and texts[0] == "B0":
            # The client disconnects while the second repair half is still running.
            raise asyncio.CancelledError
        return _completion(
            items,
            {
                # Markers dropped: both segments need link repair.
                first: "甲零 甲一 甲二。",
                second: "乙零 乙一 乙二。",
                "A0": "甲零",
                "A1": "甲一",
                "A2.": "甲二。",
                "B0": "乙零",
                "B1": "乙一",
                "B2.": "乙二。",
            },
        )

    body = {
        "chapterKey": "https://novel.test/chapter/two-links",
        "sourceLanguage": "en",
        "targetLanguage": "zh-Hant-TW",
        "items": [{"id": "p-a", "text": first}, {"id": "p-b", "text": second}],
    }
    with TestClient(
        create_app(make_settings(tmp_path), lm_transport=httpx.MockTransport(handler)),
        base_url="http://127.0.0.1",
    ) as client:
        with pytest.raises(BaseException):
            client.post("/v1/translate", json=body)
        cancel_repair[0] = False
        calls.clear()
        response = client.post("/v1/translate", json=body)

    assert response.status_code == 200
    repaired_first, repaired_second = response.json()["translations"]
    # The first segment's repair parts were paid for, so it is cached already repaired.
    assert repaired_first["cached"] is True
    assert repaired_first["text"] == (
        "甲零 [[NT_LINK_0_START]]甲一[[NT_LINK_0_END]] 甲二。"
    )
    assert repaired_second["cached"] is False
    assert calls[0] == [second]
