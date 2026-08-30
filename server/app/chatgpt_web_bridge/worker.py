from __future__ import annotations

import asyncio
from collections.abc import AsyncIterator
from typing import Protocol


class BridgeWorkerError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


class BrowserAutomation(Protocol):
    async def start(self) -> None: ...

    async def close(self) -> None: ...

    async def authenticated(self) -> bool: ...

    def stream_prompt(
        self,
        prompt: str,
        cancel_event: asyncio.Event,
    ) -> AsyncIterator[str]: ...

    async def stop(self) -> None: ...


class ChatGPTWebBridgeWorker:
    """Serializes browser turns while keeping queued requests cancellable."""

    def __init__(self, automation: BrowserAutomation) -> None:
        self._automation = automation
        self._turn_lock = asyncio.Lock()
        self._requests: dict[str, asyncio.Event] = {}
        self._active_request_id: str | None = None

    async def start(self) -> None:
        await self._automation.start()

    async def close(self) -> None:
        for cancel_event in self._requests.values():
            cancel_event.set()
        await self._automation.stop()
        await self._automation.close()

    async def authenticated(self) -> bool:
        # Do not queue health/model probes behind a potentially long browser turn.
        # An active turn is already using the authenticated browser session, and
        # touching the same page concurrently would be unsafe.
        if self._active_request_id is not None:
            return True
        async with self._turn_lock:
            return await self._automation.authenticated()

    async def stream(
        self,
        request_id: str,
        prompt: str,
        timeout_seconds: float,
    ) -> AsyncIterator[str]:
        if request_id in self._requests:
            raise BridgeWorkerError(
                409,
                "duplicate_request_id",
                "The bridge request id is already active",
            )
        cancel_event = asyncio.Event()
        self._requests[request_id] = cancel_event
        completed = False
        try:
            async with self._turn_lock:
                if cancel_event.is_set():
                    raise BridgeWorkerError(
                        499,
                        "request_cancelled",
                        "The bridge request was cancelled",
                    )
                self._active_request_id = request_id
                try:
                    async with asyncio.timeout(timeout_seconds):
                        async for text in self._automation.stream_prompt(
                            prompt, cancel_event
                        ):
                            if cancel_event.is_set():
                                raise BridgeWorkerError(
                                    499,
                                    "request_cancelled",
                                    "The bridge request was cancelled",
                                )
                            yield text
                    if cancel_event.is_set():
                        raise BridgeWorkerError(
                            499,
                            "request_cancelled",
                            "The bridge request was cancelled",
                        )
                    completed = True
                except TimeoutError as exc:
                    raise BridgeWorkerError(
                        504,
                        "chatgpt_web_timeout",
                        "ChatGPT Web did not finish before the bridge timeout",
                    ) from exc
                finally:
                    if not completed:
                        cancellation_already_requested = cancel_event.is_set()
                        cancel_event.set()
                        if not cancellation_already_requested:
                            await self._automation.stop()
                    self._active_request_id = None
        finally:
            self._requests.pop(request_id, None)

    async def cancel(self, request_id: str) -> bool:
        cancel_event = self._requests.get(request_id)
        if cancel_event is None:
            return False
        cancel_event.set()
        if self._active_request_id == request_id:
            await self._automation.stop()
        return True
