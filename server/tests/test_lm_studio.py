from __future__ import annotations

import asyncio
import json
from collections.abc import Callable

import httpx
import pytest

import app.lm_studio as lm_studio_module
from app.config import Settings
from app.lm_studio import (
    LMStudioClient,
    LMStudioError,
    SourceSegment,
    TranslationResult,
    parse_translation_content,
)


def model_content(items: list[dict[str, str]]) -> str:
    return json.dumps({"translations": items}, ensure_ascii=False)


@pytest.mark.parametrize(
    "items",
    [
        [
            {"id": "segment-0", "text": "譯文"},
            {"id": "unexpected", "text": "多餘"},
        ],
        [
            {"id": "segment-0", "text": "譯文一"},
            {"id": "segment-0", "text": "譯文二"},
        ],
        [{"id": "segment-0", "text": "  \n"}],
    ],
    ids=["unexpected-id", "duplicate-id", "blank-translation"],
)
def test_parser_rejects_invalid_translation_sets(
    items: list[dict[str, str]],
) -> None:
    with pytest.raises(LMStudioError) as error:
        parse_translation_content(
            model_content(items), {"segment-0": "non-empty source"}
        )

    assert error.value.status_code == 502
    assert error.value.code == "invalid_lm_studio_response"


def test_parser_accepts_reasoning_before_exact_json() -> None:
    content = (
        "<think>internal reasoning</think>\n"
        "Result:\n```json\n"
        + model_content([{"id": "segment-0", "text": "正確譯文"}])
        + "\n```"
    )

    assert parse_translation_content(content, {"segment-0": "source"}) == {
        "segment-0": "正確譯文"
    }


def test_parser_removes_small_model_translation_labels_and_trailing_notes() -> None:
    content = model_content(
        [
            {
                "id": "segment-0",
                "text": "翻譯：真正的譯文\n\n譯者註：這是額外說明。",
            }
        ]
    )

    assert parse_translation_content(content, {"segment-0": "source"}) == {
        "segment-0": "真正的譯文"
    }


def test_parser_accepts_conservative_labelled_fallback_and_ignores_commentary() -> None:
    content = """
    以下是結果：
    segment-0: 第一段譯文
    segment-1：第二段譯文
    備註：以上依照要求翻譯。
    """

    assert parse_translation_content(
        content,
        {"segment-0": "first", "segment-1": "second"},
    ) == {"segment-0": "第一段譯文", "segment-1": "第二段譯文"}


def test_parser_preserves_note_text_when_source_contains_a_note() -> None:
    content = model_content(
        [{"id": "segment-0", "text": "操作說明。\nNote: 請勿關閉電源。"}]
    )

    assert parse_translation_content(
        content,
        {"segment-0": "Instructions.\nNote: keep power on."},
    ) == {"segment-0": "操作說明。\nNote: 請勿關閉電源。"}


