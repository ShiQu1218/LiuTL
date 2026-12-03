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
from app.chatgpt_web_provider import (
    MAX_CHATGPT_WEB_CALLS_PER_BATCH,
    ChatGPTWebProvider,
    ChatGPTWebProviderError,
)
from app.config import Settings
from app.lm_studio import SourceSegment
from app.main import create_app
from app.models import PrecedingContextItem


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
            sse("delta", {"append": final_text[:20]})
            + sse("delta", {"append": final_text[20:]})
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
    with TestClient(app, base_url="http://127.0.0.1") as client:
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
        "translations": [{"id": "p-1", "text": "網頁譯文", "cached": False, "error": None}],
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
    with TestClient(app, base_url="http://127.0.0.1") as client:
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


def test_chatgpt_web_salvages_partial_stream_and_splits_on_malformed(
    tmp_path: Path,
) -> None:
    seen_ids: list[list[str]] = []
    seen_prompts: list[str] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        prompt = body["prompt"]
        seen_prompts.append(prompt)
        user_json = json.loads(prompt.split("Input JSON:\n", 1)[1])
        ids = [item["id"] for item in user_json["items"]]
        seen_ids.append(ids)
        if len(ids) == 3:
            # Truncated stream with 1 complete item object salvageable.
            truncated = (
                '{"translations":[{"id":"a","text":"T-a"},'
                '{"id":"b","text":"截斷'
            )
            return httpx.Response(
                200,
                headers={"content-type": "text/event-stream"},
                content=(
                    sse("delta", {"append": truncated[:15]})
                    + sse("delta", {"append": truncated[15:]})
                ).encode(),
            )
        if ids == ["b", "c"]:
            # Malformed empty JSON triggers split into ["b"] and ["c"].
            return httpx.Response(
                200,
                headers={"content-type": "text/event-stream"},
                content=sse("complete", {"text": '{"translations": []}'}).encode(),
            )
        final_text = json.dumps(
            {"translations": [{"id": i, "text": f"T-{i}"} for i in ids]},
            ensure_ascii=False,
        )
        return httpx.Response(
            200,
            headers={"content-type": "text/event-stream"},
            content=sse("complete", {"text": final_text}).encode(),
        )

    async def run() -> dict[str, str]:
        provider = ChatGPTWebProvider(
            make_settings(tmp_path),
            transport=httpx.MockTransport(handler),
        )
        try:
            result = await provider.translate(
                [SourceSegment(id=i, text=f"src {i}") for i in ("a", "b", "c")],
                source_language="en",
                target_language="zh-Hant-TW",
                model="chatgpt-web",
                preceding_context=[
                    PrecedingContextItem(source="prev src", translation="前文譯文")
                ],
            )
            return dict(result.translations)
        finally:
            await provider.close()

    translations = asyncio.run(run())
    assert list(translations.items()) == [("a", "T-a"), ("b", "T-b"), ("c", "T-c")]
    assert seen_ids == [["a", "b", "c"], ["b", "c"], ["b"], ["c"]]
    assert '"precedingContext":[{"source":"prev src","translation":"前文譯文"}]' in seen_prompts[0]


def test_chatgpt_web_split_retry_is_bounded_per_original_batch(
    tmp_path: Path,
) -> None:
    calls = 0

    async def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        return httpx.Response(
            200,
            headers={"content-type": "text/event-stream"},
            content=sse("complete", {"text": "Not JSON at all."}).encode(),
        )

    async def run() -> Any:
        provider = ChatGPTWebProvider(
            make_settings(tmp_path),
            transport=httpx.MockTransport(handler),
        )
        try:
            return await provider.translate(
                [SourceSegment(id=f"s{i}", text=f"src {i}") for i in range(8)],
                source_language="en",
                target_language="zh-Hant-TW",
                model="chatgpt-web",
            )
        finally:
            await provider.close()

    # Unbounded, halving 8 segments down to accepted singles would cost 15 calls.
    result = asyncio.run(run())

    assert calls == MAX_CHATGPT_WEB_CALLS_PER_BATCH
    # Singles accept plain text; segments left when the budget ran out fail alone.
    assert set(result.translations) == {"s0", "s1"}
    assert {k: f.code for k, f in result.failures.items()} == {
        "s2": "invalid_chatgpt_web_response",
        "s3": "invalid_chatgpt_web_response",
        **{f"s{i}": "chatgpt_web_retry_budget_exhausted" for i in range(4, 8)},
    }


def _web_ids(request: httpx.Request) -> list[str]:
    prompt = json.loads(request.content)["prompt"]
    return [
        item["id"]
        for item in json.loads(prompt.split("Input JSON:\n", 1)[1])["items"]
    ]


def _web_complete(ids: list[str]) -> httpx.Response:
    text = json.dumps({"translations": [{"id": i, "text": f"T-{i}"} for i in ids]})
    return httpx.Response(
        200,
        headers={"content-type": "text/event-stream"},
        content=sse("complete", {"text": text}).encode(),
    )


def _web_malformed() -> httpx.Response:
    return httpx.Response(
        200,
        headers={"content-type": "text/event-stream"},
        content=sse("complete", {"text": '{"translations": []}'}).encode(),
    )


