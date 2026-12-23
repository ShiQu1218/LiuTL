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
    extract_partial_translations,
    parse_translation_result,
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
        parse_translation_result(
            model_content(items), {"segment-0": "non-empty source"}
        ).translations

    assert error.value.status_code == 502
    assert error.value.code == "invalid_lm_studio_response"


def test_parser_accepts_reasoning_before_exact_json() -> None:
    content = (
        "<think>internal reasoning</think>\n"
        "Result:\n```json\n"
        + model_content([{"id": "segment-0", "text": "正確譯文"}])
        + "\n```"
    )

    assert parse_translation_result(content, {"segment-0": "source"}).translations == {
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

    assert parse_translation_result(content, {"segment-0": "source"}).translations == {
        "segment-0": "真正的譯文"
    }


def test_parser_accepts_conservative_labelled_fallback_and_ignores_commentary() -> None:
    content = """
    以下是結果：
    segment-0: 第一段譯文
    segment-1：第二段譯文
    備註：以上依照要求翻譯。
    """

    assert parse_translation_result(
        content,
        {"segment-0": "first", "segment-1": "second"},
    ).translations == {"segment-0": "第一段譯文", "segment-1": "第二段譯文"}


@pytest.mark.parametrize(
    ("source", "translated"),
    [
        ("Skill: Fireball\nDescription: burns", "技能：火球\n說明：燒傷敵人"),
        ("通訳：こんにちは", "翻譯：你好"),
    ],
)
def test_parser_keeps_labels_that_belong_to_the_novel(
    source: str, translated: str
) -> None:
    content = model_content([{"id": "segment-0", "text": translated}])

    assert parse_translation_result(content, {"segment-0": source}).translations == {
        "segment-0": translated
    }


def test_parser_preserves_note_text_when_source_contains_a_note() -> None:
    content = model_content(
        [{"id": "segment-0", "text": "操作說明。\nNote: 請勿關閉電源。"}]
    )

    assert parse_translation_result(
        content,
        {"segment-0": "Instructions.\nNote: keep power on."},
    ).translations == {"segment-0": "操作說明。\nNote: 請勿關閉電源。"}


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


def test_translate_keeps_translated_segments_when_one_split_part_fails() -> None:
    def respond(ids: list[str]) -> httpx.Response:
        if ids == ["a"]:
            return complete(ids)
        return chat_reply([])

    client, calls = make_split_client(respond)
    result = run_translate(client, segments("a", "b"))

    assert dict(result.translations) == {"a": "T-a"}
    assert list(result.failures) == ["b"]
    assert result.failures["b"].status_code == 502
    assert result.failures["b"].code == "invalid_lm_studio_response"
    assert calls == [["a", "b"], ["a"], ["b"]]


def test_translate_raises_when_every_split_part_fails() -> None:
    client, calls = make_split_client(lambda ids: chat_reply([]))

    with pytest.raises(LMStudioError) as error:
        run_translate(client, segments("a", "b"))

    assert error.value.code == "invalid_lm_studio_response"
    assert calls == [["a", "b"], ["a"], ["b"]]


def test_translate_outage_inside_split_fails_the_rest_without_calling() -> None:
    calls: list[list[str]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        payload = json.loads(request.content)
        ids = [
            item["id"]
            for item in json.loads(payload["messages"][1]["content"])["items"]
        ]
        calls.append(ids)
        if len(ids) > 2:
            return chat_reply([])
        if ids == ["a", "b"]:
            return complete(ids)
        raise httpx.ReadTimeout("slow", request=request)

    client = LMStudioClient(
        Settings(_env_file=None), transport=httpx.MockTransport(handler)
    )
    result = run_translate(client, segments("a", "b", "c", "d", "e", "f", "g", "h"))

    assert dict(result.translations) == {"a": "T-a", "b": "T-b"}
    assert {k: f.code for k, f in result.failures.items()} == {
        k: "lm_studio_timeout" for k in ("c", "d", "e", "f", "g", "h")
    }
    # The timeout on ["c", "d"] stops the batch: ["e", ...] is never sent.
    assert calls == [
        ["a", "b", "c", "d", "e", "f", "g", "h"],
        ["a", "b", "c", "d"],
        ["a", "b"],
        ["c", "d"],
    ]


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


@pytest.mark.parametrize(
    "prefix",
    [
        "<thinking>chain of thought</thinking>\n",
        "<thought>chain of thought</thought>\n",
        "<REASONING>chain of thought</REASONING>\n",
        "implicit reasoning without opening tag</think>\n",
        "<think>unclosed reasoning before json\n",
    ],
)
def test_parser_strips_extended_and_unclosed_reasoning_tags(prefix: str) -> None:
    content = prefix + model_content([{"id": "segment-0", "text": "正確譯文"}])

    assert parse_translation_result(content, {"segment-0": "source"}).translations == {
        "segment-0": "正確譯文"
    }


def test_parser_rejects_unclosed_reasoning_without_json() -> None:
    with pytest.raises(LMStudioError):
        parse_translation_result(
            "<think>still thinking about the translation",
            {"segment-0": "source"},
        )


def test_parser_repairs_trailing_commas_and_unescaped_newlines() -> None:
    content = (
        '{"translations": [\n'
        '  {"id": "segment-0", "text": "第一行\n第二行\t縮排,}",},\n'
        "],}"
    )

    assert parse_translation_result(content, {"segment-0": "line 1\nline 2"}).translations == {
        "segment-0": "第一行\n第二行\t縮排,}"
    }


def test_parser_repairs_curly_quotes_only_when_standard_json_fails() -> None:
    curly_json = '{“translations”: [{“id”: “segment-0”, “text”: “你好世界”}]}'
    assert parse_translation_result(curly_json, {"segment-0": "hello"}).translations == {
        "segment-0": "你好世界"
    }

    valid_json_with_curly_prose = model_content(
        [{"id": "segment-0", "text": "他說：“你好”"}]
    )
    assert parse_translation_result(
        valid_json_with_curly_prose, {"segment-0": 'He said: "Hello"'}
    ).translations == {"segment-0": "他說：“你好”"}


@pytest.mark.parametrize(
    "field_name",
    ["translated_text", "translated", "target", "output", "content"],
)
def test_parser_accepts_broadened_translation_field_names(field_name: str) -> None:
    content = json.dumps(
        {"translations": [{"id": "segment-0", field_name: "譯文"}]},
        ensure_ascii=False,
    )

    assert parse_translation_result(content, {"segment-0": "source"}).translations == {
        "segment-0": "譯文"
    }


def test_parser_accepts_ordered_list_of_strings_fallback() -> None:
    expected = {"segment-0": "first", "segment-1": "second"}
    wrapped = json.dumps({"translations": ["第一段", "第二段"]}, ensure_ascii=False)
    bare = json.dumps(["第一段", "第二段"], ensure_ascii=False)

    assert parse_translation_result(wrapped, expected).translations == {
        "segment-0": "第一段",
        "segment-1": "第二段",
    }
    assert parse_translation_result(bare, expected).translations == {
        "segment-0": "第一段",
        "segment-1": "第二段",
    }

    with pytest.raises(LMStudioError):
        parse_translation_result(json.dumps(["只有一段"]), expected).translations


@pytest.mark.parametrize(
    "returned_items",
    [
        [{"id": "0", "text": "一"}, {"id": "1", "text": "二"}],
        [{"id": 0, "text": "一"}, {"id": 1, "text": "二"}],
        [{"id": "segment_0", "text": "一"}, {"id": "Segment 1", "text": "二"}],
    ],
)
def test_parser_normalises_minor_id_mismatches(
    returned_items: list[dict[str, object]],
) -> None:
    content = json.dumps({"translations": returned_items}, ensure_ascii=False)

    assert parse_translation_result(
        content, {"segment-0": "first", "segment-1": "second"}
    ).translations == {"segment-0": "一", "segment-1": "二"}


def test_parser_single_segment_plain_text_fallback_and_fragment_rejection() -> None:
    plain = "```text\nTranslation: 這是單段譯文。\n\n譯者註：補充說明\n```"
    assert parse_translation_result(plain, {"segment-0": "Single paragraph."}).translations == {
        "segment-0": "這是單段譯文。"
    }

    broken_json = '{"translations":[{"id":"segment-0","text":"截斷的譯文'
    with pytest.raises(LMStudioError):
        parse_translation_result(broken_json, {"segment-0": "Single paragraph."}).translations


@pytest.mark.parametrize(
    "refusal",
    [
        "I'm sorry, but I can't help with that request.",
        "I cannot translate this content because it violates the guidelines.",
        "As an AI language model, I must decline.",
        "抱歉，我無法翻譯這段內容。",
        "很抱歉，我不能協助處理這個請求。",
        "我无法提供该内容的翻译。",
        "",
        "   ",
    ],
)
def test_parser_single_segment_plain_text_rejects_refusals(refusal: str) -> None:
    with pytest.raises(LMStudioError):
        parse_translation_result(refusal, {"segment-0": "She drew the knife."}).translations


def test_parser_single_segment_plain_text_rejects_commentary_far_longer_than_source() -> None:
    commentary = "這句話的意思是說話者在表達驚訝，" * 6
    with pytest.raises(LMStudioError):
        parse_translation_result(commentary, {"segment-0": "Oh!"}).translations


def test_parser_single_segment_plain_text_keeps_dialogue_that_mirrors_source_apology() -> None:
    source = "\"I'm sorry, I can't help it,\" she said."
    assert parse_translation_result(
        "「抱歉，我無法控制自己。」她說。", {"segment-0": source}
    ).translations == {"segment-0": "「抱歉，我無法控制自己。」她說。"}
    assert parse_translation_result(
        "「對不起。」", {"segment-0": "「ごめんなさい。」"}
    ).translations == {"segment-0": "「對不起。」"}


@pytest.mark.parametrize(
    ("source", "translation"),
    [
        ("Sorry, I can't go.", "抱歉，我不能去。"),
        ("He couldn't handle the pain.", "他無法處理這份痛苦。"),
        ("She could not provide for them.", "她無法提供孩子們溫飽。"),
        ("Unfortunately, he could no longer fight.", "很遺憾，他不能再戰鬥了。"),
        ("The magic couldn't fulfill her wish.", "魔法無法滿足她的願望。"),
        ("すまない、無理だ。", "抱歉，我不能答應。"),
    ],
)
def test_parser_single_segment_plain_text_keeps_ordinary_negative_prose(
    source: str, translation: str
) -> None:
    assert parse_translation_result(translation, {"segment-0": source}).translations == {
        "segment-0": translation
    }


def test_parser_refusal_exemption_needs_a_refusal_in_the_source() -> None:
    with pytest.raises(LMStudioError):
        parse_translation_result(
            "I'm sorry, but I can't translate this.",
            {"segment-0": "I can't help but laugh."},
        ).translations


def test_extract_partial_translations_salvages_subset_and_truncated_stream() -> None:
    expected = {
        "segment-0": "first",
        "segment-1": "second",
        "segment-2": "third",
    }
    subset = model_content(
        [
            {"id": "segment-0", "text": "第一段"},
            {"id": "segment-2", "text": "第三段"},
        ]
    )
    partial = extract_partial_translations(subset, expected)
    assert partial is not None
    assert dict(partial.translations) == {
        "segment-0": "第一段",
        "segment-2": "第三段",
    }

    truncated = (
        '{"translations":[{"id":"segment-0","text":"第一段"},'
        '{"id":"segment-1","text":"第二段"},'
        '{"id":"segment-2","text":"截斷'
    )
    salvaged = extract_partial_translations(truncated, expected)
    assert salvaged is not None
    assert dict(salvaged.translations) == {
        "segment-0": "第一段",
        "segment-1": "第二段",
    }


def test_translate_serializes_concurrent_inference_calls() -> None:
    in_flight = 0
    max_in_flight = 0

    async def handler(request: httpx.Request) -> httpx.Response:
        nonlocal in_flight, max_in_flight
        in_flight += 1
        max_in_flight = max(max_in_flight, in_flight)
        try:
            await asyncio.sleep(0.05)
            payload = json.loads(request.content)
            user_content = json.loads(payload["messages"][1]["content"])
            ids = [item["id"] for item in user_content["items"]]
            return complete(ids)
        finally:
            in_flight -= 1

    async def run_concurrent() -> tuple[TranslationResult, TranslationResult]:
        client = LMStudioClient(
            Settings(_env_file=None),
            transport=httpx.MockTransport(handler),
        )
        try:
            first, second = await asyncio.gather(
                client.translate(
                    segments("a"),
                    source_language="en",
                    target_language="zh-TW",
                ),
                client.translate(
                    segments("b"),
                    source_language="en",
                    target_language="zh-TW",
                ),
            )
            return first, second
        finally:
            await client.close()

    first_result, second_result = asyncio.run(run_concurrent())

    assert max_in_flight == 1
    assert dict(first_result.translations) == {"a": "T-a"}
    assert dict(second_result.translations) == {"b": "T-b"}


def test_queued_inference_gives_up_at_the_request_deadline() -> None:
    client, calls = make_split_client(complete)

    async def run() -> None:
        # Another request holds the single local inference slot.
        async with client._inference_semaphore:
            deadline = asyncio.get_running_loop().time() + 0.2
            await client.translate(
                segments("a"),
                source_language="en",
                target_language="zh-TW",
                deadline=deadline,
            )

    with pytest.raises(LMStudioError) as error:
        asyncio.run(run())
    assert error.value.code == "request_deadline_exceeded"
    assert error.value.status_code == 504
    assert calls == []