def test_lm_client_does_not_inherit_environment_proxy(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    captured: dict[str, object] = {}

    class RecordingAsyncClient:
        def __init__(self, **kwargs: object) -> None:
            captured.update(kwargs)

        async def aclose(self) -> None:
            return None

    monkeypatch.setattr(
        lm_studio_module.httpx,
        "AsyncClient",
        RecordingAsyncClient,
    )

    LMStudioClient(Settings(_env_file=None))

    assert captured["trust_env"] is False


def chat_reply(
    items: list[dict[str, str]],
    *,
    finish_reason: str = "stop",
    term_candidates: list[dict[str, object]] | None = None,
) -> httpx.Response:
    body: dict[str, object] = {"translations": items}
    if term_candidates is not None:
        body["termCandidates"] = term_candidates
    return httpx.Response(
        200,
        json={
            "choices": [
                {
                    "finish_reason": finish_reason,
                    "message": {"content": json.dumps(body, ensure_ascii=False)},
                }
            ]
        },
    )


def make_split_client(
    respond: Callable[[list[str]], httpx.Response],
) -> tuple[LMStudioClient, list[list[str]]]:
    calls: list[list[str]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        payload = json.loads(request.content)
        user_content = json.loads(payload["messages"][1]["content"])
        ids = [item["id"] for item in user_content["items"]]
        calls.append(ids)
        return respond(ids)

    client = LMStudioClient(
        Settings(_env_file=None),
        transport=httpx.MockTransport(handler),
    )
    return client, calls


def complete(ids: list[str]) -> httpx.Response:
    return chat_reply([{"id": i, "text": f"T-{i}"} for i in ids])


def segments(*ids: str) -> list[SourceSegment]:
    return [SourceSegment(id=i, text=f"source {i}") for i in ids]


def run_translate(
    client: LMStudioClient,
    batch: list[SourceSegment],
    *,
    collect_term_candidates: bool = False,
) -> TranslationResult:
    return asyncio.run(
        client.translate(
            batch,
            source_language="en",
            target_language="zh-TW",
            collect_term_candidates=collect_term_candidates,
        )
    )


def test_translate_splits_batch_when_model_omits_ids() -> None:
    def respond(ids: list[str]) -> httpx.Response:
        if len(ids) == 4:
            return chat_reply([{"id": i, "text": f"T-{i}"} for i in ids[:2]])
        return complete(ids)

    client, calls = make_split_client(respond)
    result = run_translate(client, segments("a", "b", "c", "d"))

    assert list(result.translations.items()) == [
        ("a", "T-a"),
        ("b", "T-b"),
        ("c", "T-c"),
        ("d", "T-d"),
    ]
    assert calls == [["a", "b", "c", "d"], ["a", "b"], ["c", "d"]]


def test_translate_splits_recursively_down_to_single_segments() -> None:
    def respond(ids: list[str]) -> httpx.Response:
        if len(ids) == 1:
            return complete(ids)
        return chat_reply([{"id": i, "text": f"T-{i}"} for i in ids[:-1]])

    client, calls = make_split_client(respond)
    result = run_translate(client, segments("a", "b", "c", "d"))

    assert list(result.translations) == ["a", "b", "c", "d"]
    assert calls == [
        ["a", "b", "c", "d"],
        ["a", "b"],
        ["a"],
        ["b"],
        ["c", "d"],
        ["c"],
        ["d"],
    ]


def test_translate_splits_odd_batches_with_larger_first_half() -> None:
    def respond(ids: list[str]) -> httpx.Response:
        if len(ids) == 3:
            return chat_reply([])
        return complete(ids)

    client, calls = make_split_client(respond)
    result = run_translate(client, segments("a", "b", "c"))

    assert list(result.translations) == ["a", "b", "c"]
    assert calls == [["a", "b", "c"], ["a", "b"], ["c"]]


def test_translate_splits_on_truncated_output() -> None:
    def respond(ids: list[str]) -> httpx.Response:
        if len(ids) > 1:
            return chat_reply(
                [{"id": i, "text": f"T-{i}"} for i in ids], finish_reason="length"
            )
        return complete(ids)

    client, calls = make_split_client(respond)
    result = run_translate(client, segments("a", "b"))

    assert dict(result.translations) == {"a": "T-a", "b": "T-b"}
    assert calls == [["a", "b"], ["a"], ["b"]]


def test_translate_single_segment_failure_is_reported() -> None:
    client, calls = make_split_client(lambda ids: chat_reply([]))

    with pytest.raises(LMStudioError) as error:
        run_translate(client, segments("a"))

    assert error.value.status_code == 502
    assert error.value.code == "invalid_lm_studio_response"
    assert calls == [["a"]]


def test_translate_failure_inside_split_is_reported() -> None:
    def respond(ids: list[str]) -> httpx.Response:
        if ids == ["a"]:
            return complete(ids)
        return chat_reply([])

    client, calls = make_split_client(respond)

    with pytest.raises(LMStudioError) as error:
        run_translate(client, segments("a", "b"))

    assert error.value.status_code == 502
    assert error.value.code == "invalid_lm_studio_response"
    assert calls == [["a", "b"], ["a"], ["b"]]


def test_translate_does_not_split_on_unavailable() -> None:
    calls: list[int] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(1)
        raise httpx.ConnectError("refused", request=request)

    client = LMStudioClient(
        Settings(_env_file=None), transport=httpx.MockTransport(handler)
    )

    with pytest.raises(LMStudioError) as error:
        run_translate(client, segments("a", "b", "c", "d"))

    assert error.value.status_code == 503
    assert error.value.code == "lm_studio_unavailable"
    assert len(calls) == 1


def test_translate_does_not_split_on_timeout() -> None:
    calls: list[int] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(1)
        raise httpx.ReadTimeout("slow", request=request)

    client = LMStudioClient(
        Settings(_env_file=None), transport=httpx.MockTransport(handler)
    )

    with pytest.raises(LMStudioError) as error:
        run_translate(client, segments("a", "b", "c", "d"))

    assert error.value.status_code == 504
    assert error.value.code == "lm_studio_timeout"
    assert len(calls) == 1


def test_translate_merges_term_candidates_from_halves() -> None:
    def respond(ids: list[str]) -> httpx.Response:
        if len(ids) > 1:
            return chat_reply([])
        return chat_reply(
            [{"id": ids[0], "text": f"T-{ids[0]}"}],
            term_candidates=[
                {
                    "source": f"src-{ids[0]}",
                    "target": f"tgt-{ids[0]}",
                    "type": "name",
                    "confidence": 0.9,
                }
            ],
        )

    client, _ = make_split_client(respond)
    result = run_translate(client, segments("a", "b"), collect_term_candidates=True)

    assert [c.source_term for c in result.term_candidates] == ["src-a", "src-b"]
    assert [c.target_term for c in result.term_candidates] == ["tgt-a", "tgt-b"]


def test_translate_complete_batch_makes_one_request() -> None:
    client, calls = make_split_client(complete)
    result = run_translate(client, segments("a", "b", "c", "d"))

    assert list(result.translations) == ["a", "b", "c", "d"]
    assert calls == [["a", "b", "c", "d"]]
