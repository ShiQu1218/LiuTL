from __future__ import annotations

import asyncio

import pytest

from app.lm_studio import SourceSegment, TranslationResult
from app.partial_batch import PartialBatchTranslator, SplitPolicy
from app.retry_budget import CallBudget


class FakeError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


POLICY = SplitPolicy(
    error_type=FakeError,
    splittable_codes=frozenset({"bad_output"}),
    aborting_codes=frozenset({"outage"}),
)


def segments(*ids: str) -> list[SourceSegment]:
    return [SourceSegment(id=i, text=f"src {i}") for i in ids]


def test_abort_on_shared_budget_stops_a_later_batch_without_calls() -> None:
    calls: list[list[str]] = []

    async def translate_once(
        part: list[SourceSegment], _: bool
    ) -> TranslationResult:
        ids = [segment.id for segment in part]
        calls.append(ids)
        if len(ids) > 1:
            raise FakeError(502, "bad_output", "broken")
        if ids == ["a"]:
            return TranslationResult(translations={"a": "T-a"})
        raise FakeError(503, "outage", "down")

    budget = CallBudget(10, lambda: FakeError(502, "exhausted", "limit"))

    async def run() -> TranslationResult:
        first = await PartialBatchTranslator(translate_once, POLICY, budget).translate(
            segments("a", "b"), collect_term_candidates=False
        )
        # A follow-up batch on the same budget (like link repair) is not sent.
        with pytest.raises(FakeError) as error:
            await PartialBatchTranslator(translate_once, POLICY, budget).translate(
                segments("c"), collect_term_candidates=False
            )
        assert error.value.code == "outage"
        return first

    result = asyncio.run(run())

    assert dict(result.translations) == {"a": "T-a"}
    assert result.failures["b"].code == "outage"
    assert calls == [["a", "b"], ["a"], ["b"]]


def test_cancellation_inside_a_split_part_propagates() -> None:
    async def translate_once(
        part: list[SourceSegment], _: bool
    ) -> TranslationResult:
        if len(part) > 1:
            raise FakeError(502, "bad_output", "broken")
        raise asyncio.CancelledError

    async def run() -> None:
        await PartialBatchTranslator(translate_once, POLICY, None).translate(
            segments("a", "b"), collect_term_candidates=False
        )

    with pytest.raises(asyncio.CancelledError):
        asyncio.run(run())
