from __future__ import annotations

import asyncio
import json
import re
from collections.abc import Iterable, Iterator, Mapping
from dataclasses import dataclass, field
from typing import Any

import httpx

from .config import Settings
from .glossary import GlossaryCandidate, GlossaryTerm
from .models import (
    MODEL_ID_MAX_LENGTH,
    PrecedingContextItem,
    TranslationContentType,
)
from .prompts import (
    build_translation_system_prompt,
    build_translation_user_payload,
    translation_response_schema,
)


@dataclass(frozen=True, slots=True)
class SourceSegment:
    id: str
    text: str


@dataclass(frozen=True, slots=True)
class SegmentFailure:
    """Why one segment of a partially successful batch was not translated."""

    status_code: int
    code: str
    message: str


@dataclass(frozen=True, slots=True, eq=False)
class TranslationResult(Mapping[str, str]):
    """Translation mapping plus optional derived terminology.

    The mapping interface keeps pre-context callers compatible with the former
    ``dict[str, str]`` result while the coordinator can read candidates.
    """

    translations: dict[str, str]
    term_candidates: tuple[GlossaryCandidate, ...] = ()
    # Segments that failed while the rest of the batch succeeded; never in translations.
    failures: dict[str, SegmentFailure] = field(default_factory=dict)

    def __getitem__(self, segment_id: str) -> str:
        return self.translations[segment_id]

    def __iter__(self) -> Iterator[str]:
        return iter(self.translations)

    def __len__(self) -> int:
        return len(self.translations)


_SPLITTABLE_ERROR_CODES = frozenset(
    {"invalid_lm_studio_response", "incomplete_lm_studio_response"}
)
# Errors that would fail every remaining call of the batch, not just one segment.
_BATCH_ABORTING_ERROR_CODES = frozenset({"lm_studio_unavailable", "lm_studio_timeout"})


class LMStudioError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


