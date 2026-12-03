from __future__ import annotations

import asyncio
import hmac
import json
import logging
import re
import sqlite3
import time
import unicodedata
from collections import Counter
from collections.abc import AsyncIterator, Awaitable
from contextlib import asynccontextmanager
from typing import TypeVar

import httpx
from fastapi import Depends, FastAPI, Query, Request
from fastapi.exception_handlers import request_validation_exception_handler
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from starlette.middleware.trustedhost import TrustedHostMiddleware
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from . import __version__
from .cache import (
    CacheIdentity,
    CacheWrite,
    TranslationCache,
    build_cache_namespace,
)
from .chatgpt_web_provider import (
    CHATGPT_WEB_MODEL,
    ChatGPTWebProvider,
    ChatGPTWebProviderError,
    accepts_chatgpt_web_model,
)
from .cloud_providers import (
    CloudCallBudget,
    CloudProviderClient,
    CloudProviderError,
    accepts_cloud_model,
    cloud_default_model,
)
from .config import Settings
from .credentials import CredentialStoreError, ProviderCredentialStore
from .glossary import GlossaryStore, GlossaryStoreError, glossary_fingerprint
from .link_boundaries import build_link_repair_plan, link_boundaries_preserved
from .lm_studio import (
    LMStudioClient,
    LMStudioError,
    SegmentFailure,
    SourceSegment,
    TranslationResult,
)
from .models import (
    LANGUAGE_PATTERN,
    ContextResolutionResponse,
    ContextResolveRequest,
    GlossaryTermRequest,
    GlossaryTermResponse,
    GlossaryTermsResponse,
    HealthResponse,
    ModelsResponse,
    ProviderCredentialCatalog,
    ProviderCredentialRequest,
    ProviderCredentialStatus,
    ReadyResponse,
    RetentionPolicy,
    TranslateRequest,
    TranslateResponse,
    TranslationCacheMode,
    TranslationItem,
    TranslationItemError,
    TranslationModel,
    TranslationProvider,
)
from .partial_batch import paid_translations


logger = logging.getLogger(__name__)


class APIError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


class TranslateRequestGuard:
    """Authenticate protected gateway paths before FastAPI parses JSON."""

    def __init__(self, app: ASGIApp, settings: Settings) -> None:
        self.app = app
        self.expected_token = settings.configured_api_token
        self.max_request_bytes = settings.max_request_bytes

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if not (
            scope["type"] == "http"
            and _requires_gateway_guard(
                str(scope.get("method", "")), str(scope.get("path", ""))
            )
        ):
            await self.app(scope, receive, send)
            return

        headers = scope.get("headers", [])
        if self.expected_token is not None and not _has_valid_bearer_token(
            headers, self.expected_token
        ):
            await _send_guard_error(
                send,
                status_code=401,
                code="unauthorized",
                message="A valid bearer token is required",
                authenticate=True,
            )
            return

        content_lengths = [
            value
            for name, value in headers
            if name.lower() == b"content-length"
        ]
        for raw_length in content_lengths:
            try:
                content_length = int(raw_length)
            except ValueError:
                continue
            if content_length > self.max_request_bytes:
                await self._send_too_large(send)
                return

        received_bytes = 0
        buffered_messages: list[Message] = []
        while True:
            message = await receive()
            buffered_messages.append(message)
            if message["type"] == "http.request":
                received_bytes += len(message.get("body", b""))
                if received_bytes > self.max_request_bytes:
                    await self._send_too_large(send)
                    return
                if not message.get("more_body", False):
                    break
            elif message["type"] == "http.disconnect":
                break

        buffered = iter(buffered_messages)

        async def replay_receive() -> Message:
            try:
                return next(buffered)
            except StopIteration:
                return await receive()

        await self.app(scope, replay_receive, send)

    async def _send_too_large(self, send: Send) -> None:
        await _send_guard_error(
            send,
            status_code=413,
            code="request_too_large",
            message=(
                "Request body exceeds MAX_REQUEST_BYTES "
                f"({self.max_request_bytes})"
            ),
        )


def _requires_gateway_guard(method: str, path: str) -> bool:
    return (method == "POST" and path == "/v1/translate") or path.startswith(
        ("/v1/providers/", "/v1/contexts/")
    )


