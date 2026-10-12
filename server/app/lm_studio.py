from __future__ import annotations

import json
import re
from collections.abc import Iterable, Iterator, Mapping
from dataclasses import dataclass
from typing import Any

import httpx

from .config import Settings
from .glossary import GlossaryCandidate, GlossaryTerm
from .models import MODEL_ID_MAX_LENGTH, TranslationContentType
from .prompts import build_translation_system_prompt, translation_response_schema


@dataclass(frozen=True, slots=True)
class SourceSegment:
    id: str
    text: str


@dataclass(frozen=True, slots=True, eq=False)
class TranslationResult(Mapping[str, str]):
    """Translation mapping plus optional derived terminology.

    The mapping interface keeps pre-context callers compatible with the former
    ``dict[str, str]`` result while the coordinator can read candidates.
    """

    translations: dict[str, str]
    term_candidates: tuple[GlossaryCandidate, ...] = ()

    def __getitem__(self, segment_id: str) -> str:
        return self.translations[segment_id]

    def __iter__(self) -> Iterator[str]:
        return iter(self.translations)

    def __len__(self) -> int:
        return len(self.translations)


_SPLITTABLE_ERROR_CODES = frozenset(
    {"invalid_lm_studio_response", "incomplete_lm_studio_response"}
)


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
    ) -> TranslationResult:
        """Translate a batch, splitting it in half when the model output is
        incomplete or malformed so smaller requests can still succeed."""

        segment_list = list(segments)
        glossary = tuple(glossary_terms)
        try:
            return await self._translate_once(
                segment_list,
                source_language=source_language,
                target_language=target_language,
                model=model,
                glossary_terms=glossary,
                content_type=content_type,
                collect_term_candidates=collect_term_candidates,
            )
        except LMStudioError as exc:
            if len(segment_list) <= 1 or exc.code not in _SPLITTABLE_ERROR_CODES:
                raise

        middle = (len(segment_list) + 1) // 2
        halves: list[TranslationResult] = []
        for half in (segment_list[:middle], segment_list[middle:]):
            halves.append(
                await self.translate(
                    half,
                    source_language=source_language,
                    target_language=target_language,
                    model=model,
                    glossary_terms=glossary,
                    content_type=content_type,
                    collect_term_candidates=collect_term_candidates,
                )
            )
        translations: dict[str, str] = {}
        term_candidates: tuple[GlossaryCandidate, ...] = ()
        for part in halves:
            translations.update(part.translations)
            term_candidates += part.term_candidates
        return TranslationResult(
            translations=translations, term_candidates=term_candidates
        )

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
                    ),
                },
                {
                    "role": "user",
                    "content": json.dumps(
                        {
                            "sourceLanguage": source_language,
                            "targetLanguage": target_language,
                            "items": [
                                {"id": segment.id, "text": segment.text}
                                for segment in segment_list
                            ],
                        },
                        ensure_ascii=False,
                        separators=(",", ":"),
                    ),
                },
            ],
        }

        try:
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


def parse_translation_content(
    content: str, expected_sources: dict[str, str]
) -> dict[str, str]:
    """Backward-compatible helper returning only the translated segment mapping."""

    return parse_translation_result(content, expected_sources).translations


def parse_translation_result(
    content: str,
    expected_sources: dict[str, str],
    *,
    collect_term_candidates: bool = False,
) -> TranslationResult:
    """Extract translations and optional terminology from JSON model output."""

    cleaned = re.sub(
        r"<(think|analysis)>.*?</\1>",
        "",
        content,
        flags=re.IGNORECASE | re.DOTALL,
    ).strip()
    json_candidates = [cleaned]
    json_candidates.extend(
        match.group(1).strip()
        for match in re.finditer(
            r"```(?:json)?\s*(.*?)```", cleaned, flags=re.IGNORECASE | re.DOTALL
        )
    )

    decoder = json.JSONDecoder()
    parsed_values: list[Any] = []
    for candidate in json_candidates:
        try:
            parsed_values.append(json.loads(candidate))
        except json.JSONDecodeError:
            for match in re.finditer(r"[\[{]", candidate):
                try:
                    value, _ = decoder.raw_decode(candidate[match.start() :])
                except json.JSONDecodeError:
                    continue
                parsed_values.append(value)

    for value in parsed_values:
        result = _normalise_translation_payload(value, collect_term_candidates)
        if result is None:
            continue
        translations, term_candidates = result
        if translations.keys() != expected_sources.keys():
            continue
        translations = {
            segment_id: _clean_translation_text(
                translated_text,
                expected_sources[segment_id],
            )
            for segment_id, translated_text in translations.items()
        }
        if any(
            expected_sources[segment_id].strip() and not translated_text.strip()
            for segment_id, translated_text in translations.items()
        ):
            continue
        return TranslationResult(
            translations={
                segment_id: translations[segment_id] for segment_id in expected_sources
            },
            term_candidates=tuple(term_candidates),
        )

    labelled_translations = _parse_labelled_translations(cleaned, expected_sources)
    if labelled_translations is not None:
        return TranslationResult(translations=labelled_translations)

    raise LMStudioError(
        502,
        "invalid_lm_studio_response",
        "LM Studio output did not contain all requested translation ids",
    )


def _normalise_translation_payload(
    value: Any,
    collect_term_candidates: bool,
) -> tuple[dict[str, str], list[GlossaryCandidate]] | None:
    candidates: list[GlossaryCandidate] = []
    if isinstance(value, dict):
        if collect_term_candidates:
            candidates = _normalise_term_candidates(value.get("termCandidates"))
        for key in ("translations", "items", "results", "data"):
            if key in value:
                translations = _normalise_translation_values(value[key])
                if translations is not None:
                    return translations, candidates
        if (
            value
            and all(isinstance(key, str) for key in value)
            and all(isinstance(item, str) for item in value.values())
        ):
            return dict(value), candidates
        return None

    translations = _normalise_translation_values(value)
    if translations is not None:
        return translations, candidates
    return None


def _normalise_translation_values(value: Any) -> dict[str, str] | None:
    if isinstance(value, dict):
        for key in ("translations", "items", "results", "data"):
            if key in value:
                return _normalise_translation_values(value[key])
        if (
            value
            and all(isinstance(key, str) for key in value)
            and all(isinstance(item, str) for item in value.values())
        ):
            return dict(value)
        return None

    if not isinstance(value, list):
        return None

    translations: dict[str, str] = {}
    for item in value:
        if not isinstance(item, dict) or not isinstance(item.get("id"), str):
            return None
        text = next(
            (
                item[key]
                for key in ("text", "translation", "translatedText")
                if isinstance(item.get(key), str)
            ),
            None,
        )
        if text is None or item["id"] in translations:
            return None
        translations[item["id"]] = text
    return translations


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
