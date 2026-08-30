from __future__ import annotations

import re
from collections.abc import Mapping
from dataclasses import dataclass

from .lm_studio import SourceSegment


_MARKER_PATTERN = re.compile(r"\[\[NT_LINK_(\d+)_(START|END)\]\]")
_PAIR_PATTERN = re.compile(
    r"\[\[NT_LINK_(\d+)_START\]\](.*?)\[\[NT_LINK_\1_END\]\]",
    re.DOTALL,
)
_OUTER_WHITESPACE_PATTERN = re.compile(r"^(\s*)(.*?)(\s*)$", re.DOTALL)


@dataclass(frozen=True, slots=True)
class LinkRepairPart:
    literal: str = ""
    segment_id: str | None = None


@dataclass(frozen=True, slots=True)
class LinkRepairPlan:
    parts: tuple[LinkRepairPart, ...]
    segments: tuple[SourceSegment, ...]

    def render(self, translated_by_id: Mapping[str, str]) -> str:
        return "".join(
            translated_by_id[part.segment_id]
            if part.segment_id is not None
            else part.literal
            for part in self.parts
        )


def link_boundaries_preserved(source_text: str, translated_text: str) -> bool:
    """Return whether every source link remains a complete, visible output pair."""

    source_markers = tuple(_MARKER_PATTERN.findall(source_text))
    if not source_markers:
        return True
    translated_markers = tuple(_MARKER_PATTERN.findall(translated_text))
    if translated_markers != source_markers:
        return False

    source_pairs = tuple(_PAIR_PATTERN.finditer(source_text))
    translated_pairs = tuple(_PAIR_PATTERN.finditer(translated_text))
    if len(source_pairs) * 2 != len(source_markers):
        return False
    if len(translated_pairs) != len(source_pairs):
        return False
    return all(
        source.group(1) == translated.group(1)
        and (not source.group(2).strip() or bool(translated.group(2).strip()))
        for source, translated in zip(source_pairs, translated_pairs, strict=True)
    )


def build_link_repair_plan(segment_id: str, source_text: str) -> LinkRepairPlan | None:
    """Split a linked paragraph so translated pieces can be reassembled deterministically."""

    markers = tuple(_MARKER_PATTERN.findall(source_text))
    pairs = tuple(_PAIR_PATTERN.finditer(source_text))
    if not pairs or len(pairs) * 2 != len(markers):
        return None

    parts: list[LinkRepairPart] = []
    segments: list[SourceSegment] = []
    next_part_index = 0

    def append_text(value: str) -> None:
        nonlocal next_part_index
        if not value:
            return
        match = _OUTER_WHITESPACE_PATTERN.fullmatch(value)
        if match is None:
            return
        leading, core, trailing = match.groups()
        if leading:
            parts.append(LinkRepairPart(literal=leading))
        if core:
            part_id = f"{segment_id}#link-repair-{next_part_index}"
            next_part_index += 1
            parts.append(LinkRepairPart(segment_id=part_id))
            segments.append(SourceSegment(id=part_id, text=core))
        if trailing:
            parts.append(LinkRepairPart(literal=trailing))

    offset = 0
    for pair in pairs:
        index = pair.group(1)
        append_text(source_text[offset : pair.start()])
        parts.append(LinkRepairPart(literal=f"[[NT_LINK_{index}_START]]"))
        append_text(pair.group(2))
        parts.append(LinkRepairPart(literal=f"[[NT_LINK_{index}_END]]"))
        offset = pair.end()
    append_text(source_text[offset:])
    return LinkRepairPlan(parts=tuple(parts), segments=tuple(segments))