class LMStudioClient:
    def __init__(
        self,
        settings: Settings,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.settings = settings
        headers = {"Accept": "application/json"}
        if settings.configured_lm_studio_api_key:
            headers["Authorization"] = (
                f"Bearer {settings.configured_lm_studio_api_key}"
            )
        self._client = httpx.AsyncClient(
            base_url=f"{settings.lm_studio_base_url}/",
            headers=headers,
            timeout=settings.lm_studio_timeout_seconds,
            transport=transport,
            trust_env=False,
        )
        # Local models share limited GPU/system memory; serialize inference calls
        # at the single-request leaf so concurrent requests never overlap and
        # recursive split-and-retry in translate() cannot deadlock.
        self._inference_semaphore = asyncio.Semaphore(1)

    async def close(self) -> None:
        await self._client.aclose()

    async def advertised_models(self) -> list[str]:
        try:
            response = await self._client.get(
                "models", timeout=self.settings.lm_studio_ready_timeout_seconds
            )
        except httpx.TimeoutException as exc:
            raise LMStudioError(
                503,
                "lm_studio_not_ready",
                "LM Studio readiness check timed out",
            ) from exc
        except httpx.RequestError as exc:
            raise LMStudioError(
                503,
                "lm_studio_unavailable",
                "LM Studio is not reachable",
            ) from exc

        if response.is_error:
            raise LMStudioError(
                503,
                "lm_studio_not_ready",
                f"LM Studio readiness check returned HTTP {response.status_code}",
            )
        try:
            payload = response.json()
        except ValueError as exc:
            raise LMStudioError(
                503,
                "lm_studio_not_ready",
                "LM Studio readiness response was not valid JSON",
            ) from exc

        data = payload.get("data") if isinstance(payload, dict) else None
        if not isinstance(data, list):
            raise LMStudioError(
                503,
                "lm_studio_not_ready",
                "LM Studio readiness response did not contain a model list",
            )
        models: list[str] = []
        seen: set[str] = set()
        for item in data:
            if not isinstance(item, dict) or not isinstance(item.get("id"), str):
                continue
            model_id = item["id"].strip()
            if (
                not model_id
                or len(model_id) > MODEL_ID_MAX_LENGTH
                or model_id in seen
            ):
                continue
            seen.add(model_id)
            models.append(model_id)
        return models

    async def translate(
        self,
        segments: Iterable[SourceSegment],
        *,
        source_language: str,
        target_language: str,
        model: str | None = None,
        glossary_terms: Iterable[GlossaryTerm] = (),
        content_type: TranslationContentType = TranslationContentType.GENERIC,
        collect_term_candidates: bool = False,
        preceding_context: Iterable[PrecedingContextItem] = (),
        deadline: float | None = None,
    ) -> TranslationResult:
        """Translate a batch, splitting it in half when the model output is
        incomplete or malformed so smaller requests can still succeed. Segments
        that still fail are returned as failures next to the translated ones."""

        # Imported here because partial_batch builds on this module's types.
        from .partial_batch import PartialBatchTranslator, SplitPolicy

        glossary = tuple(glossary_terms)
        context_items = tuple(preceding_context)

        async def translate_once(
            segment_list: list[SourceSegment], collect_candidates: bool
        ) -> TranslationResult:
            return await self._translate_once(
                segment_list,
                source_language=source_language,
                target_language=target_language,
                model=model,
                glossary_terms=glossary,
                content_type=content_type,
                collect_term_candidates=collect_candidates,
                preceding_context=context_items,
            )

        policy = SplitPolicy(
            error_type=LMStudioError,
            splittable_codes=_SPLITTABLE_ERROR_CODES,
            aborting_codes=_BATCH_ABORTING_ERROR_CODES,
            simplified_retry=False,
        )
        # No call budget: local inference is free and halving bounds the calls.
        # The deadline also bounds waiting for the shared inference slot.
        return await PartialBatchTranslator(
            translate_once, policy, None, deadline=deadline
        ).translate(list(segments), collect_term_candidates=collect_term_candidates)

    async def _translate_once(
        self,
        segments: Iterable[SourceSegment],
        *,
        source_language: str,
        target_language: str,
        model: str | None = None,
        glossary_terms: Iterable[GlossaryTerm] = (),
        content_type: TranslationContentType = TranslationContentType.GENERIC,
        collect_term_candidates: bool = False,
        preceding_context: Iterable[PrecedingContextItem] = (),
    ) -> TranslationResult:
        segment_list = list(segments)
        glossary = tuple(glossary_terms)
        expected_sources = {segment.id: segment.text for segment in segment_list}
        request_payload = {
            "model": model if model is not None else self.settings.translation_model,
            "temperature": 0.1,
            "max_tokens": self.settings.lm_studio_max_tokens,
            "stream": False,
            "response_format": {
                "type": "json_schema",
                "json_schema": {
                    "name": "translation_response",
                    "strict": True,
                    "schema": translation_response_schema(
                        collect_term_candidates=collect_term_candidates
                    ),
                },
            },
            "messages": [
                {
                    "role": "system",
                    "content": build_translation_system_prompt(
                        content_type,
                        glossary,
                        collect_term_candidates=collect_term_candidates,
                        target_language=target_language,
                    ),
                },
                {
                    "role": "user",
                    "content": build_translation_user_payload(
                        source_language=source_language,
                        target_language=target_language,
                        items=[
                            {"id": segment.id, "text": segment.text}
                            for segment in segment_list
                        ],
                        preceding_context=preceding_context,
                    ),
                },
            ],
        }

        try:
            async with self._inference_semaphore:
                response = await self._client.post(
                    "chat/completions", json=request_payload
                )
        except httpx.TimeoutException as exc:
            raise LMStudioError(
                504,
                "lm_studio_timeout",
                "LM Studio did not finish the translation before the timeout",
            ) from exc
        except httpx.RequestError as exc:
            raise LMStudioError(
                503,
                "lm_studio_unavailable",
                "LM Studio is not reachable",
            ) from exc

        if response.is_error:
            status = 503 if response.status_code >= 500 else 502
            raise LMStudioError(
                status,
                "lm_studio_error",
                f"LM Studio request failed with HTTP {response.status_code}",
            )

        try:
            payload = response.json()
        except ValueError as exc:
            raise LMStudioError(
                502,
                "invalid_lm_studio_response",
                "LM Studio returned a non-JSON response",
            ) from exc

        content = _extract_message_content(payload)
        return parse_translation_result(
            content,
            expected_sources,
            collect_term_candidates=collect_term_candidates,
            allow_plain_text_fallback=False,
        )


def _extract_message_content(payload: Any) -> str:
    try:
        choice = payload["choices"][0]
        finish_reason = choice["finish_reason"]
        content = choice["message"]["content"]
    except (KeyError, IndexError, TypeError) as exc:
        raise LMStudioError(
            502,
            "invalid_lm_studio_response",
            "LM Studio response did not contain assistant content",
        ) from exc

    if finish_reason != "stop":
        if finish_reason == "length":
            raise LMStudioError(
                502,
                "incomplete_lm_studio_response",
                "LM Studio stopped before completing the translation",
            )
        raise LMStudioError(
            502,
            "invalid_lm_studio_response",
            "LM Studio did not finish the response normally",
        )

    if isinstance(content, str) and content.strip():
        return content
    if isinstance(content, list):
        text_parts = [
            part.get("text", "")
            for part in content
            if isinstance(part, dict) and isinstance(part.get("text"), str)
        ]
        combined = "".join(text_parts)
        if combined.strip():
            return combined
    raise LMStudioError(
        502,
        "invalid_lm_studio_response",
        "LM Studio returned empty assistant content",
    )


_REASONING_TAG_NAMES = "think|thinking|thought|analysis|reasoning"
_CLOSED_REASONING_TAG_PATTERN = re.compile(
    rf"<({_REASONING_TAG_NAMES})>.*?</\1>",
    flags=re.IGNORECASE | re.DOTALL,
)
_STRAY_CLOSING_REASONING_TAG_PATTERN = re.compile(
    rf"^.*?</(?:{_REASONING_TAG_NAMES})>",
    flags=re.IGNORECASE | re.DOTALL,
)
_UNCLOSED_LEADING_REASONING_TAG_PATTERN = re.compile(
    rf"^\s*<(?:{_REASONING_TAG_NAMES})>\s*",
    flags=re.IGNORECASE,
)
_TRANSLATION_TEXT_FIELD_NAMES = (
    "text",
    "translation",
    "translatedText",
    "translated_text",
    "translated",
    "target",
    "output",
    "content",
)
_JSON_FRAGMENT_KEY_PATTERN = re.compile(
    r'"(?:translations|termCandidates|translatedText|translated_text|'
    r'translation|id|text|items|results|data)"\s*:',
    flags=re.IGNORECASE,
)
_TRAILING_DIGITS_PATTERN = re.compile(r"(\d+)$")


def parse_translation_result(
    content: str,
    expected_sources: dict[str, str],
    *,
    collect_term_candidates: bool = False,
    allow_plain_text_fallback: bool = True,
) -> TranslationResult:
    """Extract translations and optional terminology from JSON model output."""

    cleaned, has_unclosed_reasoning = _strip_reasoning_tags(content)
    expected_ids = tuple(expected_sources.keys())
    candidates = _extract_json_candidates(cleaned)

    for value in _decode_json_values(candidates):
        result = _normalise_translation_payload(
            value,
            collect_term_candidates,
            expected_ids=expected_ids,
        )
        if result is None:
            continue
        raw_translations, term_candidates = result
        remapped = _remap_translation_ids(
            raw_translations,
            expected_ids,
            require_all=True,
        )
        if remapped is None:
            continue
        cleaned_translations = _clean_and_validate_translations(
            remapped,
            expected_sources,
        )
        if cleaned_translations is None:
            continue
        return TranslationResult(
            translations={
                segment_id: cleaned_translations[segment_id]
                for segment_id in expected_sources
            },
            term_candidates=tuple(term_candidates),
        )

    if not has_unclosed_reasoning:
        labelled_translations = _parse_labelled_translations(
            cleaned,
            expected_sources,
        )
        if labelled_translations is not None:
            return TranslationResult(translations=labelled_translations)

        if allow_plain_text_fallback and len(expected_sources) == 1:
            plain_translations = _parse_single_segment_plain_text(
                cleaned,
                expected_sources,
            )
            if plain_translations is not None:
                return TranslationResult(translations=plain_translations)

    raise LMStudioError(
        502,
        "invalid_lm_studio_response",
        "LM Studio output did not contain all requested translation ids",
    )


def extract_partial_translations(
    content: str,
    expected_sources: dict[str, str],
    *,
    collect_term_candidates: bool = False,
) -> TranslationResult | None:
    """Extract any valid subset of expected translation ids from JSON output."""

    if not expected_sources or not content.strip():
        return None

    cleaned, _ = _strip_reasoning_tags(content)
    expected_ids = tuple(expected_sources.keys())
    candidates = _extract_json_candidates(cleaned)

    best_translations: dict[str, str] = {}
    best_term_candidates: tuple[GlossaryCandidate, ...] = ()

    for value in _decode_json_values(candidates):
        result = _normalise_translation_payload(
            value,
            collect_term_candidates,
            expected_ids=expected_ids,
            allow_partial_items=True,
        )
        if result is None:
            continue
        raw_translations, term_candidates = result
        remapped = _remap_translation_ids(
            raw_translations,
            expected_ids,
            require_all=False,
        )
        if not remapped:
            continue
        cleaned_subset = _clean_partial_translations(remapped, expected_sources)
        if len(cleaned_subset) > len(best_translations):
            best_translations = cleaned_subset
            best_term_candidates = tuple(term_candidates)

    if not best_translations:
        salvaged_items = _extract_individual_item_objects(candidates, expected_sources)
        if salvaged_items:
            best_translations = salvaged_items

    if not best_translations:
        return None

    ordered = {
        segment_id: best_translations[segment_id]
        for segment_id in expected_sources
        if segment_id in best_translations
    }
    return TranslationResult(
        translations=ordered,
        term_candidates=best_term_candidates,
    )


def _strip_reasoning_tags(content: str) -> tuple[str, bool]:
    cleaned = _CLOSED_REASONING_TAG_PATTERN.sub("", content)
    if _STRAY_CLOSING_REASONING_TAG_PATTERN.search(cleaned):
        cleaned = _STRAY_CLOSING_REASONING_TAG_PATTERN.sub("", cleaned, count=1)
    cleaned = cleaned.strip()
    has_unclosed = _UNCLOSED_LEADING_REASONING_TAG_PATTERN.match(cleaned) is not None
    return cleaned, has_unclosed


def _extract_json_candidates(cleaned: str) -> list[str]:
    candidates: list[str] = [cleaned]
    for match in re.finditer(
        r"```(?:json)?\s*(.*?)```",
        cleaned,
        flags=re.IGNORECASE | re.DOTALL,
    ):
        inner = match.group(1).strip()
        if inner and inner not in candidates:
            candidates.append(inner)
    unclosed_fence = re.search(
        r"```(?:json)?\s*(.+)$",
        cleaned,
        flags=re.IGNORECASE | re.DOTALL,
    )
    if unclosed_fence is not None:
        inner = unclosed_fence.group(1).strip()
        if inner and inner not in candidates:
            candidates.append(inner)
    return candidates


def _decode_json_values(candidates: list[str]) -> Iterator[Any]:
    decoder = json.JSONDecoder()
    for replace_smart_quotes in (None, False, True):
        for raw_candidate in candidates:
            if replace_smart_quotes is None:
                candidate = raw_candidate
            else:
                candidate = _repair_json_text(
                    raw_candidate,
                    replace_smart_quotes=replace_smart_quotes,
                )
                if candidate == raw_candidate:
                    continue
            try:
                yield json.loads(candidate)
            except json.JSONDecodeError:
                for match in re.finditer(r"[\[{]", candidate):
                    try:
                        value, _ = decoder.raw_decode(candidate[match.start() :])
                    except json.JSONDecodeError:
                        continue
                    yield value


def _repair_json_text(text: str, *, replace_smart_quotes: bool = False) -> str:
    """Repair common LLM JSON syntax errors conservatively.

    Fixes unescaped raw newlines/tabs inside JSON strings and trailing commas
    before ``}`` or ``]`` outside strings. Optionally normalizes curly double
    quotes as a last-resort fallback.
    """

    source = text
    if replace_smart_quotes:
        source = source.replace("\u201c", '"').replace("\u201d", '"')

    out: list[str] = []
    in_string = False
    escaped = False
    length = len(source)
    index = 0
    while index < length:
        ch = source[index]
        if in_string:
            if escaped:
                out.append(ch)
                escaped = False
            elif ch == "\\":
                out.append(ch)
                escaped = True
            elif ch == '"':
                out.append(ch)
                in_string = False
            elif ch == "\n":
                out.append("\\n")
            elif ch == "\r":
                if index + 1 < length and source[index + 1] == "\n":
                    out.append("\\n")
                    index += 1
                else:
                    out.append("\\r")
            elif ch == "\t":
                out.append("\\t")
            else:
                out.append(ch)
        else:
            if ch == '"':
                out.append(ch)
                in_string = True
            elif ch == ",":
                lookahead = index + 1
                while lookahead < length and source[lookahead] in " \t\r\n":
                    lookahead += 1
                if lookahead < length and source[lookahead] in "}]":
                    index += 1
                    continue
                out.append(ch)
            else:
                out.append(ch)
        index += 1
    return "".join(out)


def _extract_individual_item_objects(
    candidates: list[str],
    expected_sources: dict[str, str],
) -> dict[str, str]:
    """Salvage complete item objects from truncated JSON streams."""

    expected_ids = tuple(expected_sources.keys())
    decoder = json.JSONDecoder()
    best: dict[str, str] = {}

    for raw_candidate in candidates:
        for candidate in (
            raw_candidate,
            _repair_json_text(raw_candidate, replace_smart_quotes=False),
        ):
            raw_items: dict[str, str] = {}
            for match in re.finditer(r"\{", candidate):
                try:
                    obj, _ = decoder.raw_decode(candidate[match.start() :])
                except json.JSONDecodeError:
                    continue
                if not isinstance(obj, dict):
                    continue
                extracted = _extract_translation_item(obj)
                if extracted is None:
                    continue
                item_id, item_text = extracted
                if item_id not in raw_items:
                    raw_items[item_id] = item_text
            if not raw_items:
                continue
            remapped = _remap_translation_ids(
                raw_items,
                expected_ids,
                require_all=False,
            )
            if not remapped:
                continue
            cleaned = _clean_partial_translations(remapped, expected_sources)
            if len(cleaned) > len(best):
                best = cleaned
    return best


def _extract_translation_item(item: dict[str, Any]) -> tuple[str, str] | None:
    raw_id = item.get("id")
    if isinstance(raw_id, bool) or not isinstance(raw_id, (str, int)):
        return None
    item_id = str(raw_id)
    text = next(
        (
            item[key]
            for key in _TRANSLATION_TEXT_FIELD_NAMES
            if isinstance(item.get(key), str)
        ),
        None,
    )
    if text is None:
        return None
    return item_id, text


def _normalise_translation_payload(
    value: Any,
    collect_term_candidates: bool,
    *,
    expected_ids: tuple[str, ...] = (),
    allow_partial_items: bool = False,
) -> tuple[dict[str, str], list[GlossaryCandidate]] | None:
    candidates: list[GlossaryCandidate] = []
    if isinstance(value, dict):
        if collect_term_candidates:
            candidates = _normalise_term_candidates(value.get("termCandidates"))
        for key in ("translations", "items", "results", "data"):
            if key in value:
                translations = _normalise_translation_values(
                    value[key],
                    expected_ids=expected_ids,
                    allow_partial_items=allow_partial_items,
                )
                if translations is not None:
                    return translations, candidates
        if (
            value
            and all(isinstance(key, str) for key in value)
            and all(isinstance(item, str) for item in value.values())
        ):
            return dict(value), candidates
        return None

    translations = _normalise_translation_values(
        value,
        expected_ids=expected_ids,
        allow_partial_items=allow_partial_items,
    )
    if translations is not None:
        return translations, candidates
    return None


def _normalise_translation_values(
    value: Any,
    *,
    expected_ids: tuple[str, ...] = (),
    allow_partial_items: bool = False,
) -> dict[str, str] | None:
    if isinstance(value, dict):
        for key in ("translations", "items", "results", "data"):
            if key in value:
                return _normalise_translation_values(
                    value[key],
                    expected_ids=expected_ids,
                    allow_partial_items=allow_partial_items,
                )
        if (
            value
            and all(isinstance(key, str) for key in value)
            and all(isinstance(item, str) for item in value.values())
        ):
            return dict(value)
        return None

    if not isinstance(value, list):
        return None

    if (
        expected_ids
        and len(value) == len(expected_ids)
        and all(isinstance(item, str) for item in value)
    ):
        return dict(zip(expected_ids, value, strict=True))

    translations: dict[str, str] = {}
    for item in value:
        if not isinstance(item, dict):
            if allow_partial_items:
                continue
            return None
        extracted = _extract_translation_item(item)
        if extracted is None:
            if allow_partial_items:
                continue
            return None
        item_id, text = extracted
        if item_id in translations:
            if allow_partial_items:
                continue
            return None
        translations[item_id] = text
    if allow_partial_items and not translations:
        return None
    return translations


def _normalize_id_token(value: str) -> str:
    return re.sub(r"[\s_]+", "-", value.strip().casefold())


def _remap_translation_ids(
    translations: dict[str, str],
    expected_ids: tuple[str, ...],
    *,
    require_all: bool,
) -> dict[str, str] | None:
    expected_set = set(expected_ids)
    if set(translations.keys()) == expected_set:
        return translations

    remapped: dict[str, str] = {}
    unmatched_returned: list[tuple[str, str]] = []
    for raw_id, text in translations.items():
        if raw_id in expected_set and raw_id not in remapped:
            remapped[raw_id] = text
        else:
            unmatched_returned.append((raw_id, text))

    remaining_expected = [
        segment_id for segment_id in expected_ids if segment_id not in remapped
    ]

    if unmatched_returned and remaining_expected:
        norm_to_expected: dict[str, list[str]] = {}
        digit_to_expected: dict[str, list[str]] = {}
        for segment_id in remaining_expected:
            norm_to_expected.setdefault(_normalize_id_token(segment_id), []).append(
                segment_id
            )
            digit_match = _TRAILING_DIGITS_PATTERN.search(segment_id)
            if digit_match is not None:
                digit_to_expected.setdefault(digit_match.group(1), []).append(
                    segment_id
                )

        still_unmatched: list[tuple[str, str]] = []
        for raw_id, text in unmatched_returned:
            norm_raw = _normalize_id_token(raw_id)
            candidates = [
                eid
                for eid in norm_to_expected.get(norm_raw, ())
                if eid not in remapped
            ]
            if len(candidates) == 1:
                remapped[candidates[0]] = text
                continue
            stripped = raw_id.strip()
            if stripped.isdigit():
                digit_candidates = [
                    eid
                    for eid in digit_to_expected.get(stripped, ())
                    if eid not in remapped
                ]
                if len(digit_candidates) == 1:
                    remapped[digit_candidates[0]] = text
                    continue
            still_unmatched.append((raw_id, text))
        unmatched_returned = still_unmatched

    if require_all:
        if unmatched_returned or len(remapped) != len(expected_ids):
            return None
        return remapped

    return remapped or None


def _clean_and_validate_translations(
    translations: dict[str, str],
    expected_sources: dict[str, str],
) -> dict[str, str] | None:
    cleaned = {
        segment_id: _clean_translation_text(
            translated_text,
            expected_sources[segment_id],
        )
        for segment_id, translated_text in translations.items()
    }
    if any(
        expected_sources[segment_id].strip() and not translated_text.strip()
        for segment_id, translated_text in cleaned.items()
    ):
        return None
    return cleaned


def _clean_partial_translations(
    translations: dict[str, str],
    expected_sources: dict[str, str],
) -> dict[str, str]:
    cleaned: dict[str, str] = {}
    for segment_id, translated_text in translations.items():
        if segment_id not in expected_sources:
            continue
        cleaned_text = _clean_translation_text(
            translated_text,
            expected_sources[segment_id],
        )
        if expected_sources[segment_id].strip() and not cleaned_text.strip():
            continue
        cleaned[segment_id] = cleaned_text
    return cleaned


def _parse_single_segment_plain_text(
    content: str,
    expected_sources: dict[str, str],
) -> dict[str, str] | None:
    """Accept clean plain-text output when only one segment was requested."""

    if len(expected_sources) != 1:
        return None
    stripped = content.strip()
    if not stripped:
        return None
    if stripped.startswith(("{", "[")):
        return None
    if _JSON_FRAGMENT_KEY_PATTERN.search(stripped) is not None:
        return None

    segment_id, source_text = next(iter(expected_sources.items()))
    cleaned_text = _clean_translation_text(stripped, source_text).strip()
    if not cleaned_text and source_text.strip():
        return None
    if cleaned_text.startswith(("{", "[")):
        return None
    if _JSON_FRAGMENT_KEY_PATTERN.search(cleaned_text) is not None:
        return None
    if _looks_like_non_translation(cleaned_text, source_text):
        return None
    return {segment_id: cleaned_text}


# Plain-text output has no JSON structure to vouch for it, so a refusal or a
# commentary would otherwise be cached as the translation of the segment.
# Each pattern needs a first-person refusal aimed at the task itself, so ordinary
# narration such as "他無法處理這份痛苦" is never mistaken for a refusal.
_REFUSAL_PATTERNS = tuple(
    re.compile(pattern, flags=re.IGNORECASE | re.DOTALL)
    for pattern in (
        r"\bI\s*(?:['’]m|am)?\s*(?:can(?:not|['’]t)|unable to|not able to|won['’]t|"
        r"will not|must decline)\b.{0,60}?\b(?:translat\w*|"
        r"(?:this|that|your|the) (?:request|content|text|passage)|"
        r"(?:help|assist) (?:you )?with (?:that|this)|guidelines|polic(?:y|ies))\b",
        r"\bas an AI (?:language )?model\b",
        r"我(?:無法|无法|不能|沒辦法|没办法)(?:為你|为你|為您|为您)?.{0,8}?"
        r"(?:翻譯|翻译|(?:這個|这个|此|該|该|您的|你的)(?:請求|请求|要求|內容|内容)|"
        r"(?:這段|这段)(?:內容|内容|文字))",
        r"(?:作為|作为)(?:一個|一个)?(?:AI|人工智慧|人工智能)?(?:語言模型|语言模型)",
    )
)
_PLAIN_TEXT_MAX_LENGTH_RATIO = 4
_PLAIN_TEXT_LENGTH_SLACK = 40


def _looks_like_refusal(text: str) -> bool:
    return any(pattern.search(text) for pattern in _REFUSAL_PATTERNS)


def _looks_like_non_translation(translated_text: str, source_text: str) -> bool:
    """Reject refusals and commentary that a single-segment plain-text reply may carry."""

    source_length = len(source_text.strip())
    if len(translated_text) > (
        source_length * _PLAIN_TEXT_MAX_LENGTH_RATIO + _PLAIN_TEXT_LENGTH_SLACK
    ):
        return True
    # A source that itself apologises (dialogue) may legitimately translate to one.
    return _looks_like_refusal(translated_text) and not _looks_like_refusal(source_text)


def _parse_labelled_translations(
    content: str,
    expected_sources: dict[str, str],
) -> dict[str, str] | None:
    """Accept a conservative ``segment-id: translation`` fallback from small models."""

    if not expected_sources:
        return None
    expected_ids = sorted(expected_sources, key=len, reverse=True)
    id_pattern = "|".join(re.escape(segment_id) for segment_id in expected_ids)
    line_pattern = re.compile(
        rf"^\s*(?:[-*]\s*)?[`\"']?(?P<id>{id_pattern})[`\"']?\s*[:：=]\s*(?P<text>.+?)\s*$"
    )
    translations: dict[str, str] = {}
    for line in content.splitlines():
        match = line_pattern.match(line)
        if match is None:
            continue
        segment_id = match.group("id")
        if segment_id in translations:
            return None
        translated_text = match.group("text").strip()
        if (
            len(translated_text) >= 2
            and translated_text[0] == translated_text[-1]
            and translated_text[0] in {'"', "'"}
        ):
            translated_text = translated_text[1:-1]
        translations[segment_id] = _clean_translation_text(
            translated_text,
            expected_sources[segment_id],
        )
    if translations.keys() != expected_sources.keys():
        return None
    if any(
        expected_sources[segment_id].strip() and not translated_text.strip()
        for segment_id, translated_text in translations.items()
    ):
        return None
    return {segment_id: translations[segment_id] for segment_id in expected_sources}


_LEADING_TRANSLATION_LABEL = re.compile(
    r"^\s*(?:(?:以下(?:是|為)?\s*)?(?:翻譯(?:結果|內容|文本)?|譯文)|"
    r"translation|translated\s+text)\s*[:：]\s*",
    flags=re.IGNORECASE,
)
_TRAILING_TRANSLATOR_NOTE = re.compile(
    r"(?:\r?\n)+\s*(?:[（(【[]\s*)?"
    r"(?:譯者?註|翻譯註解|註解|備註|說明|translator['’]?s\s+note|note|explanation)"
    r"\s*[:：]",
    flags=re.IGNORECASE,
)
_TRANSLATION_FENCE = re.compile(
    r"^\s*```(?:text|plaintext|markdown)?\s*\n?(.*?)\n?```\s*$",
    flags=re.IGNORECASE | re.DOTALL,
)


def _clean_translation_text(translated_text: str, source_text: str) -> str:
    """Remove unmistakable assistant framing while preserving ordinary translated prose."""

    text = translated_text
    fenced = _TRANSLATION_FENCE.fullmatch(text)
    if fenced is not None and _TRANSLATION_FENCE.fullmatch(source_text) is None:
        text = fenced.group(1)
    if _LEADING_TRANSLATION_LABEL.match(source_text) is None:
        text = _LEADING_TRANSLATION_LABEL.sub("", text, count=1)
    if _TRAILING_TRANSLATOR_NOTE.search(source_text) is None:
        note = _TRAILING_TRANSLATOR_NOTE.search(text)
        if note is not None:
            text = text[: note.start()].rstrip()
    return text


def _normalise_term_candidates(value: Any) -> list[GlossaryCandidate]:
    if not isinstance(value, list):
        return []
    candidates: list[GlossaryCandidate] = []
    for item in value[:16]:
        if not isinstance(item, dict):
            continue
        source = item.get("source")
        target = item.get("target")
        term_type = item.get("type")
        confidence = item.get("confidence")
        if (
            not isinstance(source, str)
            or not isinstance(target, str)
            or not isinstance(term_type, str)
            or isinstance(confidence, bool)
            or not isinstance(confidence, (int, float))
        ):
            continue
        source = source.strip()
        target = target.strip()
        term_type = term_type.strip()
        if (
            not source
            or not target
            or not term_type
            or len(source) > 256
            or len(target) > 256
            or len(term_type) > 64
            or not 0 <= float(confidence) <= 1
        ):
            continue
        candidates.append(
            GlossaryCandidate(
                source_term=source,
                target_term=target,
                term_type=term_type,
                confidence=float(confidence),
            )
        )
    return candidates
