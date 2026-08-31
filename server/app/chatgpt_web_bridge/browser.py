from __future__ import annotations

import asyncio
import time
from collections.abc import AsyncIterator
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from playwright.async_api import (
    BrowserContext,
    Locator,
    Page,
    Playwright,
    async_playwright,
)
from playwright.async_api import (
    Error as PlaywrightError,
)
from playwright.async_api import (
    TimeoutError as PlaywrightTimeoutError,
)

from .selectors import (
    ALERT_SELECTOR,
    ASSISTANT_TURN_SELECTOR,
    CHATGPT_TEMPORARY_CHAT_URL,
    COMPLETION_ACTION_SELECTOR,
    COMPOSER_SELECTOR,
    LOGIN_REQUIRED_SELECTOR,
    RESPONSE_CONTENT_SELECTOR,
    SEND_BUTTON_SELECTOR,
    STOP_BUTTON_SELECTOR,
    TEMPORARY_CHAT_CONTINUE_SELECTOR,
    TEMPORARY_CHAT_DIALOG_SELECTOR,
    TEMPORARY_CHAT_DIALOG_TEXT_PATTERN,
    VERIFICATION_CHALLENGE_SELECTOR,
)
from .settings import BridgeSettings
from .worker import BridgeWorkerError


AUTHENTICATION_PROBE_TIMEOUT_SECONDS = 12.0


