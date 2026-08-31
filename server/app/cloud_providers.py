from __future__ import annotations

import json
import re
from collections.abc import Iterable
from typing import Any
from urllib.parse import quote

import httpx

from .config import Settings
from .credentials import ProviderCredentialStore
from .glossary import GlossaryTerm
from .lm_studio import (
    LMStudioError,
    SourceSegment,
    TranslationResult,
    parse_translation_result,
)
from .models import TranslationContentType, TranslationProvider
from .prompts import build_translation_system_prompt, translation_response_schema

GEMINI_API_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
OPENAI_API_BASE_URL = "https://api.openai.com/v1"
GROK_API_BASE_URL = "https://api.x.ai/v1"
OPENROUTER_API_BASE_URL = "https://openrouter.ai/api/v1"

_CLOUD_MODEL_ID_PATTERN = re.compile(r"^[A-Za-z0-9~][A-Za-z0-9._~:/-]{0,255}$")

CLOUD_TRANSLATION_PROMPT = build_translation_system_prompt(
    TranslationContentType.GENERIC,
)

CLOUD_PROVIDER_MODELS: dict[TranslationProvider, tuple[str, ...]] = {
    TranslationProvider.GEMINI: (
        "gemini-3.7-flash",
        "gemini-3.6-flash",
        "gemini-3.5-flash",
        "gemini-3.5-flash-lite",
        "gemini-3.1-flash-lite",
        "gemini-3.1-pro-preview",
        "gemini-3-flash-preview",
        "gemini-2.5-pro",
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
    ),
    TranslationProvider.OPENAI: (
        "gpt-5.6-sol",
        "gpt-5.6-terra",
        "gpt-5.6-luna",
        "gpt-5.6",
        "gpt-5.5",
        "gpt-5.5-pro",
        "gpt-5.4",
        "gpt-5.4-pro",
        "gpt-5.4-mini",
        "gpt-5.4-nano",
        "gpt-5.2",
        "gpt-5.2-pro",
        "gpt-5.1",
        "gpt-5",
        "gpt-5-pro",
        "gpt-5-mini",
        "gpt-5-nano",
        "gpt-4.1",
        "gpt-4.1-mini",
        "gpt-4o",
        "gpt-4o-mini",
    ),
    TranslationProvider.GROK: (
        "grok-4.6",
        "grok-4.5",
        "grok-4.3",
        "grok-4.20-0309-reasoning",
        "grok-4.20-0309-non-reasoning",
        "grok-4.20-multi-agent-0309",
    ),
    # OpenRouter exposes a very large, fast-changing catalogue. Its app UI accepts
    # a manually entered model identifier instead of attempting to mirror it.
    TranslationProvider.OPENROUTER: ("openrouter/auto",),
}


class CloudProviderError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


def cloud_default_model(provider: TranslationProvider) -> str:
    try:
        return CLOUD_PROVIDER_MODELS[provider][0]
    except KeyError as exc:
        raise ValueError(f"{provider.value} is not a cloud provider") from exc


def cloud_builtin_models(provider: TranslationProvider) -> list[str]:
    return list(CLOUD_PROVIDER_MODELS.get(provider, ()))


def accepts_cloud_model(provider: TranslationProvider, model_id: str) -> bool:
    model = model_id.strip().lower()
    if not provider.is_cloud or not _CLOUD_MODEL_ID_PATTERN.fullmatch(model):
        return False

    if provider is TranslationProvider.OPENROUTER:
        return "/" in model

    accepted_prefixes = {
        TranslationProvider.GEMINI: ("gemini-",),
        TranslationProvider.OPENAI: ("gpt-", "chatgpt-"),
        TranslationProvider.GROK: ("grok-",),
    }
    prefixes = accepted_prefixes.get(provider, ())
    return model.startswith(prefixes) or (
        provider is TranslationProvider.OPENAI
        and len(model) > 1
        and model[0] == "o"
        and model[1].isdigit()
    )


def accepts_discovered_cloud_model(
    provider: TranslationProvider,
    model_id: str,
) -> bool:
    """Keep automatic catalogues focused on known text-translation models."""

    model = model_id.strip().lower()
    if not accepts_cloud_model(provider, model):
        return False
    excluded_terms = {
        TranslationProvider.GEMINI: (
            "audio",
            "embedding",
            "image",
            "live",
            "omni",
            "robotics",
            "transcribe",
            "tts",
        ),
        TranslationProvider.OPENAI: (
            "audio",
            "chat",
            "codex",
            "cyber",
            "image",
            "realtime",
            "search",
            "transcribe",
            "tts",
        ),
        TranslationProvider.GROK: (
            "audio",
            "image",
            "imagine",
            "video",
            "voice",
        ),
    }
    excluded = excluded_terms.get(provider)
    if excluded is None:
        return False
    return not any(term in model for term in excluded)


