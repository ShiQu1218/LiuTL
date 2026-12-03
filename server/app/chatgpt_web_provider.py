from __future__ import annotations

import asyncio
import json
from collections.abc import AsyncIterator, Iterable
from typing import Any
from uuid import uuid4

import httpx

from .config import Settings
from .glossary import GlossaryTerm
from .lm_studio import (
    LMStudioError,
    SourceSegment,
    TranslationResult,
    parse_translation_result,
)
from .models import PrecedingContextItem, TranslationContentType
from .partial_batch import PartialBatchTranslator, SplitPolicy
from .prompts import build_translation_system_prompt, build_translation_user_payload
from .retry_budget import CallBudget

CHATGPT_WEB_MODEL = "chatgpt-web"
# Upper bound on bridge turns for one original translate() batch, including
# split-and-retry, partial-salvage and simplified retries. Each turn spends the
# user's ChatGPT message quota and holds the bridge's single-turn lock.
MAX_CHATGPT_WEB_CALLS_PER_BATCH = 6
_SPLITTABLE_CHATGPT_WEB_ERROR_CODES = frozenset(
    {"invalid_chatgpt_web_response", "incomplete_chatgpt_web_response"}
)
# Session-level errors that would fail every remaining turn of the batch too.
_BATCH_ABORTING_CHATGPT_WEB_ERROR_CODES = frozenset(
    {
        "chatgpt_web_authentication_required",
        "chatgpt_web_bridge_unauthorized",
        "chatgpt_web_bridge_unavailable",
        "chatgpt_web_browser_not_ready",
        "chatgpt_web_browser_unavailable",
        "chatgpt_web_browser_verification_required",
        "chatgpt_web_login_timeout",
        "chatgpt_web_model_unavailable",
        "chatgpt_web_navigation_failed",
        "chatgpt_web_navigation_timeout",
        "chatgpt_web_page_closed",
        "chatgpt_web_rate_limited",
        "chatgpt_web_session_expired",
        "chatgpt_web_timeout",
        "chatgpt_web_ui_changed",
    }
)