def _has_valid_bearer_token(
    headers: list[tuple[bytes, bytes]], expected_token: str
) -> bool:
    values = [value for name, value in headers if name.lower() == b"authorization"]
    if len(values) != 1:
        return False
    try:
        scheme, token = values[0].decode("latin-1").split(None, 1)
    except ValueError:
        return False
    return scheme.casefold() == "bearer" and _token_matches(token, expected_token)


def _token_matches(provided: str, expected: str) -> bool:
    """Compare as bytes: compare_digest raises TypeError on non-ASCII str.

    Header values arrive latin-1 decoded (ASGI), so encoding back to latin-1
    recovers the raw bytes the client sent.
    """

    try:
        provided_bytes = provided.encode("latin-1")
    except UnicodeEncodeError:
        return False
    return hmac.compare_digest(provided_bytes, expected.encode("utf-8"))


async def _send_guard_error(
    send: Send,
    *,
    status_code: int,
    code: str,
    message: str,
    authenticate: bool = False,
) -> None:
    body = json.dumps(
        {"error": {"code": code, "message": message}},
        separators=(",", ":"),
    ).encode("utf-8")
    headers = [
        (b"content-type", b"application/json"),
        (b"content-length", str(len(body)).encode("ascii")),
    ]
    if authenticate:
        headers.append((b"www-authenticate", b"Bearer"))
    await send(
        {"type": "http.response.start", "status": status_code, "headers": headers}
    )
    await send({"type": "http.response.body", "body": body})


bearer_scheme = HTTPBearer(auto_error=False)

_PROVIDER_CACHE_IDENTITY_PREFIX = "provider:v1:"
_RESERVED_LOCAL_MODEL_PREFIXES = (
    _PROVIDER_CACHE_IDENTITY_PREFIX,
    *(f"{provider.value}:" for provider in TranslationProvider),
)


async def require_api_token(
    request: Request,
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
) -> None:
    expected = request.app.state.settings.configured_api_token
    if expected is None:
        return
    if (
        credentials is None
        or credentials.scheme.lower() != "bearer"
        or not _token_matches(credentials.credentials, expected)
    ):
        raise APIError(401, "unauthorized", "A valid bearer token is required")


async def require_cloud_gateway_token(
    request: Request,
    credentials: HTTPAuthorizationCredentials | None,
) -> None:
    """Cloud credentials are only usable behind an explicitly configured token."""

    expected = request.app.state.settings.configured_api_token
    if expected is None:
        raise APIError(
            503,
            "cloud_gateway_token_not_configured",
            "API_BEARER_TOKEN must be configured before cloud providers can be used",
        )
    if (
        credentials is None
        or credentials.scheme.lower() != "bearer"
        or not _token_matches(credentials.credentials, expected)
    ):
        raise APIError(401, "unauthorized", "A valid bearer token is required")


def _cache_model_identity(provider: TranslationProvider, model: str) -> str:
    """Return an injective, versioned provider/model cache identity."""

    if provider is TranslationProvider.LOCAL_SERVER and not model.startswith(
        _RESERVED_LOCAL_MODEL_PREFIXES
    ):
        return model
    return f"{_PROVIDER_CACHE_IDENTITY_PREFIX}{provider.value}:{model}"


