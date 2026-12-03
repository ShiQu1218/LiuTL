"""Split-and-retry with per-segment partial success, shared by every provider."""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable
from contextvars import ContextVar
from dataclasses import dataclass
from typing import Any

from .glossary import GlossaryCandidate
from .lm_studio import (
    SegmentFailure,
    SourceSegment,
    TranslationResult,
    extract_partial_translations,
)
from .retry_budget import CallBudget

# One provider call for these segments; the flag asks for glossary term candidates.
TranslateOnce = Callable[[list[SourceSegment], bool], Awaitable[TranslationResult]]

REQUEST_DEADLINE_EXCEEDED = "request_deadline_exceeded"

# Every segment a provider call returned, by segment id, as soon as the call
# finishes. The caller sets a fresh dict per request so it can still cache paid
# segments when the request is cancelled or fails before returning; a context
# variable avoids threading it through every provider signature.
paid_translations: ContextVar[dict[str, str] | None] = ContextVar(
    "paid_translations", default=None
)


def _record_paid(translations: dict[str, str]) -> None:
    sink = paid_translations.get()
    if sink is not None:
        sink.update(translations)


@dataclass(frozen=True, slots=True)
class SplitPolicy:
    # LMStudioError, CloudProviderError or ChatGPTWebProviderError: each takes
    # (status_code, code, message) and exposes them as attributes.
    error_type: type[Any]
    # Malformed or truncated output: worth salvaging and retrying in smaller parts.
    splittable_codes: frozenset[str]
    # Errors that would fail every later call too (outage, credentials, quota), so
    # the remaining segments fail with it instead of spending more calls.
    aborting_codes: frozenset[str]
    # Whether a lone failing segment gets one retry without term candidates.
    simplified_retry: bool = True