class ChatGPTWebProviderError(Exception):
    def __init__(
        self,
        status_code: int,
        code: str,
        message: str,
        *,
        raw_content: str | None = None,
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.raw_content = raw_content


_SPLIT_POLICY = SplitPolicy(
    error_type=ChatGPTWebProviderError,
    splittable_codes=_SPLITTABLE_CHATGPT_WEB_ERROR_CODES,
    aborting_codes=_BATCH_ABORTING_CHATGPT_WEB_ERROR_CODES,
)


def accepts_chatgpt_web_model(model_id: str) -> bool:
    return model_id.strip().lower() == CHATGPT_WEB_MODEL


class ChatGPTWebProvider:
    """Translation provider backed by the loopback ChatGPT browser bridge."""

    def __init__(
        self,
        settings: Settings,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.settings = settings
        headers = {"Accept": "application/json"}
        secret = settings.configured_chatgpt_web_bridge_secret
        if secret is not None:
            headers["X-Bridge-Secret"] = secret
        self._client = httpx.AsyncClient(
            base_url=f"{settings.chatgpt_web_bridge_url}/",
            headers=headers,
            timeout=settings.chatgpt_web_timeout_seconds,
            transport=transport,
            trust_env=False,
        )

    async def close(self) -> None:
        await self._client.aclose()

    async def list_models(self) -> list[str]:
        try:
            response = await self._client.get(
                "v1/models",
                timeout=self.settings.chatgpt_web_models_timeout_seconds,
            )
        except httpx.TimeoutException as exc:
            raise ChatGPTWebProviderError(
                503,
                "chatgpt_web_bridge_timeout",
                "The ChatGPT Web bridge model check timed out",
            ) from exc
        except httpx.RequestError as exc:
            raise ChatGPTWebProviderError(
                503,
                "chatgpt_web_bridge_unavailable",
                "The ChatGPT Web bridge is not reachable on localhost",
            ) from exc

        if response.is_error:
            raise _bridge_http_error(response)
        try:
            payload = response.json()
        except ValueError as exc:
            raise ChatGPTWebProviderError(
                502,
                "invalid_chatgpt_web_bridge_response",
                "The ChatGPT Web bridge returned a non-JSON model response",
            ) from exc
        models = payload.get("models") if isinstance(payload, dict) else None
        if not isinstance(models, list):
            raise ChatGPTWebProviderError(
                502,
                "invalid_chatgpt_web_bridge_response",
                "The ChatGPT Web bridge model response is malformed",
            )
        model_ids = [
            item.get("id", "").strip()
            for item in models
            if isinstance(item, dict) and isinstance(item.get("id"), str)
        ]
        accepted = list(dict.fromkeys(filter(accepts_chatgpt_web_model, model_ids)))
        if not accepted:
            raise ChatGPTWebProviderError(
                503,
                "chatgpt_web_model_unavailable",
                "The ChatGPT Web bridge did not advertise its translation model",
            )
        return accepted

    async def translate(
        self,
        segments: Iterable[SourceSegment],
        *,
        source_language: str,
        target_language: str,
        model: str,
        glossary_terms: Iterable[GlossaryTerm] = (),
        content_type: TranslationContentType = TranslationContentType.GENERIC,
        collect_term_candidates: bool = False,
        preceding_context: Iterable[PrecedingContextItem] = (),
        deadline: float | None = None,
    ) -> TranslationResult:
        if not accepts_chatgpt_web_model(model):
            raise ChatGPTWebProviderError(
                422,
                "chatgpt_web_model_unsupported",
                "The selected ChatGPT Web model is not supported",
            )

        glossary = tuple(glossary_terms)
        context_items = tuple(preceding_context)
        budget = CallBudget(
            MAX_CHATGPT_WEB_CALLS_PER_BATCH,
            lambda: ChatGPTWebProviderError(
                502,
                "chatgpt_web_retry_budget_exhausted",
                "ChatGPT Web kept returning unusable output; retry limit reached",
            ),
        )

        async def translate_once(
            segment_list: list[SourceSegment], collect_candidates: bool
        ) -> TranslationResult:
            budget.consume()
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

        return await PartialBatchTranslator(
            translate_once, _SPLIT_POLICY, budget, deadline=deadline
        ).translate(list(segments), collect_term_candidates=collect_term_candidates)

    async def _translate_once(
        self,
        segment_list: list[SourceSegment],
        *,
        source_language: str,
        target_language: str,
        model: str,
        glossary_terms: tuple[GlossaryTerm, ...],
        content_type: TranslationContentType,
        collect_term_candidates: bool,
        preceding_context: tuple[PrecedingContextItem, ...],
    ) -> TranslationResult:
        expected_sources = {segment.id: segment.text for segment in segment_list}
        system_prompt = build_translation_system_prompt(
            content_type,
            glossary_terms,
            collect_term_candidates=collect_term_candidates,
            target_language=target_language,
        )
        prompt_input = build_translation_user_payload(
            source_language=source_language,
            target_language=target_language,
            items=[
                {"id": segment.id, "text": segment.text} for segment in segment_list
            ],
            preceding_context=preceding_context,
        )
        prompt = f"{system_prompt}\n\nInput JSON:\n{prompt_input}"
        request_id = str(uuid4())

        try:
            content = await self._stream_bridge_response(
                request_id=request_id,
                model=model,
                prompt=prompt,
            )
        except asyncio.CancelledError:
            await self._cancel_bridge_request(request_id)
            raise

        try:
            return parse_translation_result(
                content,
                expected_sources,
                collect_term_candidates=collect_term_candidates,
            )
        except LMStudioError as exc:
            raise ChatGPTWebProviderError(
                502,
                "invalid_chatgpt_web_response",
                "ChatGPT Web did not return complete translation JSON",
                raw_content=content,
            ) from exc

    async def _stream_bridge_response(
        self,
        *,
        request_id: str,
        model: str,
        prompt: str,
    ) -> str:
        latest_text = ""
        completed = False
        try:
            async with self._client.stream(
                "POST",
                "v1/translate",
                json={
                    "requestId": request_id,
                    "model": model,
                    "prompt": prompt,
                    "timeoutSeconds": self.settings.chatgpt_web_timeout_seconds,
                },
                headers={"Accept": "text/event-stream"},
                timeout=self.settings.chatgpt_web_timeout_seconds + 5,
            ) as response:
                if response.is_error:
                    await response.aread()
                    raise _bridge_http_error(response)
                async for event, data in _iter_sse(response):
                    if event == "delta" and "append" in data:
                        appended = data["append"]
                        if not isinstance(appended, str):
                            raise ChatGPTWebProviderError(
                                502,
                                "invalid_chatgpt_web_bridge_response",
                                "The ChatGPT Web bridge emitted an invalid text event",
                            )
                        latest_text += appended
                    elif event in {"delta", "complete"}:
                        text = data.get("text")
                        if not isinstance(text, str):
                            raise ChatGPTWebProviderError(
                                502,
                                "invalid_chatgpt_web_bridge_response",
                                "The ChatGPT Web bridge emitted an invalid text event",
                            )
                        latest_text = text
                        if event == "complete":
                            completed = True
                    elif event == "error":
                        raise _bridge_event_error(data)
        except httpx.TimeoutException as exc:
            raise ChatGPTWebProviderError(
                504,
                "chatgpt_web_timeout",
                "ChatGPT Web did not finish the translation before the timeout",
            ) from exc
        except httpx.RequestError as exc:
            raise ChatGPTWebProviderError(
                503,
                "chatgpt_web_bridge_unavailable",
                "The ChatGPT Web bridge connection was interrupted",
            ) from exc

        if not completed or not latest_text.strip():
            raise ChatGPTWebProviderError(
                502,
                "incomplete_chatgpt_web_response",
                "The ChatGPT Web bridge stream ended before completion",
                raw_content=latest_text if latest_text.strip() else None,
            )
        return latest_text

    async def _cancel_bridge_request(self, request_id: str) -> None:
        async def cancel() -> None:
            try:
                await self._client.delete(
                    f"v1/requests/{request_id}",
                    timeout=2,
                )
            except httpx.HTTPError:
                pass

        try:
            await asyncio.shield(cancel())
        except asyncio.CancelledError:
            pass


async def _iter_sse(
    response: httpx.Response,
) -> AsyncIterator[tuple[str, dict[str, Any]]]:
    event = "message"
    data_lines: list[str] = []
    async for line in response.aiter_lines():
        if not line:
            if data_lines:
                yield event, _decode_sse_data("\n".join(data_lines))
            event = "message"
            data_lines.clear()
            continue
        if line.startswith(":"):
            continue
        if line.startswith("event:"):
            event = line[6:].strip() or "message"
        elif line.startswith("data:"):
            data_lines.append(line[5:].lstrip())
    if data_lines:
        yield event, _decode_sse_data("\n".join(data_lines))


def _decode_sse_data(value: str) -> dict[str, Any]:
    try:
        payload = json.loads(value)
    except json.JSONDecodeError as exc:
        raise ChatGPTWebProviderError(
            502,
            "invalid_chatgpt_web_bridge_response",
            "The ChatGPT Web bridge emitted invalid SSE JSON",
        ) from exc
    if not isinstance(payload, dict):
        raise ChatGPTWebProviderError(
            502,
            "invalid_chatgpt_web_bridge_response",
            "The ChatGPT Web bridge emitted an invalid SSE payload",
        )
    return payload


def _bridge_event_error(payload: dict[str, Any]) -> ChatGPTWebProviderError:
    error = payload.get("error")
    if not isinstance(error, dict):
        return ChatGPTWebProviderError(
            502,
            "chatgpt_web_bridge_error",
            "The ChatGPT Web bridge reported an unspecified error",
        )
    status_code = error.get("status")
    code = error.get("code")
    message = error.get("message")
    return ChatGPTWebProviderError(
        status_code
        if isinstance(status_code, int) and 400 <= status_code <= 599
        else 502,
        code if isinstance(code, str) and code else "chatgpt_web_bridge_error",
        message
        if isinstance(message, str) and message
        else "The ChatGPT Web bridge reported an error",
    )


def _bridge_http_error(response: httpx.Response) -> ChatGPTWebProviderError:
    try:
        payload = response.json()
    except ValueError:
        payload = None
    error = payload.get("error") if isinstance(payload, dict) else None
    code = error.get("code") if isinstance(error, dict) else None
    message = error.get("message") if isinstance(error, dict) else None
    status_code = response.status_code if 400 <= response.status_code <= 599 else 502
    return ChatGPTWebProviderError(
        status_code,
        code if isinstance(code, str) and code else "chatgpt_web_bridge_error",
        message
        if isinstance(message, str) and message
        else f"The ChatGPT Web bridge returned HTTP {response.status_code}",
    )