def _run_web_translate(tmp_path: Path, handler: Any, ids: list[str]) -> Any:
    async def run() -> Any:
        provider = ChatGPTWebProvider(
            make_settings(tmp_path),
            transport=httpx.MockTransport(handler),
        )
        try:
            return await provider.translate(
                [SourceSegment(id=i, text=f"src {i}") for i in ids],
                source_language="en",
                target_language="zh-Hant-TW",
                model="chatgpt-web",
            )
        finally:
            await provider.close()

    return asyncio.run(run())


def test_chatgpt_web_keeps_translated_segments_when_one_segment_fails(
    tmp_path: Path,
) -> None:
    seen_ids: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        ids = _web_ids(request)
        seen_ids.append(ids)
        if "b" in ids:
            return _web_malformed()
        return _web_complete(ids)

    result = _run_web_translate(tmp_path, handler, ["a", "b", "c"])

    assert dict(result.translations) == {"a": "T-a", "c": "T-c"}
    assert list(result.failures) == ["b"]
    assert result.failures["b"].code == "invalid_chatgpt_web_response"
    # ["b"] gets its one simplified retry, then fails alone.
    assert seen_ids == [["a", "b", "c"], ["a", "b"], ["a"], ["b"], ["b"], ["c"]]


def test_chatgpt_web_session_error_fails_the_rest_without_more_turns(
    tmp_path: Path,
) -> None:
    seen_ids: list[list[str]] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        ids = _web_ids(request)
        seen_ids.append(ids)
        if len(ids) > 2:
            return _web_malformed()
        if ids == ["a", "b"]:
            return _web_complete(ids)
        return httpx.Response(
            429,
            json={"error": {"code": "chatgpt_web_rate_limited", "message": "Slow down"}},
        )

    result = _run_web_translate(tmp_path, handler, ["a", "b", "c", "d", "e"])

    assert dict(result.translations) == {"a": "T-a", "b": "T-b"}
    assert {k: f.code for k, f in result.failures.items()} == {
        "c": "chatgpt_web_rate_limited",
        "d": "chatgpt_web_rate_limited",
        "e": "chatgpt_web_rate_limited",
    }
    assert seen_ids == [["a", "b", "c", "d", "e"], ["a", "b", "c"], ["a", "b"], ["c"]]


def test_chatgpt_web_budget_exhaustion_keeps_finished_segments(
    tmp_path: Path,
) -> None:
    calls = 0

    async def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        ids = _web_ids(request)
        if ids == ["s0"]:
            return _web_complete(ids)
        return _web_malformed()

    result = _run_web_translate(tmp_path, handler, [f"s{i}" for i in range(8)])

    assert calls == MAX_CHATGPT_WEB_CALLS_PER_BATCH
    assert dict(result.translations) == {"s0": "T-s0"}
    assert set(result.failures) == {f"s{i}" for i in range(1, 8)}


@pytest.mark.parametrize("secret", [None, "bridge-secret"])
def test_bridge_secret_header_is_sent_only_when_configured(
    tmp_path: Path, secret: str | None
) -> None:
    seen: list[str | None] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request.headers.get("X-Bridge-Secret"))
        return httpx.Response(200, json={"models": [{"id": "chatgpt-web"}]})

    async def run() -> None:
        provider = ChatGPTWebProvider(
            make_settings(tmp_path, chatgpt_web_bridge_secret=secret),
            transport=httpx.MockTransport(handler),
        )
        try:
            await provider.list_models()
        finally:
            await provider.close()

    asyncio.run(run())

    assert seen == [secret]


def test_chatgpt_web_request_deadline_keeps_the_finished_segment(
    tmp_path: Path,
) -> None:
    cancelled: list[str] = []

    async def handler(request: httpx.Request) -> httpx.Response:
        if request.method == "DELETE":
            cancelled.append(request.url.path)
            return httpx.Response(204)
        prompt = json.loads(request.content)["prompt"]
        if '"segment-0"' in prompt and '"segment-1"' in prompt:
            stream = sse("complete", {"text": "not json"})
        elif '"segment-0"' in prompt:
            text = json.dumps(
                {"translations": [{"id": "segment-0", "text": "譯一"}]},
                ensure_ascii=False,
            )
            stream = sse("complete", {"text": text})
        else:
            await asyncio.sleep(5)
            stream = sse("complete", {"text": "late"})
        return httpx.Response(
            200,
            headers={"content-type": "text/event-stream"},
            content=stream.encode(),
        )

    app = create_app(
        make_settings(tmp_path, request_deadline_seconds=0.5),
        chatgpt_web_transport=httpx.MockTransport(handler),
    )
    payload = {
        "chapterKey": "chatgpt-web-deadline",
        "provider": "chatgpt_web",
        "model": "chatgpt-web",
        "items": [{"id": "p-1", "text": "first"}, {"id": "p-2", "text": "second"}],
    }
    with TestClient(app, base_url="http://127.0.0.1") as client:
        response = client.post(
            "/v1/translate",
            json=payload,
            headers={"Authorization": "Bearer gateway-token"},
        )

    assert response.status_code == 200
    first, second = response.json()["translations"]
    assert first["text"] == "譯一"
    assert second["error"]["code"] == "request_deadline_exceeded"
    # The turn cut off by the deadline is cancelled on the bridge too.
    assert len(cancelled) == 1
    assert cancelled[0].startswith("/v1/requests/")
