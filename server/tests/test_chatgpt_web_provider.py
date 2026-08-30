from __future__ import annotations

import asyncio
import json
from pathlib import Path
from typing import Any

import httpx
import pytest
from cryptography.fernet import Fernet
from fastapi.testclient import TestClient

from app.cache import build_cache_namespace
from app.chatgpt_web_provider import ChatGPTWebProvider
from app.config import Settings
from app.main import create_app


def make_settings(tmp_path: Path, **overrides: Any) -> Settings:
    values: dict[str, Any] = {
        "sqlite_path": tmp_path / "translations.db",
        "lm_studio_base_url": "http://lm-studio.test/v1",
        "translation_model": "qwen3.5-9b",
        "api_bearer_token": "gateway-token",
        "credential_encryption_key": Fernet.generate_key().decode("ascii"),
        "chatgpt_web_bridge_url": "http://127.0.0.1:8765",
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


def sse(event: str, payload: dict[str, object]) -> str:
    return f"event: {event}\ndata: {json.dumps(payload, ensure_ascii=False)}\n\n"


def test_chatgpt_web_translation_stream_is_proxied_and_cached(tmp_path: Path) -> None:
    requests: list[httpx.Request] = []
    final_text = json.dumps(
        {"translations": [{"id": "segment-0", "text": "網頁譯文"}]},
        ensure_ascii=False,
    )

    async def handler(request: httpx.Request) -> httpx.Response:
        requests.append(request)
        assert request.url.host == "127.0.0.1"
        assert request.url.port == 8765
        if request.method == "GET":
            assert request.url.path == "/v1/models"
            return httpx.Response(200, json={"models": [{"id": "chatgpt-web"}]})
        assert request.method == "POST"
        assert request.url.path == "/v1/translate"
        body = json.loads(request.content)
        assert body["model"] == "chatgpt-web"
        assert body["requestId"]
        assert '"id":"segment-0"' in body["prompt"]
        assert "source" in body["prompt"]
        stream = (
            sse("delta", {"text": final_text[:20]})
            + sse("delta", {"text": final_text})
            + sse("complete", {"text": final_text})
        )
        return httpx.Response(
            200,
            headers={"content-type": "text/event-stream"},
            content=stream.encode(),
        )

    app = create_app(
        make_settings(tmp_path),
        chatgpt_web_transport=httpx.MockTransport(handler),
    )
    headers = {"Authorization": "Bearer gateway-token"}
    payload = {
        "chapterKey": "chatgpt-web-chapter",
        "provider": "chatgpt_web",
        "model": "chatgpt-web",
        "items": [{"id": "p-1", "text": "source"}],
    }
    with TestClient(app) as client:
        catalog = client.get(
            "/v1/models?provider=chatgpt_web",
            headers=headers,
        )
        first = client.post("/v1/translate", json=payload, headers=headers)
        second = client.post("/v1/translate", json=payload, headers=headers)

    expected_namespace = build_cache_namespace(
        "provider:v1:chatgpt_web:chatgpt-web",
        "1",
    )
    assert catalog.status_code == 200
    assert catalog.json()["defaultModel"] == "chatgpt-web"
    assert first.status_code == 200
    assert first.json() == {
        "translations": [{"id": "p-1", "text": "網頁譯文", "cached": False}],
        "model": "chatgpt-web",
        "cacheNamespace": expected_namespace,
    }
    assert second.status_code == 200
    assert second.json()["translations"][0]["cached"] is True
    assert [request.method for request in requests] == ["GET", "POST"]


def test_chatgpt_web_bridge_stream_error_is_returned_by_translation_api(
    tmp_path: Path,
) -> None:
    async def handler(_: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            content=sse(
                "error",
                {
                    "error": {
                        "status": 504,
                        "code": "chatgpt_web_timeout",
                        "message": "browser timed out",
                    }
                },
            ).encode(),
        )

    app = create_app(
        make_settings(tmp_path),
        chatgpt_web_transport=httpx.MockTransport(handler),
    )
    with TestClient(app) as client:
        response = client.post(
            "/v1/translate",
            json={
                "chapterKey": "timeout-chapter",
                "provider": "chatgpt_web",
                "model": "chatgpt-web",
                "items": [{"id": "p-1", "text": "source"}],
            },
            headers={"Authorization": "Bearer gateway-token"},
        )

    assert response.status_code == 504
    assert response.json()["error"] == {
        "code": "chatgpt_web_timeout",
        "message": "browser timed out",
    }


def test_chatgpt_web_provider_cancels_the_bridge_request(tmp_path: Path) -> None:
    async def scenario() -> None:
        started = asyncio.Event()
        cancelled_paths: list[str] = []

        class BlockingStream(httpx.AsyncByteStream):
            async def __aiter__(self):
                yield sse("delta", {"text": "partial"}).encode()
                started.set()
                await asyncio.Event().wait()

            async def aclose(self) -> None:
                return None

        async def handler(request: httpx.Request) -> httpx.Response:
            if request.method == "DELETE":
                cancelled_paths.append(request.url.path)
                return httpx.Response(200, json={"cancelled": True})
            return httpx.Response(
                200,
                headers={"content-type": "text/event-stream"},
                stream=BlockingStream(),
            )

        provider = ChatGPTWebProvider(
            make_settings(tmp_path),
            transport=httpx.MockTransport(handler),
        )
        task = asyncio.create_task(
            provider.translate(
                [],
                source_language="auto",
                target_language="zh-Hant-TW",
                model="chatgpt-web",
            )
        )
        await asyncio.wait_for(started.wait(), timeout=2)
        task.cancel()
        with pytest.raises(asyncio.CancelledError):
            await task
        await provider.close()

        assert len(cancelled_paths) == 1
        assert cancelled_paths[0].startswith("/v1/requests/")

    asyncio.run(scenario())
