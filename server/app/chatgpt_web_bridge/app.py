from __future__ import annotations

import asyncio
import hmac
import json
import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Protocol

from fastapi import Depends, FastAPI, Request
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field
from starlette.middleware.trustedhost import TrustedHostMiddleware

from ..chatgpt_web_provider import CHATGPT_WEB_MODEL
from .settings import BridgeSettings
from .worker import BridgeWorkerError, ChatGPTWebBridgeWorker

logger = logging.getLogger(__name__)


class BridgeWorker(Protocol):
    async def start(self) -> None: ...

    async def close(self) -> None: ...

    async def authenticated(self) -> bool: ...

    def stream(
        self,
        request_id: str,
        prompt: str,
        timeout_seconds: float,
    ) -> AsyncIterator[str]: ...

    async def cancel(self, request_id: str) -> bool: ...


class BridgeTranslateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    request_id: str = Field(
        alias="requestId",
        min_length=1,
        max_length=64,
        pattern=r"^[A-Za-z0-9._:-]+$",
    )
    model: str = Field(min_length=1, max_length=64)
    prompt: str = Field(min_length=1, max_length=200_000)
    timeout_seconds: float = Field(
        alias="timeoutSeconds",
        default=180.0,
        gt=0,
        le=600,
    )


def create_bridge_app(
    settings: BridgeSettings | None = None,
    *,
    worker: BridgeWorker | None = None,
) -> FastAPI:
    runtime_settings = settings or BridgeSettings.from_environment()
    runtime_settings.validate()
    runtime_worker: BridgeWorker
    if worker is None:
        from .browser import PlaywrightChatGPTBrowser

        runtime_worker = ChatGPTWebBridgeWorker(
            PlaywrightChatGPTBrowser(runtime_settings)
        )
    else:
        runtime_worker = worker

    @asynccontextmanager
    async def lifespan(_: FastAPI) -> AsyncIterator[None]:
        await runtime_worker.start()
        try:
            yield
        finally:
            await runtime_worker.close()

    if runtime_settings.secret is None:
        logger.warning(
            "CHATGPT_WEB_BRIDGE_SECRET is not set; the bridge relies on the "
            "loopback Host check only"
        )

    async def require_secret(request: Request) -> None:
        expected = runtime_settings.secret
        if expected is None:
            return
        provided = request.headers.get("X-Bridge-Secret", "")
        if not hmac.compare_digest(provided.encode(), expected.encode()):
            raise BridgeWorkerError(
                401,
                "chatgpt_web_bridge_unauthorized",
                "A valid X-Bridge-Secret header is required",
            )

    app = FastAPI(
        title="Novel Translator ChatGPT Web Bridge",
        version="1",
        lifespan=lifespan,
    )
    # Blocks DNS rebinding: browsers send the attacker's hostname as Host.
    app.add_middleware(TrustedHostMiddleware, allowed_hosts=["127.0.0.1", "localhost"])
    protected = [Depends(require_secret)]

    @app.exception_handler(BridgeWorkerError)
    async def handle_worker_error(_: Request, error: BridgeWorkerError) -> JSONResponse:
        return JSONResponse(
            status_code=error.status_code,
            content={"error": {"code": error.code, "message": error.message}},
        )

    @app.get("/health")
    async def health() -> dict[str, object]:
        return {
            "status": "ok",
            "authenticated": await runtime_worker.authenticated(),
            "host": runtime_settings.host,
        }

    @app.get("/v1/models", dependencies=protected)
    async def models() -> dict[str, object]:
        if not await runtime_worker.authenticated():
            raise BridgeWorkerError(
                401,
                "chatgpt_web_authentication_required",
                "Run the ChatGPT Web bridge login command before translating",
            )
        return {"models": [{"id": CHATGPT_WEB_MODEL}]}

    @app.post("/v1/translate", dependencies=protected)
    async def translate(payload: BridgeTranslateRequest) -> StreamingResponse:
        if payload.model != CHATGPT_WEB_MODEL:
            raise BridgeWorkerError(
                422,
                "chatgpt_web_model_unsupported",
                "The requested bridge model is not supported",
            )

        async def events() -> AsyncIterator[str]:
            latest = ""
            try:
                async for text in runtime_worker.stream(
                    payload.request_id,
                    payload.prompt,
                    payload.timeout_seconds,
                ):
                    latest = text
                    yield _sse("delta", {"text": text})
                yield _sse("complete", {"text": latest})
            except asyncio.CancelledError:
                await runtime_worker.cancel(payload.request_id)
                raise
            except BridgeWorkerError as error:
                yield _sse(
                    "error",
                    {
                        "error": {
                            "status": error.status_code,
                            "code": error.code,
                            "message": error.message,
                        }
                    },
                )
            except Exception as error:  # noqa: BLE001 - bridge error boundary
                logger.error(
                    "ChatGPT Web bridge worker failed (%s)",
                    type(error).__name__,
                )
                yield _sse(
                    "error",
                    {
                        "error": {
                            "status": 500,
                            "code": "chatgpt_web_bridge_internal_error",
                            "message": "The ChatGPT Web bridge worker failed",
                        }
                    },
                )

        return StreamingResponse(
            events(),
            media_type="text/event-stream",
            headers={
                "Cache-Control": "no-cache, no-transform",
                "X-Accel-Buffering": "no",
            },
        )

    @app.delete("/v1/requests/{request_id}", dependencies=protected)
    async def cancel(request_id: str) -> dict[str, object]:
        return {"cancelled": await runtime_worker.cancel(request_id)}

    return app


def _sse(event: str, payload: dict[str, object]) -> str:
    data = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    return f"event: {event}\ndata: {data}\n\n"