class PlaywrightChatGPTBrowser:
    """All ChatGPT DOM interaction lives here so selector drift has one boundary."""

    def __init__(self, settings: BridgeSettings) -> None:
        self.settings = settings
        self._profile_dir: Path | None = None
        self._playwright: Playwright | None = None
        self._context: BrowserContext | None = None
        self._page: Page | None = None
        self._temporary_chat_ready = False

    async def start(self) -> None:
        if self._context is not None:
            return
        self._profile_dir = self.settings.prepare_profile_dir()
        self._playwright = await async_playwright().start()
        try:
            self._context = await self._playwright.chromium.launch_persistent_context(
                user_data_dir=str(self._profile_dir),
                channel=(
                    None
                    if self.settings.browser_channel == "chromium"
                    else self.settings.browser_channel
                ),
                headless=self.settings.headless,
                args=["--no-first-run", "--no-default-browser-check"],
            )
        except Exception:
            await self._playwright.stop()
            self._playwright = None
            raise
        self._context.set_default_timeout(
            self.settings.navigation_timeout_seconds * 1_000
        )
        self._page = await self._select_page()
        self._temporary_chat_ready = False

    async def close(self) -> None:
        context, playwright = self._context, self._playwright
        self._context = None
        self._playwright = None
        self._page = None
        self._temporary_chat_ready = False
        if context is not None:
            await context.close()
        if playwright is not None:
            await playwright.stop()

    async def wait_for_login(self, timeout_seconds: float) -> None:
        page = self._require_page()
        await self._navigate_to_temporary_chat(page)
        deadline = time.monotonic() + timeout_seconds
        while time.monotonic() < deadline:
            context = self._require_context()
            for candidate in reversed(context.pages):
                composer = candidate.locator(COMPOSER_SELECTOR).last
                if await composer.is_visible() and not await self._login_required(
                    candidate
                ):
                    self._page = candidate
                    self._temporary_chat_ready = self._is_temporary_chat_page(
                        candidate
                    )
                    return
            await asyncio.sleep(0.25)
        raise BridgeWorkerError(
            408,
            "chatgpt_web_login_timeout",
            "ChatGPT login was not completed before the login timeout",
        )

    async def authenticated(self) -> bool:
        page = await self._prepare_temporary_chat()
        await self._raise_page_error(page)
        if await self._login_required(page):
            return False
        try:
            await page.locator(COMPOSER_SELECTOR).last.wait_for(
                state="visible",
                timeout=(
                    min(
                        self.settings.navigation_timeout_seconds,
                        AUTHENTICATION_PROBE_TIMEOUT_SECONDS,
                    )
                    * 1_000
                ),
            )
        except PlaywrightTimeoutError as exc:
            if await self._login_required(page):
                return False
            await self._raise_page_error(page)
            raise BridgeWorkerError(
                503,
                "chatgpt_web_browser_not_ready",
                "ChatGPT Web did not expose a supported prompt composer before the authentication probe timed out",
            ) from exc
        return True

    async def stream_prompt(
        self,
        prompt: str,
        cancel_event: asyncio.Event,
    ) -> AsyncIterator[str]:
        page = await self._prepare_temporary_chat()
        await self._raise_page_error(page)
        if await self._login_required(page):
            raise BridgeWorkerError(
                401,
                "chatgpt_web_authentication_required",
                "Run the ChatGPT Web bridge login command before translating",
            )
        composer = page.locator(COMPOSER_SELECTOR).last
        try:
            await composer.wait_for(
                state="visible",
                timeout=self.settings.navigation_timeout_seconds * 1_000,
            )
        except PlaywrightTimeoutError as exc:
            if await self._login_required(page):
                raise BridgeWorkerError(
                    401,
                    "chatgpt_web_authentication_required",
                    "Run the ChatGPT Web bridge login command before translating",
                ) from exc
            await self._raise_page_error(page)
            raise BridgeWorkerError(
                502,
                "chatgpt_web_ui_changed",
                "ChatGPT did not expose a supported prompt composer",
            ) from exc

        await self._raise_page_error(page)
        baseline = await page.locator(ASSISTANT_TURN_SELECTOR).count()
        await composer.fill(prompt)
        # A temporary chat can only service one translation.  Mark it consumed as
        # soon as the prompt reaches the composer so the next turn gets a clean tab.
        self._temporary_chat_ready = False
        send_button = page.locator(SEND_BUTTON_SELECTOR).last
        if await send_button.is_visible() and await send_button.is_enabled():
            await send_button.click()
        else:
            await composer.press("Enter")

        latest_text = ""
        last_change = time.monotonic()
        completed = False
        try:
            while True:
                if cancel_event.is_set():
                    raise BridgeWorkerError(
                        499,
                        "request_cancelled",
                        "The ChatGPT Web request was cancelled",
                    )
                if page.is_closed():
                    raise BridgeWorkerError(
                        502,
                        "chatgpt_web_page_closed",
                        "The ChatGPT browser page closed during translation",
                    )
                await self._raise_page_error(page)

                turns = page.locator(ASSISTANT_TURN_SELECTOR)
                if await turns.count() <= baseline:
                    await asyncio.sleep(0.1)
                    continue
                response_turn = turns.last
                text = await self._response_text(response_turn)
                if text != latest_text:
                    latest_text = text
                    last_change = time.monotonic()
                    if text:
                        yield text

                running = await page.locator(STOP_BUTTON_SELECTOR).last.is_visible()
                completion_action = response_turn.locator(
                    COMPLETION_ACTION_SELECTOR
                ).last
                completion_visible = await completion_action.is_visible()
                stable = (
                    time.monotonic() - last_change
                    >= self.settings.completion_settle_seconds
                )
                if latest_text and not running and (completion_visible or stable):
                    completed = True
                    return
                await asyncio.sleep(0.1)
        finally:
            if not completed:
                await self.stop()

    async def stop(self) -> None:
        page = self._page
        if page is None or page.is_closed():
            return
        stop_button = page.locator(STOP_BUTTON_SELECTOR).last
        if await stop_button.is_visible():
            await stop_button.press("Enter")

    async def _prepare_temporary_chat(self) -> Page:
        page = self._require_page()
        if self._temporary_chat_ready and self._is_temporary_chat_page(page):
            return page
        self._temporary_chat_ready = False
        await self._navigate_to_temporary_chat(page)
        await self._dismiss_temporary_chat_onboarding(page)
        self._temporary_chat_ready = self._is_temporary_chat_page(page)
        return page

    @staticmethod
    def _is_temporary_chat_page(page: Page) -> bool:
        url = urlparse(page.url)
        return (
            url.scheme == "https"
            and url.netloc == "chatgpt.com"
            and "true" in parse_qs(url.query).get("temporary-chat", ())
        )

    async def _navigate_to_temporary_chat(self, page: Page) -> None:
        try:
            await page.goto(
                CHATGPT_TEMPORARY_CHAT_URL,
                wait_until="domcontentloaded",
                timeout=self.settings.navigation_timeout_seconds * 1_000,
            )
        except PlaywrightTimeoutError as exc:
            raise BridgeWorkerError(
                504,
                "chatgpt_web_navigation_timeout",
                "ChatGPT Web did not load before the browser navigation timeout",
            ) from exc
        except PlaywrightError as exc:
            if page.is_closed():
                raise BridgeWorkerError(
                    503,
                    "chatgpt_web_browser_unavailable",
                    "The ChatGPT browser page is unavailable",
                ) from exc
            raise BridgeWorkerError(
                502,
                "chatgpt_web_navigation_failed",
                "ChatGPT Web navigation failed",
            ) from exc

    @staticmethod
    async def _login_required(page: Page) -> bool:
        if "/auth/" in page.url or "auth.openai.com" in page.url:
            return True
        return await page.locator(LOGIN_REQUIRED_SELECTOR).last.is_visible()

    async def _dismiss_temporary_chat_onboarding(self, page: Page) -> None:
        dialog = (
            page.locator(TEMPORARY_CHAT_DIALOG_SELECTOR)
            .filter(has_text=TEMPORARY_CHAT_DIALOG_TEXT_PATTERN)
            .last
        )
        if not await dialog.is_visible():
            return
        continue_button = dialog.locator(TEMPORARY_CHAT_CONTINUE_SELECTOR).last
        if not await continue_button.is_visible():
            raise BridgeWorkerError(
                502,
                "chatgpt_web_ui_changed",
                "The Temporary Chat dialog has no supported Continue action",
            )
        await continue_button.click()
        await dialog.wait_for(state="hidden", timeout=10_000)

    async def _raise_page_error(self, page: Page) -> None:
        url = urlparse(page.url)
        verification_required = "__cf_chl_rt_tk" in parse_qs(url.query)
        if not verification_required:
            verification = page.locator(VERIFICATION_CHALLENGE_SELECTOR).last
            verification_required = await verification.is_visible()
        if verification_required:
            raise BridgeWorkerError(
                503,
                "chatgpt_web_browser_verification_required",
                "ChatGPT Web requires interactive browser verification; restart the bridge with CHATGPT_WEB_HEADLESS=false and complete the verification",
            )
        alerts = page.locator(ALERT_SELECTOR)
        texts: list[str] = []
        for index in range(await alerts.count()):
            alert = alerts.nth(index)
            if await alert.is_visible():
                texts.append((await alert.inner_text()).strip())
        message = "\n".join(filter(None, texts))
        normalized = message.lower()
        if "session has expired" in normalized or "工作階段已過期" in message:
            raise BridgeWorkerError(
                401,
                "chatgpt_web_session_expired",
                "The ChatGPT browser session has expired; run the bridge login command again",
            )
        if (
            "too many requests" in normalized
            or "太多要求" in message
            or "太多请求" in message
        ):
            raise BridgeWorkerError(
                429,
                "chatgpt_web_rate_limited",
                "ChatGPT Web is rate limited; retry later",
            )
        if "something went wrong" in normalized:
            raise BridgeWorkerError(
                502,
                "chatgpt_web_upstream_error",
                "ChatGPT Web ended the translation with an upstream error",
            )

    @staticmethod
    async def _response_text(response_turn: Locator) -> str:
        contents = response_turn.locator(RESPONSE_CONTENT_SELECTOR)
        for index in range((await contents.count()) - 1, -1, -1):
            candidate = contents.nth(index)
            text = (await candidate.inner_text()).strip()
            if text:
                return text
        return (await response_turn.inner_text()).strip()

    async def _select_page(self) -> Page:
        context = self._require_context()
        for page in reversed(context.pages):
            if "chatgpt.com" in page.url:
                return page
        return context.pages[0] if context.pages else await context.new_page()

    def _require_context(self) -> BrowserContext:
        if self._context is None:
            raise RuntimeError("ChatGPT browser automation has not started")
        return self._context

    def _require_page(self) -> Page:
        if self._page is None or self._page.is_closed():
            raise BridgeWorkerError(
                503,
                "chatgpt_web_browser_unavailable",
                "The ChatGPT browser page is unavailable",
            )
        return self._page