class PartialBatchTranslator:
    """Translates a batch, keeping translated segments when others fail.

    `budget` caps provider calls for the whole original batch; None leaves only the
    natural halving bound. `deadline` (event-loop time) bounds every call: a call
    still running then is cancelled and its segments, and any not yet sent, fail
    with `request_deadline_exceeded` while finished ones are kept. A sub-batch's
    error becomes per-segment failures, and translate() raises only when no
    segment was translated at all.
    """

    def __init__(
        self,
        translate_once: TranslateOnce,
        policy: SplitPolicy,
        budget: CallBudget | None,
        *,
        deadline: float | None = None,
    ) -> None:
        self._translate_once = translate_once
        self._policy = policy
        self._budget = budget
        self._deadline = deadline
        # Without a shared budget the abort state lives only for this batch.
        self._abort_error: Exception | None = None

    async def translate(
        self,
        segments: list[SourceSegment],
        *,
        collect_term_candidates: bool,
    ) -> TranslationResult:
        result = await self._translate_batch(
            segments,
            collect_term_candidates=collect_term_candidates,
            simplified_retry=False,
        )
        if result.failures and not result.translations:
            first = next(iter(result.failures.values()))
            raise self._policy.error_type(first.status_code, first.code, first.message)
        return result

    async def _translate_part(
        self,
        segments: list[SourceSegment],
        *,
        collect_term_candidates: bool,
    ) -> TranslationResult:
        """Translate a sub-batch, turning its error into per-segment failures."""
        try:
            return await self._translate_batch(
                segments,
                collect_term_candidates=collect_term_candidates,
                simplified_retry=False,
            )
        except self._policy.error_type as exc:
            failure = SegmentFailure(exc.status_code, exc.code, exc.message)
            aborting = (
                exc.code in self._policy.aborting_codes
                or exc.code == REQUEST_DEADLINE_EXCEEDED
            )
            if aborting and self._aborted_by is None:
                self._set_aborted_by(exc)
            return TranslationResult(
                translations={},
                failures={segment.id: failure for segment in segments},
            )

    async def _translate_batch(
        self,
        segments: list[SourceSegment],
        *,
        collect_term_candidates: bool,
        simplified_retry: bool,
    ) -> TranslationResult:
        abort = self._aborted_by
        if isinstance(abort, self._policy.error_type):
            raise self._policy.error_type(abort.status_code, abort.code, abort.message)
        try:
            return await self._call_before_deadline(segments, collect_term_candidates)
        except self._policy.error_type as exc:
            if exc.code not in self._policy.splittable_codes:
                raise
            raw_content = getattr(exc, "raw_content", None)
            if len(segments) > 1 and raw_content:
                salvaged = await self._salvage(
                    segments,
                    raw_content,
                    collect_term_candidates=collect_term_candidates,
                )
                if salvaged is not None:
                    return salvaged
            if self._budget is not None and self._budget.remaining <= 0:
                raise
            if len(segments) > 1:
                middle = (len(segments) + 1) // 2
                halves = [
                    await self._translate_part(
                        half, collect_term_candidates=collect_term_candidates
                    )
                    for half in (segments[:middle], segments[middle:])
                ]
                return _merge(halves)
            if self._policy.simplified_retry and not simplified_retry:
                return await self._translate_batch(
                    segments,
                    collect_term_candidates=False,
                    simplified_retry=True,
                )
            raise

    async def _call_before_deadline(
        self, segments: list[SourceSegment], collect_term_candidates: bool
    ) -> TranslationResult:
        result = await self._call_once_before_deadline(
            segments, collect_term_candidates
        )
        _record_paid(dict(result.translations))
        return result

    async def _call_once_before_deadline(
        self, segments: list[SourceSegment], collect_term_candidates: bool
    ) -> TranslationResult:
        if self._deadline is None:
            return await self._translate_once(segments, collect_term_candidates)
        if asyncio.get_running_loop().time() >= self._deadline:
            raise self._deadline_error()
        timeout = asyncio.timeout_at(self._deadline)
        try:
            async with timeout:
                return await self._translate_once(segments, collect_term_candidates)
        except TimeoutError as exc:
            if not timeout.expired():
                raise
            raise self._deadline_error() from exc

    def _deadline_error(self) -> Exception:
        return self._policy.error_type(
            504,
            REQUEST_DEADLINE_EXCEEDED,
            "The provider did not finish before the request deadline",
        )

    @property
    def _aborted_by(self) -> Exception | None:
        # A shared budget carries the abort into later batches (e.g. link repair).
        if self._budget is not None:
            return self._budget.abort_error
        return self._abort_error

    def _set_aborted_by(self, error: Exception) -> None:
        if self._budget is not None:
            self._budget.abort_error = error
        else:
            self._abort_error = error

    async def _salvage(
        self,
        segments: list[SourceSegment],
        raw_content: str,
        *,
        collect_term_candidates: bool,
    ) -> TranslationResult | None:
        """Keep the complete items of a broken reply and retry only the rest."""
        partial = extract_partial_translations(
            raw_content,
            {segment.id: segment.text for segment in segments},
            collect_term_candidates=collect_term_candidates,
        )
        if partial is None or not 0 < len(partial.translations) < len(segments):
            return None
        _record_paid(dict(partial.translations))
        rest = await self._translate_part(
            [segment for segment in segments if segment.id not in partial.translations],
            collect_term_candidates=collect_term_candidates,
        )
        merged = {**partial.translations, **rest.translations}
        return TranslationResult(
            translations={
                segment.id: merged[segment.id]
                for segment in segments
                if segment.id in merged
            },
            term_candidates=partial.term_candidates + rest.term_candidates,
            failures=rest.failures,
        )


def _merge(parts: list[TranslationResult]) -> TranslationResult:
    translations: dict[str, str] = {}
    failures: dict[str, SegmentFailure] = {}
    term_candidates: tuple[GlossaryCandidate, ...] = ()
    for part in parts:
        translations.update(part.translations)
        failures.update(part.failures)
        term_candidates += part.term_candidates
    return TranslationResult(
        translations=translations,
        term_candidates=term_candidates,
        failures=failures,
    )
