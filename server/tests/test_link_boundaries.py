import json
from pathlib import Path

import pytest

from app.link_boundaries import build_link_repair_plan, link_boundaries_preserved

# The Android app implements the same rules (LocalTranslator.kt) and its tests read this file too.
_VECTORS = json.loads(
    (Path(__file__).resolve().parents[2] / "docs" / "fixtures" / "link-boundaries.json").read_text(
        encoding="utf-8"
    )
)


@pytest.mark.parametrize(
    "vector", _VECTORS["boundaries_preserved"], ids=lambda vector: vector["name"]
)
def test_shared_vectors_link_boundaries_preserved(vector: dict) -> None:
    assert link_boundaries_preserved(vector["source"], vector["translated"]) is vector["expected"]


@pytest.mark.parametrize("vector", _VECTORS["repair_plans"], ids=lambda vector: vector["name"])
def test_shared_vectors_link_repair_plan(vector: dict) -> None:
    plan = build_link_repair_plan(vector["segment_id"], vector["source"])

    if vector["expected"] is None:
        assert plan is None
        return
    assert plan is not None
    assert [
        {"segment_id": part.segment_id} if part.segment_id is not None else {"literal": part.literal}
        for part in plan.parts
    ] == vector["expected"]["parts"]
    assert [{"id": segment.id, "text": segment.text} for segment in plan.segments] == vector[
        "expected"
    ]["segments"]


def test_link_boundaries_require_exact_complete_pairs() -> None:
    source = (
        "Before [[NT_LINK_0_START]]first link[[NT_LINK_0_END]] and "
        "[[NT_LINK_1_START]]second link[[NT_LINK_1_END]]."
    )

    assert link_boundaries_preserved(
        source,
        "前方 [[NT_LINK_0_START]]第一個連結[[NT_LINK_0_END]]以及 "
        "[[NT_LINK_1_START]]第二個連結[[NT_LINK_1_END]]。",
    )
    assert not link_boundaries_preserved(source, "前方第一個連結以及第二個連結。")
    assert not link_boundaries_preserved(
        source,
        "前方 [[NT_LINK_1_START]]第二個連結[[NT_LINK_1_END]]以及 "
        "[[NT_LINK_0_START]]第一個連結[[NT_LINK_0_END]]。",
    )


def test_link_repair_reassembles_translated_pieces_with_exact_markers() -> None:
    source = "Before [[NT_LINK_0_START]]linked phrase[[NT_LINK_0_END]] after."
    plan = build_link_repair_plan("segment-3", source)

    assert plan is not None
    assert [segment.text for segment in plan.segments] == [
        "Before",
        "linked phrase",
        "after.",
    ]
    translated = {
        segment.id: value
        for segment, value in zip(
            plan.segments,
            ("連結前方", "已翻譯連結", "連結後方。"),
            strict=True,
        )
    }

    assert plan.render(translated) == (
        "連結前方 [[NT_LINK_0_START]]已翻譯連結[[NT_LINK_0_END]] 連結後方。"
    )
