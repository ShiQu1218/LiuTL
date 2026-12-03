from __future__ import annotations

import json
from pathlib import Path

import httpx
import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.main import create_app
from app.models import TranslationContentType
from app.prompts import build_translation_system_prompt, target_language_instruction


@pytest.mark.parametrize("target", ["zh-Hant-TW", "zh-TW", "zh-Hant", "zh_tw"])
def test_traditional_taiwan_prompt_requires_standard_written_mandarin_and_cantonese_translation(
    target: str,
) -> None:
    prompt = build_translation_system_prompt(
        TranslationContentType.NOVEL,
        target_language=target,
    )
    assert "繁體中文／台灣正體書面語" in prompt
    assert "Cantonese (粵語／粵文)" in prompt
    assert "唔、係、嘅、咗、佢、喺" in prompt
    assert "Never use Simplified Chinese characters." in prompt


@pytest.mark.parametrize("target", ["zh-Hant-HK", "zh-HK", "zh_hk"])
def test_traditional_hong_kong_prompt_requires_standard_written_chinese_and_cantonese_translation(
    target: str,
) -> None:
    prompt = build_translation_system_prompt(
        TranslationContentType.NOVEL,
        target_language=target,
    )
    assert "繁體中文／香港書面語" in prompt
    assert "Cantonese (粵語／粵文)" in prompt
    assert "唔、係、嘅、咗、佢、喺" in prompt
    assert "Never use Simplified Chinese characters." in prompt


@pytest.mark.parametrize("target", ["zh-CN", "zh-Hans", "zh-Hans-CN", "zh_cn"])
def test_simplified_chinese_prompt_requires_standard_written_mandarin_and_cantonese_translation(
    target: str,
) -> None:
    prompt = build_translation_system_prompt(
        TranslationContentType.NOVEL,
        target_language=target,
    )
    assert "简体中文书面语" in prompt
    assert "Cantonese (粤语／粤文)" in prompt
    assert "唔、係、嘅、咗、佢、喺" in prompt
    assert "Never use Traditional Chinese characters." in prompt


@pytest.mark.parametrize("target", ["en", "ja", "ko"])
def test_non_chinese_target_omits_chinese_script_rules(target: str) -> None:
    assert target_language_instruction(target) == ""
    prompt = build_translation_system_prompt(
        TranslationContentType.GENERIC,
        target_language=target,
    )
    assert "Cantonese" not in prompt


def test_default_none_target_language_includes_all_chinese_fallbacks() -> None:
    prompt = build_translation_system_prompt(TranslationContentType.GENERIC)
    assert "zh-Hant-TW" in prompt
    assert "zh-Hant-HK" in prompt
    assert "zh-CN" in prompt
    assert "Cantonese" in prompt


def test_translate_endpoint_supports_zh_cn_and_separates_cache_from_zh_hant_tw(
    tmp_path: Path,
) -> None:
    captured_system_prompts: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/v1/chat/completions":
            body = json.loads(request.content)
            captured_system_prompts.append(body["messages"][0]["content"])
            user_payload = json.loads(body["messages"][1]["content"])
            target = user_payload["targetLanguage"]
            translations = [
                {
                    "id": item["id"],
                    "text": f"[{target}] {item['text']}",
                }
                for item in user_payload["items"]
            ]
            return httpx.Response(
                200,
                json={
                    "choices": [
                        {
                            "finish_reason": "stop",
                            "message": {
                                "role": "assistant",
                                "content": json.dumps(
                                    {"translations": translations},
                                    ensure_ascii=False,
                                ),
                            },
                        }
                    ]
                },
            )
        raise AssertionError(f"Unexpected request: {request.method} {request.url}")

    settings = Settings(
        _env_file=None,
        sqlite_path=tmp_path / "cache.db",
        lm_studio_base_url="http://127.0.0.1:1234/v1",
        translation_model="qwen3.5-9b",
    )
    app = create_app(settings, lm_transport=httpx.MockTransport(handler))
    base_body = {
        "chapterKey": "cantonese-ch-1",
        "sourceLanguage": "auto",
        "items": [{"id": "p-1", "text": "佢唔係喺呢度。"}],
    }

    with TestClient(app, base_url="http://127.0.0.1") as client:
        tw_response = client.post(
            "/v1/translate",
            json={**base_body, "targetLanguage": "zh-Hant-TW"},
        )
        cn_response = client.post(
            "/v1/translate",
            json={**base_body, "targetLanguage": "zh-CN"},
        )
        cn_cached = client.post(
            "/v1/translate",
            json={**base_body, "targetLanguage": "zh-CN"},
        )

    assert tw_response.status_code == 200
    assert cn_response.status_code == 200
    assert cn_cached.status_code == 200
    assert tw_response.json()["translations"][0]["text"] == "[zh-Hant-TW] 佢唔係喺呢度。"
    assert cn_response.json()["translations"][0]["text"] == "[zh-CN] 佢唔係喺呢度。"
    assert cn_cached.json()["translations"][0]["cached"] is True
    assert len(captured_system_prompts) == 2
    assert "繁體中文／台灣正體書面語" in captured_system_prompts[0]
    assert "简体中文书面语" in captured_system_prompts[1]
