from __future__ import annotations

import json

import pytest

import app.lm_studio as lm_studio_module
from app.config import Settings
from app.lm_studio import LMStudioClient, LMStudioError, parse_translation_content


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