class CloudProviderClient:
    def __init__(
        self,
        settings: Settings,
        credentials: ProviderCredentialStore,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.settings = settings
        self.credentials = credentials
        self._client = httpx.AsyncClient(
            headers={"Accept": "application/json"},
            timeout=settings.cloud_api_timeout_seconds,
            transport=transport,
            trust_env=False,
        )

    async def close(self) -> None:
        await self._client.aclose()

    async def list_models(self, provider: TranslationProvider) -> list[str]:
        self._require_cloud_provider(provider)
        builtins = cloud_builtin_models(provider)
        if provider is TranslationProvider.OPENROUTER:
            return builtins

        api_key = await self._credential_for(provider, required=False)
        if api_key is None:
            return builtins

        if provider is TranslationProvider.GEMINI:
            payload = await self._request_json(
                provider,
                "GET",
                f"{GEMINI_API_BASE_URL}/models?pageSize=1000",
                api_key,
                timeout=self.settings.cloud_models_timeout_seconds,
            )
            discovered = _parse_gemini_models(payload)
        else:
            base_url = (
                OPENAI_API_BASE_URL
                if provider is TranslationProvider.OPENAI
                else GROK_API_BASE_URL
            )
            payload = await self._request_json(
                provider,
                "GET",
                f"{base_url}/models",
                api_key,
                timeout=self.settings.cloud_models_timeout_seconds,
            )
            discovered = _parse_openai_compatible_models(payload)

        selectable_models = [
            *builtins,
            *filter(
                lambda model: accepts_discovered_cloud_model(provider, model),
                discovered,
            ),
        ]
        return list(dict.fromkeys(selectable_models))

    async def translate(
        self,
        provider: TranslationProvider,
        segments: Iterable[SourceSegment],
        *,
        source_language: str,
        target_language: str,
        model: str,
        glossary_terms: Iterable[GlossaryTerm] = (),
        content_type: TranslationContentType = TranslationContentType.GENERIC,
        collect_term_candidates: bool = False,
    ) -> TranslationResult:
        self._require_cloud_provider(provider)
        if not accepts_cloud_model(provider, model):
            raise CloudProviderError(
                422,
                "cloud_model_unsupported",
                "The selected model is not suitable for text translation",
            )
        segment_list = list(segments)
        glossary = tuple(glossary_terms)
        expected_sources = {segment.id: segment.text for segment in segment_list}
        system_prompt = build_translation_system_prompt(
            content_type,
            glossary,
            collect_term_candidates=collect_term_candidates,
        )
        api_key = await self._credential_for(provider, required=True)
        if api_key is None:
            raise CloudProviderError(
                409,
                "provider_credential_missing",
                "No API credential has been stored for the selected cloud provider",
            )
        prompt_input = json.dumps(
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
        )

        if provider is TranslationProvider.GEMINI:
            encoded_model = quote(model, safe="-._:")
            payload = await self._request_json(
                provider,
                "POST",
                f"{GEMINI_API_BASE_URL}/models/{encoded_model}:generateContent",
                api_key,
                json_body=_gemini_request_body(
                    prompt_input,
                    system_prompt=system_prompt,
                    collect_term_candidates=collect_term_candidates,
                ),
            )
            content = _extract_gemini_text(payload)
        elif provider is TranslationProvider.OPENAI:
            payload = await self._request_json(
                provider,
                "POST",
                f"{OPENAI_API_BASE_URL}/responses",
                api_key,
                json_body=_openai_responses_request_body(
                    model,
                    prompt_input,
                    system_prompt=system_prompt,
                    collect_term_candidates=collect_term_candidates,
                ),
            )
            content = _extract_openai_responses_text(payload)
        elif provider is TranslationProvider.GROK:
            payload = await self._request_json(
                provider,
                "POST",
                f"{GROK_API_BASE_URL}/chat/completions",
                api_key,
                json_body=_chat_completions_request_body(
                    model,
                    prompt_input,
                    system_prompt=system_prompt,
                    collect_term_candidates=collect_term_candidates,
                ),
            )
            content = _extract_chat_completions_text(payload, provider_name="xAI")
        else:
            payload = await self._request_json(
                provider,
                "POST",
                f"{OPENROUTER_API_BASE_URL}/chat/completions",
                api_key,
                json_body=_chat_completions_request_body(
                    model,
                    prompt_input,
                    system_prompt=system_prompt,
                    collect_term_candidates=collect_term_candidates,
                ),
            )
            content = _extract_chat_completions_text(
                payload,
                provider_name="OpenRouter",
            )

        try:
            return parse_translation_result(
                content,
                expected_sources,
                collect_term_candidates=collect_term_candidates,
            )
        except LMStudioError as exc:
            raise CloudProviderError(
                502,
                "invalid_cloud_provider_response",
                "The cloud provider did not return complete translation JSON",
            ) from exc

    async def _credential_for(
        self,
        provider: TranslationProvider,
        *,
        required: bool,
    ) -> str | None:
        api_key = await self.credentials.load(provider)
        if required and api_key is None:
            raise CloudProviderError(
                409,
                "provider_credential_missing",
                "No API credential has been stored for the selected cloud provider",
            )
        return api_key

    async def _request_json(
        self,
        provider: TranslationProvider,
        method: str,
        url: str,
        api_key: str,
        *,
        json_body: dict[str, Any] | None = None,
        timeout: float | None = None,
    ) -> Any:
        headers = {"Accept": "application/json"}
        if provider is TranslationProvider.GEMINI:
            headers["x-goog-api-key"] = api_key
        else:
            headers["Authorization"] = f"Bearer {api_key}"
        request_options: dict[str, Any] = {
            "headers": headers,
            "json": json_body,
        }
        if timeout is not None:
            request_options["timeout"] = timeout
        try:
            response = await self._client.request(
                method,
                url,
                **request_options,
            )
        except httpx.TimeoutException as exc:
            raise CloudProviderError(
                504,
                "cloud_provider_timeout",
                "The cloud provider did not finish before the timeout",
            ) from exc
        except httpx.RequestError as exc:
            raise CloudProviderError(
                503,
                "cloud_provider_unavailable",
                "The cloud provider is not reachable",
            ) from exc

        if response.is_error:
            if response.status_code in (401, 403):
                raise CloudProviderError(
                    502,
                    "cloud_provider_credential_rejected",
                    "The stored cloud credential was rejected by the provider",
                )
            if response.status_code == 429:
                raise CloudProviderError(
                    429,
                    "cloud_provider_rate_limited",
                    "The cloud provider rate limit or quota was reached",
                )
            status_code = 503 if response.status_code >= 500 else 502
            raise CloudProviderError(
                status_code,
                "cloud_provider_error",
                f"The cloud provider returned HTTP {response.status_code}",
            )
        try:
            return response.json()
        except ValueError as exc:
            raise CloudProviderError(
                502,
                "invalid_cloud_provider_response",
                "The cloud provider returned a non-JSON response",
            ) from exc

    @staticmethod
    def _require_cloud_provider(provider: TranslationProvider) -> None:
        if not provider.is_cloud:
            raise ValueError("The local server provider is not a cloud provider")


def _translation_schema(*, collect_term_candidates: bool = False) -> dict[str, Any]:
    return translation_response_schema(
        collect_term_candidates=collect_term_candidates,
    )


def _gemini_response_schema(*, collect_term_candidates: bool = False) -> dict[str, Any]:
    """Return the translation schema in Gemini's supported JSON Schema subset."""

    def remove_unsupported_keywords(value: Any) -> Any:
        if isinstance(value, dict):
            return {
                key: remove_unsupported_keywords(item)
                for key, item in value.items()
                if key != "additionalProperties"
            }
        if isinstance(value, list):
            return [remove_unsupported_keywords(item) for item in value]
        return value

    return remove_unsupported_keywords(
        _translation_schema(collect_term_candidates=collect_term_candidates)
    )


def _gemini_request_body(
    prompt_input: str,
    *,
    system_prompt: str = CLOUD_TRANSLATION_PROMPT,
    collect_term_candidates: bool = False,
) -> dict[str, Any]:
    return {
        "systemInstruction": {"parts": [{"text": system_prompt}]},
        "contents": [
            {"role": "user", "parts": [{"text": prompt_input}]},
        ],
        "generationConfig": {
            "responseMimeType": "application/json",
            "responseSchema": _gemini_response_schema(
                collect_term_candidates=collect_term_candidates,
            ),
        },
    }


def _openai_responses_request_body(
    model: str,
    prompt_input: str,
    *,
    system_prompt: str = CLOUD_TRANSLATION_PROMPT,
    collect_term_candidates: bool = False,
) -> dict[str, Any]:
    return {
        "model": model,
        "instructions": system_prompt,
        "input": prompt_input,
        "store": False,
        "text": {
            "format": {
                "type": "json_schema",
                "name": "translation_response",
                "strict": True,
                "schema": _translation_schema(
                    collect_term_candidates=collect_term_candidates,
                ),
            }
        },
    }


def _chat_completions_request_body(
    model: str,
    prompt_input: str,
    *,
    system_prompt: str = CLOUD_TRANSLATION_PROMPT,
    collect_term_candidates: bool = False,
) -> dict[str, Any]:
    return {
        "model": model,
        "stream": False,
        "messages": [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": prompt_input},
        ],
        "response_format": {
            "type": "json_schema",
            "json_schema": {
                "name": "translation_response",
                "strict": True,
                "schema": _translation_schema(
                    collect_term_candidates=collect_term_candidates,
                ),
            },
        },
    }


def _parse_gemini_models(payload: Any) -> list[str]:
    models = payload.get("models") if isinstance(payload, dict) else None
    if not isinstance(models, list):
        return []
    discovered: list[str] = []
    for model in models:
        if not isinstance(model, dict):
            continue
        methods = model.get("supportedGenerationMethods")
        if isinstance(methods, list) and methods and "generateContent" not in methods:
            continue
        name = model.get("name")
        if isinstance(name, str):
            discovered.append(name.removeprefix("models/").strip())
    return discovered


def _parse_openai_compatible_models(payload: Any) -> list[str]:
    models = payload.get("data") if isinstance(payload, dict) else None
    if not isinstance(models, list):
        return []
    return [
        model_id.strip()
        for item in models
        if isinstance(item, dict)
        and isinstance(model_id := item.get("id"), str)
        and model_id.strip()
    ]


def _extract_gemini_text(payload: Any) -> str:
    candidates = payload.get("candidates") if isinstance(payload, dict) else None
    if (
        not isinstance(candidates, list)
        or not candidates
        or not isinstance(candidates[0], dict)
    ):
        raise CloudProviderError(
            502,
            "invalid_cloud_provider_response",
            "Gemini did not return assistant content",
        )
    candidate = candidates[0]
    content = candidate.get("content")
    parts = content.get("parts") if isinstance(content, dict) else None
    if not isinstance(parts, list):
        raise CloudProviderError(
            502,
            "invalid_cloud_provider_response",
            "Gemini did not return assistant content",
        )
    finish_reason = candidate.get("finishReason")
    if finish_reason not in (None, "STOP", "FINISH_REASON_UNSPECIFIED"):
        raise CloudProviderError(
            502,
            "incomplete_cloud_provider_response",
            "Gemini did not finish the translation normally",
        )
    text = "".join(
        part["text"]
        for part in parts
        if isinstance(part, dict) and isinstance(part.get("text"), str)
    )
    if not text.strip():
        raise CloudProviderError(
            502,
            "invalid_cloud_provider_response",
            "Gemini returned empty assistant content",
        )
    return text


def _extract_openai_responses_text(payload: Any) -> str:
    if isinstance(payload, dict) and isinstance(payload.get("output_text"), str):
        output_text = payload["output_text"]
        if output_text.strip():
            return output_text
    text_parts: list[str] = []
    output = payload.get("output") if isinstance(payload, dict) else None
    if isinstance(output, list):
        for item in output:
            content = item.get("content") if isinstance(item, dict) else None
            if not isinstance(content, list):
                continue
            for part in content:
                if (
                    isinstance(part, dict)
                    and part.get("type") == "output_text"
                    and isinstance(part.get("text"), str)
                ):
                    text_parts.append(part["text"])
    text = "".join(text_parts)
    if not text.strip():
        raise CloudProviderError(
            502,
            "invalid_cloud_provider_response",
            "OpenAI did not return assistant content",
        )
    return text


def _extract_chat_completions_text(payload: Any, *, provider_name: str) -> str:
    try:
        content = payload["choices"][0]["message"]["content"]
    except (KeyError, IndexError, TypeError) as exc:
        raise CloudProviderError(
            502,
            "invalid_cloud_provider_response",
            f"{provider_name} did not return assistant content",
        ) from exc
    if isinstance(content, str) and content.strip():
        return content
    if isinstance(content, list):
        text = "".join(
            part["text"]
            for part in content
            if isinstance(part, dict) and isinstance(part.get("text"), str)
        )
        if text.strip():
            return text
    raise CloudProviderError(
        502,
        "invalid_cloud_provider_response",
        f"{provider_name} returned empty assistant content",
    )
