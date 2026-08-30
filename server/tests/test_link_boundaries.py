from app.link_boundaries import build_link_repair_plan, link_boundaries_preserved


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