def create_app(
    settings: Settings | None = None,
    *,
    lm_transport: httpx.AsyncBaseTransport | None = None,
    cloud_transport: httpx.AsyncBaseTransport | None = None,
    chatgpt_web_transport: httpx.AsyncBaseTransport | None = None,
) -> FastAPI:
    runtime_settings = settings or Settings()
    cache_namespace = build_cache_namespace(
        _cache_model_identity(
            TranslationProvider.LOCAL_SERVER,
            runtime_settings.translation_model,
        ),
        runtime_settings.prompt_version,
    )
    cache = TranslationCache(
        runtime_settings.sqlite_path,
        retention_days=runtime_settings.cache_retention_days,
    )
    glossary = GlossaryStore(runtime_settings.sqlite_path)
    lm_studio = LMStudioClient(runtime_settings, transport=lm_transport)
    credentials = ProviderCredentialStore(
        runtime_settings.sqlite_path,
        runtime_settings.configured_credential_encryption_key,
    )
    cloud_providers = CloudProviderClient(
        runtime_settings,
        credentials,
        transport=cloud_transport,
    )
    chatgpt_web_provider = ChatGPTWebProvider(
        runtime_settings,
        transport=chatgpt_web_transport,
    )

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        await cache.initialize()
        await glossary.initialize()
        await credentials.initialize()
        application.state.settings = runtime_settings
        application.state.cache = cache
        application.state.glossary = glossary
        application.state.lm_studio = lm_studio
        application.state.credentials = credentials
        application.state.cloud_providers = cloud_providers
        application.state.chatgpt_web_provider = chatgpt_web_provider
        try:
            yield
        finally:
            await chatgpt_web_provider.close()
            await cloud_providers.close()
            await lm_studio.close()

    application = FastAPI(
        title="Local Novel Translation Server",
        version=__version__,
        lifespan=lifespan,
    )
    application.add_middleware(TranslateRequestGuard, settings=runtime_settings)
    application.add_middleware(
        TrustedHostMiddleware, allowed_hosts=runtime_settings.trusted_hosts
    )

    @application.exception_handler(APIError)
    async def handle_api_error(_: Request, error: APIError) -> JSONResponse:
        headers = {"WWW-Authenticate": "Bearer"} if error.status_code == 401 else None
        return JSONResponse(
            status_code=error.status_code,
            headers=headers,
            content={"error": {"code": error.code, "message": error.message}},
        )

    @application.exception_handler(RequestValidationError)
    async def hide_credential_validation_input(
        request: Request, error: RequestValidationError
    ) -> JSONResponse:
        if request.url.path.startswith("/v1/providers/"):
            return JSONResponse(
                status_code=422,
                content={
                    "error": {
                        "code": "invalid_provider_credential",
                        "message": "The provider credential request is invalid",
                    }
                },
            )
        return await request_validation_exception_handler(request, error)

    @application.exception_handler(LMStudioError)
    async def handle_lm_studio_error(
        _: Request, error: LMStudioError
    ) -> JSONResponse:
        return JSONResponse(
            status_code=error.status_code,
            content={"error": {"code": error.code, "message": error.message}},
        )

    @application.exception_handler(CloudProviderError)
    async def handle_cloud_provider_error(
        _: Request, error: CloudProviderError
    ) -> JSONResponse:
        return JSONResponse(
            status_code=error.status_code,
            content={"error": {"code": error.code, "message": error.message}},
        )

    @application.exception_handler(ChatGPTWebProviderError)
    async def handle_chatgpt_web_provider_error(
        _: Request, error: ChatGPTWebProviderError
    ) -> JSONResponse:
        return JSONResponse(
            status_code=error.status_code,
            content={"error": {"code": error.code, "message": error.message}},
        )

    @application.exception_handler(CredentialStoreError)
    async def handle_credential_store_error(
        _: Request, error: CredentialStoreError
    ) -> JSONResponse:
        return JSONResponse(
            status_code=error.status_code,
            content={"error": {"code": error.code, "message": error.message}},
        )

    @application.exception_handler(GlossaryStoreError)
    async def handle_glossary_error(
        _: Request, error: GlossaryStoreError
    ) -> JSONResponse:
        return JSONResponse(
            status_code=error.status_code,
            content={"error": {"code": error.code, "message": error.message}},
        )

    @application.exception_handler(sqlite3.Error)
    async def handle_cache_error(_: Request, __: sqlite3.Error) -> JSONResponse:
        return JSONResponse(
            status_code=503,
            content={
                "error": {
                    "code": "cache_unavailable",
                    "message": "The translation cache is unavailable",
                }
            },
        )

    @application.get("/health", response_model=HealthResponse)
    async def health() -> HealthResponse:
        return HealthResponse(
            status="ok",
            version=__version__,
            model=runtime_settings.translation_model,
            cacheNamespace=cache_namespace,
        )

    @application.get("/ready", response_model=ReadyResponse)
    async def ready(request: Request) -> ReadyResponse:
        await request.app.state.cache.ping()
        advertised_models = await request.app.state.lm_studio.advertised_models()
        model_advertised = any(
            _model_ids_match(runtime_settings.translation_model, advertised_model)
            for advertised_model in advertised_models
        )
        if not model_advertised:
            raise APIError(
                503,
                "model_not_available",
                "The configured translation model is not advertised by LM Studio",
            )
        return ReadyResponse(
            status="ready",
            cache="ready",
            lmStudio="reachable",
            model=runtime_settings.translation_model,
            modelAdvertised=model_advertised,
            cacheNamespace=cache_namespace,
        )

    @application.get("/v1/models", response_model=ModelsResponse)
    async def list_models(
        request: Request,
        provider: TranslationProvider = Query(
            default=TranslationProvider.LOCAL_SERVER,
        ),
        credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    ) -> ModelsResponse:
        if provider is TranslationProvider.LOCAL_SERVER:
            advertised_models = await request.app.state.lm_studio.advertised_models()
            selectable_models = list(
                dict.fromkeys(
                    [runtime_settings.translation_model, *advertised_models]
                )
            )
            default_model = runtime_settings.translation_model
            cache_models = [
                _cache_model_identity(TranslationProvider.LOCAL_SERVER, model)
                for model in selectable_models
            ]
        elif provider is TranslationProvider.CHATGPT_WEB:
            await require_cloud_gateway_token(request, credentials)
            selectable_models = (
                await request.app.state.chatgpt_web_provider.list_models()
            )
            default_model = CHATGPT_WEB_MODEL
            cache_models = [
                _cache_model_identity(provider, model) for model in selectable_models
            ]
        else:
            await require_cloud_gateway_token(request, credentials)
            selectable_models = await request.app.state.cloud_providers.list_models(
                provider
            )
            default_model = cloud_default_model(provider)
            cache_models = [
                _cache_model_identity(provider, model) for model in selectable_models
            ]

        return ModelsResponse(
            defaultModel=default_model,
            models=[
                TranslationModel(
                    id=model,
                    cacheNamespace=build_cache_namespace(
                        cache_model,
                        runtime_settings.prompt_version,
                    ),
                )
                for model, cache_model in zip(selectable_models, cache_models, strict=True)
            ],
        )

    @application.get(
        "/v1/providers",
        response_model=ProviderCredentialCatalog,
    )
    async def list_provider_credentials(
        request: Request,
        credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    ) -> ProviderCredentialCatalog:
        await require_cloud_gateway_token(request, credentials)
        providers = [
            ProviderCredentialStatus(
                provider=provider,
                configured=await request.app.state.credentials.is_configured(provider),
            )
            for provider in TranslationProvider
            if provider.is_cloud
        ]
        return ProviderCredentialCatalog(providers=providers)

    @application.put(
        "/v1/providers/{provider}/credential",
        response_model=ProviderCredentialStatus,
    )
    async def save_provider_credential(
        provider: TranslationProvider,
        payload: ProviderCredentialRequest,
        request: Request,
        credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    ) -> ProviderCredentialStatus:
        await require_cloud_gateway_token(request, credentials)
        await request.app.state.credentials.save(provider, payload.api_key)
        return ProviderCredentialStatus(provider=provider, configured=True)

    @application.post(
        "/v1/contexts/resolve",
        response_model=ContextResolutionResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def resolve_translation_context(
        payload: ContextResolveRequest,
        request: Request,
    ) -> ContextResolutionResponse:
        resolved = await request.app.state.glossary.resolve_context(payload.context)
        return ContextResolutionResponse(
            scopeId=resolved.scope_id,
            contentType=resolved.content_type,
            retention=resolved.retention,
            confidence=resolved.confidence,
            glossaryVersion=resolved.glossary_version,
        )

    @application.get(
        "/v1/contexts/{scope_id}/glossary",
        response_model=GlossaryTermsResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def list_glossary_terms(
        scope_id: str,
        request: Request,
        target_language: str | None = Query(
            default=None,
            alias="targetLanguage",
            min_length=1,
            max_length=64,
            pattern=LANGUAGE_PATTERN,
        ),
    ) -> GlossaryTermsResponse:
        version, terms = await request.app.state.glossary.list_terms(
            scope_id,
            target_language,
        )
        return GlossaryTermsResponse(
            scopeId=scope_id,
            glossaryVersion=version,
            terms=[
                GlossaryTermResponse(
                    id=term.id,
                    sourceTerm=term.source_term,
                    targetTerm=term.target_term,
                    targetLanguage=term.target_language,
                    termType=term.term_type,
                    status=term.status,
                    confidence=term.confidence,
                    occurrenceCount=term.occurrence_count,
                )
                for term in terms
            ],
        )

    @application.put(
        "/v1/contexts/{scope_id}/glossary/terms",
        response_model=GlossaryTermsResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def save_glossary_term(
        scope_id: str,
        payload: GlossaryTermRequest,
        request: Request,
    ) -> GlossaryTermsResponse:
        await request.app.state.glossary.upsert_term(scope_id, payload)
        version, terms = await request.app.state.glossary.list_terms(
            scope_id,
            payload.target_language,
        )
        return GlossaryTermsResponse(
            scopeId=scope_id,
            glossaryVersion=version,
            terms=[
                GlossaryTermResponse(
                    id=term.id,
                    sourceTerm=term.source_term,
                    targetTerm=term.target_term,
                    targetLanguage=term.target_language,
                    termType=term.term_type,
                    status=term.status,
                    confidence=term.confidence,
                    occurrenceCount=term.occurrence_count,
                )
                for term in terms
            ],
        )

    @application.post(
        "/v1/translate",
        response_model=TranslateResponse,
        dependencies=[Depends(require_api_token)],
    )
    async def translate(
        payload: TranslateRequest,
        request: Request,
        credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    ) -> TranslateResponse:
        started = time.monotonic()
        cloud_budget = CloudCallBudget() if payload.provider.is_cloud else None
        try:
            response = await translate_batch(payload, request, credentials, cloud_budget)
        except asyncio.CancelledError:
            _log_translation_cancelled(payload, cloud_budget, started)
            raise
        except Exception as error:
            _log_translation_failure(payload, cloud_budget, started, error)
            raise
        _log_translation_success(payload, response, cloud_budget, started)
        return response

    async def translate_batch(
        payload: TranslateRequest,
        request: Request,
        credentials: HTTPAuthorizationCredentials | None,
        cloud_budget: CloudCallBudget | None,
    ) -> TranslateResponse:
        _validate_runtime_limits(payload, runtime_settings)
        provider = payload.provider
        if provider.uses_gateway:
            await require_cloud_gateway_token(request, credentials)
        if provider is TranslationProvider.LOCAL_SERVER:
            default_model = runtime_settings.translation_model
        elif provider is TranslationProvider.CHATGPT_WEB:
            default_model = CHATGPT_WEB_MODEL
        else:
            default_model = cloud_default_model(provider)
        selected_model = payload.model or default_model
        if provider.is_cloud and not accepts_cloud_model(provider, selected_model):
            raise APIError(
                422,
                "cloud_model_unsupported",
                "The selected model is not suitable for text translation",
            )
        if (
            provider is TranslationProvider.CHATGPT_WEB
            and not accepts_chatgpt_web_model(selected_model)
        ):
            raise APIError(
                422,
                "chatgpt_web_model_unsupported",
                "The selected ChatGPT Web model is not supported",
            )
        cache_model = _cache_model_identity(provider, selected_model)
        request_context = payload.context
        if payload.cache_mode is TranslationCacheMode.EPHEMERAL and request_context:
            request_context = request_context.model_copy(
                update={"retention": RetentionPolicy.SESSION}
            )
        resolved_context, matched_terms = (
            await request.app.state.glossary.resolve_context_and_matching_terms(
                request_context,
                payload.target_language,
                [item.text for item in payload.items],
            )
        )
        selected_cache_namespace = build_cache_namespace(
            cache_model,
            runtime_settings.prompt_version,
            translation_context_key=resolved_context.cache_context_key,
            glossary_version=resolved_context.glossary_version,
        )

        identities = [
            CacheIdentity(
                chapter_key=payload.chapter_key,
                model=cache_model,
                prompt_version=runtime_settings.prompt_version,
                source_language=payload.source_language,
                target_language=payload.target_language,
                source_text=item.text,
                translation_context_key=resolved_context.cache_context_key,
                glossary_fingerprint=glossary_fingerprint(matched_terms, item.text),
            )
            for item in payload.items
        ]
        use_persistent_cache = (
            payload.cache_mode is TranslationCacheMode.PERSISTENT
        )
        loaded_cached_values = (
            await request.app.state.cache.get_many(
                [identity.key for identity in identities]
            )
            if use_persistent_cache
            else {}
        )
        identities_by_key = {identity.key: identity for identity in identities}
        cached_values = {
            cache_key: translated_text
            for cache_key, translated_text in loaded_cached_values.items()
            if link_boundaries_preserved(
                identities_by_key[cache_key].source_text,
                translated_text,
            )
        }

        unique_missing: dict[str, CacheIdentity] = {}
        for identity in identities:
            if identity.key not in cached_values:
                unique_missing.setdefault(identity.key, identity)

        fresh_values: dict[str, str] = {}
        passthrough_writes: list[CacheWrite] = []
        translatable: list[tuple[str, CacheIdentity]] = []
        for index, (cache_key, identity) in enumerate(unique_missing.items()):
            if _is_non_translatable_text(identity.source_text):
                fresh_values[cache_key] = identity.source_text
                passthrough_writes.append(
                    CacheWrite(identity=identity, translated_text=identity.source_text)
                )
            else:
                translatable.append((f"segment-{index}", identity))

        translated_writes: list[CacheWrite] = []
        failed_values: dict[str, SegmentFailure] = {}
        succeeded: list[tuple[str, CacheIdentity]] = []
        term_candidates = []
        candidate_analysis_succeeded = False
        collect_term_candidates = False
        if translatable:
            collect_term_candidates = use_persistent_cache and (
                await request.app.state.glossary.should_collect_candidate_analysis(
                    resolved_context,
                    payload.chapter_key,
                    payload.target_language,
                    [identity.source_text for _, identity in translatable],
                )
            )
            source_segments = [
                SourceSegment(id=segment_id, text=identity.source_text)
                for segment_id, identity in translatable
            ]
            # One wall-clock deadline covers every provider call of this request,
            # link repair included, and stays below the app's call timeout. Each
            # provider enforces it per call, so segments finished before it are
            # kept (and cached) and only unfinished ones fail.
            request_deadline = (
                asyncio.get_running_loop().time()
                + runtime_settings.request_deadline_seconds
            )

            async def translate_segments(
                segments: list[SourceSegment],
                *,
                collect_candidates: bool,
                include_preceding_context: bool = True,
            ) -> TranslationResult:
                context_window = (
                    payload.preceding_context if include_preceding_context else ()
                )
                if provider is TranslationProvider.LOCAL_SERVER:
                    return await _await_or_cancel_on_disconnect(
                        request,
                        request.app.state.lm_studio.translate(
                            segments,
                            source_language=payload.source_language,
                            target_language=payload.target_language,
                            model=selected_model,
                            glossary_terms=matched_terms,
                            content_type=resolved_context.content_type,
                            collect_term_candidates=collect_candidates,
                            preceding_context=context_window,
                            deadline=request_deadline,
                        ),
                    )
                if provider is TranslationProvider.CHATGPT_WEB:
                    return await _await_or_cancel_on_disconnect(
                        request,
                        request.app.state.chatgpt_web_provider.translate(
                            segments,
                            source_language=payload.source_language,
                            target_language=payload.target_language,
                            model=selected_model,
                            glossary_terms=matched_terms,
                            content_type=resolved_context.content_type,
                            collect_term_candidates=collect_candidates,
                            preceding_context=context_window,
                            deadline=request_deadline,
                        ),
                    )
                return await _await_or_cancel_on_disconnect(
                    request,
                    request.app.state.cloud_providers.translate(
                        provider,
                        segments,
                        source_language=payload.source_language,
                        target_language=payload.target_language,
                        model=selected_model,
                        glossary_terms=matched_terms,
                        content_type=resolved_context.content_type,
                        collect_term_candidates=collect_candidates,
                        preceding_context=context_window,
                        budget=cloud_budget,
                        deadline=request_deadline,
                    ),
                )

            async def translate_and_repair(
                segments: list[SourceSegment], collect_candidates: bool
            ) -> tuple[TranslationResult, set[str]]:
                translation_result = await translate_segments(
                    segments, collect_candidates=collect_candidates
                )
                translated_by_id = dict(translation_result.translations)
                failures_by_id = dict(translation_result.failures)
                unpersisted_ids: set[str] = set()
                repair_plans = {}
                repair_segments: list[SourceSegment] = []
                for source_segment in segments:
                    translated_text = translated_by_id.get(source_segment.id)
                    if translated_text is None:
                        continue
                    if link_boundaries_preserved(source_segment.text, translated_text):
                        continue
                    plan = build_link_repair_plan(source_segment.id, source_segment.text)
                    if plan is None or not plan.segments:
                        continue
                    repair_plans[source_segment.id] = plan
                    repair_segments.extend(plan.segments)
                if repair_segments:
                    try:
                        repair_result = await translate_segments(
                            repair_segments,
                            collect_candidates=False,
                            include_preceding_context=False,
                        )
                    except (
                        LMStudioError,
                        CloudProviderError,
                        ChatGPTWebProviderError,
                    ) as exc:
                        logger.warning("Link repair failed: %s", type(exc).__name__)
                        repair_result = TranslationResult(translations={})
                    for source_id, plan in repair_plans.items():
                        if any(
                            segment.id not in repair_result.translations
                            for segment in plan.segments
                        ):
                            # Keep the paid translation despite broken links, but never cache it:
                            # a later request should get a chance to repair the links.
                            unpersisted_ids.add(source_id)
                            continue
                        translated_by_id[source_id] = plan.render(
                            repair_result.translations
                        )
                    translation_result = TranslationResult(
                        translations=translated_by_id,
                        term_candidates=translation_result.term_candidates,
                        failures=failures_by_id,
                    )
                return translation_result, unpersisted_ids

            paid: dict[str, str] = {}
            paid_token = paid_translations.set(paid)
            try:
                translation_result, unpersisted_ids = await translate_and_repair(
                    source_segments, collect_term_candidates
                )
            except BaseException:
                # Cancelled (client disconnect) or failed mid-way: the segments the
                # provider already returned are paid for, so cache the valid ones.
                if use_persistent_cache:
                    await _persist_paid_segments(
                        request.app.state.cache, translatable, paid
                    )
                raise
            finally:
                paid_translations.reset(paid_token)
            translated_by_id = dict(translation_result.translations)
            failures_by_id = dict(translation_result.failures)
            term_candidates = list(translation_result.term_candidates)
            for segment_id, identity in translatable:
                failure = failures_by_id.get(segment_id)
                if failure is not None:
                    failed_values[identity.key] = failure
                    continue
                translated_text = translated_by_id[segment_id]
                fresh_values[identity.key] = translated_text
                if segment_id not in unpersisted_ids:
                    translated_writes.append(
                        CacheWrite(identity=identity, translated_text=translated_text)
                    )
            succeeded = [
                (segment_id, identity)
                for segment_id, identity in translatable
                if segment_id in translated_by_id
            ]

        # Translations are already paid for: cache them before any glossary step,
        # and a failed write must not discard them.
        if use_persistent_cache:
            try:
                await request.app.state.cache.put_many(
                    [*passthrough_writes, *translated_writes]
                )
            except (sqlite3.Error, OSError) as exc:
                _log_post_translation_failure("cache write", exc)
        # A chapter with failed segments is analysed again when they are retried.
        if collect_term_candidates and not failed_values:
            glossary = request.app.state.glossary
            try:
                candidate_analysis_succeeded = (
                    await glossary.record_successful_candidate_analysis(
                        resolved_context,
                        payload.chapter_key,
                        payload.target_language,
                        [identity.source_text for _, identity in translatable],
                    )
                )
            except (sqlite3.Error, OSError, GlossaryStoreError) as exc:
                _log_post_translation_failure("candidate analysis", exc)
        if candidate_analysis_succeeded and term_candidates:
            try:
                await request.app.state.glossary.record_candidates(
                    resolved_context,
                    payload.target_language,
                    term_candidates,
                    [identity.source_text for _, identity in succeeded],
                    [
                        translation_result.translations[segment_id]
                        for segment_id, _ in succeeded
                    ],
                    payload.chapter_key,
                )
            except (sqlite3.Error, OSError, GlossaryStoreError) as exc:
                _log_post_translation_failure("glossary candidate write", exc)

        translations = []
        for item, identity in zip(payload.items, identities, strict=True):
            failure = failed_values.get(identity.key)
            if failure is not None:
                translations.append(
                    TranslationItem(
                        id=item.id,
                        text=None,
                        cached=False,
                        error=TranslationItemError(
                            code=failure.code, message=failure.message
                        ),
                    )
                )
                continue
            was_cached = identity.key in cached_values
            translations.append(
                TranslationItem(
                    id=item.id,
                    text=(
                        cached_values[identity.key]
                        if was_cached
                        else fresh_values[identity.key]
                    ),
                    cached=was_cached,
                )
            )
        return TranslateResponse(
            translations=translations,
            model=selected_model,
            cacheNamespace=selected_cache_namespace,
        )

    return application


_T = TypeVar("_T")


# One line per /v1/translate call. Only counts, codes and identifiers: never
# source text, translations, prompts or credentials.
def _log_translation_success(
    payload: TranslateRequest,
    response: TranslateResponse,
    budget: CloudCallBudget | None,
    started: float,
) -> None:
    failed_codes = Counter(
        item.error.code for item in response.translations if item.error is not None
    )
    logger.info(
        "translate provider=%s model=%r outcome=ok items=%d cached=%d failed=%d "
        "failed_codes=%s calls=%s elapsed_ms=%d",
        payload.provider.value,
        response.model,
        len(response.translations),
        sum(item.cached for item in response.translations),
        sum(failed_codes.values()),
        ",".join(f"{code}:{count}" for code, count in sorted(failed_codes.items()))
        or "-",
        budget.used if budget is not None else "-",
        _elapsed_ms(started),
    )


def _log_translation_failure(
    payload: TranslateRequest,
    budget: CloudCallBudget | None,
    started: float,
    error: Exception,
) -> None:
    logger.warning(
        "translate provider=%s model=%r outcome=error items=%d status=%s code=%s "
        "calls=%s elapsed_ms=%d",
        payload.provider.value,
        payload.model,
        len(payload.items),
        getattr(error, "status_code", 500),
        getattr(error, "code", type(error).__name__),
        budget.used if budget is not None else "-",
        _elapsed_ms(started),
    )


def _log_translation_cancelled(
    payload: TranslateRequest, budget: CloudCallBudget | None, started: float
) -> None:
    logger.info(
        "translate provider=%s model=%r outcome=cancelled items=%d calls=%s "
        "elapsed_ms=%d",
        payload.provider.value,
        payload.model,
        len(payload.items),
        budget.used if budget is not None else "-",
        _elapsed_ms(started),
    )


def _elapsed_ms(started: float) -> int:
    return round((time.monotonic() - started) * 1000)


def _log_post_translation_failure(step: str, error: Exception) -> None:
    # Only the error type: messages may quote novel text or cache keys.
    logger.warning("Translation %s failed: %s", step, type(error).__name__)


async def _await_or_cancel_on_disconnect(
    request: Request,
    operation: Awaitable[_T],
) -> _T:
    task = asyncio.ensure_future(operation)
    try:
        while not task.done():
            done, _ = await asyncio.wait({task}, timeout=0.1)
            if done:
                break
            if await request.is_disconnected():
                task.cancel()
                await asyncio.gather(task, return_exceptions=True)
                raise asyncio.CancelledError
        return await task
    except asyncio.CancelledError:
        if not task.done():
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)
        raise
    finally:
        if not task.done():
            task.cancel()


async def _persist_paid_segments(
    cache: TranslationCache,
    translatable: list[tuple[str, CacheIdentity]],
    paid: dict[str, str],
) -> None:
    """Cache what the provider returned before the request was abandoned.

    Only segments whose links survived are written, like on the normal path; a
    segment with broken links is written only if all its repair parts were paid.
    """
    writes = []
    for segment_id, identity in translatable:
        translated_text = paid.get(segment_id)
        if translated_text is None:
            continue
        if not link_boundaries_preserved(identity.source_text, translated_text):
            plan = build_link_repair_plan(segment_id, identity.source_text)
            if plan is None or not plan.segments or any(
                part.id not in paid for part in plan.segments
            ):
                continue
            translated_text = plan.render(paid)
        writes.append(CacheWrite(identity=identity, translated_text=translated_text))
    if not writes:
        return
    try:
        # Shielded: a second cancellation must not drop the write half-way.
        await asyncio.shield(cache.put_many(writes))
    except (sqlite3.Error, OSError) as exc:
        _log_post_translation_failure("cache write", exc)


def _validate_runtime_limits(payload: TranslateRequest, settings: Settings) -> None:
    if len(payload.items) > settings.max_batch_items:
        raise APIError(
            413,
            "batch_too_large",
            f"items exceeds MAX_BATCH_ITEMS ({settings.max_batch_items})",
        )
    oversized = next(
        (item for item in payload.items if len(item.text) > settings.max_item_chars),
        None,
    )
    if oversized is not None:
        raise APIError(
            413,
            "item_too_large",
            f"item {oversized.id!r} exceeds MAX_ITEM_CHARS "
            f"({settings.max_item_chars})",
        )
    total_chars = sum(len(item.text) for item in payload.items)
    if total_chars > settings.max_batch_chars:
        raise APIError(
            413,
            "batch_text_too_large",
            f"combined text exceeds MAX_BATCH_CHARS ({settings.max_batch_chars})",
        )


_LINK_MARKER_PATTERN = re.compile(r"\[\[NT_LINK_\d+_(?:START|END)\]\]")


def _is_non_translatable_text(text: str) -> bool:
    """Return True when text has no Unicode letters after removing link markers."""

    stripped = _LINK_MARKER_PATTERN.sub("", text)
    return not any(unicodedata.category(ch).startswith("L") for ch in stripped)


def _model_ids_match(configured_model: str, advertised_model: str) -> bool:
    """Require the exact identifier that will be sent to chat completions."""

    return configured_model == advertised_model


app = create_app()
