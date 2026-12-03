from __future__ import annotations

import asyncio
from collections.abc import AsyncIterator
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.chatgpt_web_bridge import BridgeSettings, create_bridge_app
from app.chatgpt_web_bridge.settings import default_profile_dir
from app.chatgpt_web_bridge.worker import BridgeWorkerError, ChatGPTWebBridgeWorker

SECRET = "bridge-secret"
AUTH = {"X-Bridge-Secret": SECRET}


class FakeBridgeWorker:
    def __init__(self, *, authenticated: bool = True) -> None:
        self.started = False
        self.closed = False
        self.cancelled: list[str] = []
        self.is_authenticated = authenticated

    async def start(self) -> None:
        self.started = True

    async def close(self) -> None:
        self.closed = True

    async def authenticated(self) -> bool:
        return self.is_authenticated

    async def stream(
        self,
        request_id: str,
        prompt: str,
        timeout_seconds: float,
    ) -> AsyncIterator[str]:
        assert request_id == "request-1"
        assert prompt == "translate this"
        assert timeout_seconds == 30
        yield "partial"
        yield "complete"

    async def cancel(self, request_id: str) -> bool:
        self.cancelled.append(request_id)
        return True


def test_bridge_streams_text_and_exposes_cancel(tmp_path: Path) -> None:
    worker = FakeBridgeWorker()
    settings = BridgeSettings(profile_dir=tmp_path / "profile", secret=SECRET)
    app = create_bridge_app(settings, worker=worker)

    with TestClient(app, base_url="http://127.0.0.1", headers=AUTH) as client:
        models = client.get("/v1/models")
        response = client.post(
            "/v1/translate",
            json={
                "requestId": "request-1",
                "model": "chatgpt-web",
                "prompt": "translate this",
                "timeoutSeconds": 30,
            },
        )
        cancelled = client.delete("/v1/requests/request-1")

    assert models.json() == {"models": [{"id": "chatgpt-web"}]}
    assert 'event: delta\ndata: {"append":"partial"}' in response.text
    assert 'event: complete\ndata: {"text":"complete"}' in response.text
    assert cancelled.json() == {"cancelled": True}
    assert worker.cancelled == ["request-1"]
    assert worker.started is True
    assert worker.closed is True


def test_bridge_defaults_to_loopback_and_external_persistent_profile(
    tmp_path: Path,
) -> None:
    env = {"LOCALAPPDATA": str(tmp_path / "local-app-data")}
    settings = BridgeSettings.from_environment(env)

    assert settings.host == "127.0.0.1"
    assert settings.profile_dir == default_profile_dir(env)
    assert settings.profile_dir.name == "chatgpt-web-profile"
    assert settings.browser_channel == "chrome"


def test_bridge_loads_headless_setting_from_dotenv(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    (tmp_path / ".env").write_text("CHATGPT_WEB_HEADLESS=true\n", encoding="utf-8")
    monkeypatch.chdir(tmp_path)
    monkeypatch.delenv("CHATGPT_WEB_HEADLESS", raising=False)

    assert BridgeSettings.from_environment().headless is True

    monkeypatch.setenv("CHATGPT_WEB_HEADLESS", "false")

    assert BridgeSettings.from_environment().headless is False


def test_bridge_rejects_an_unsupported_browser_channel(tmp_path: Path) -> None:
    settings = BridgeSettings(
        profile_dir=tmp_path / "profile",
        browser_channel="firefox",
    )

    with pytest.raises(ValueError, match="CHATGPT_WEB_BROWSER_CHANNEL"):
        settings.validate()


@pytest.mark.parametrize(
    "name",
    (
        "CHATGPT_WEB_NAVIGATION_TIMEOUT_SECONDS",
        "CHATGPT_WEB_COMPLETION_SETTLE_SECONDS",
    ),
)
@pytest.mark.parametrize("value", ("nan", "inf"))
def test_bridge_rejects_non_finite_timeout_settings(name: str, value: str) -> None:
    with pytest.raises(ValueError, match=name):
        BridgeSettings.from_environment({name: value})


def test_bridge_rejects_a_non_loopback_listener(tmp_path: Path) -> None:
    settings = BridgeSettings(
        host="0.0.0.0",
        profile_dir=tmp_path / "profile",
        secret=SECRET,
    )

    with pytest.raises(ValueError, match="127.0.0.1"):
        create_bridge_app(settings, worker=FakeBridgeWorker())


def test_bridge_rejects_a_profile_inside_the_repository(tmp_path: Path) -> None:
    repository = tmp_path / "repository"
    (repository / ".git").mkdir(parents=True)
    outside = tmp_path / "outside"
    outside.mkdir()
    settings = BridgeSettings(profile_dir=repository / "chatgpt-web-profile")

    with pytest.raises(ValueError, match="outside the Git repository"):
        settings.prepare_profile_dir(cwd=outside)


def test_bridge_model_catalog_requires_a_persisted_login(tmp_path: Path) -> None:
    app = create_bridge_app(
        BridgeSettings(profile_dir=tmp_path / "profile", secret=SECRET),
        worker=FakeBridgeWorker(authenticated=False),
    )

    with TestClient(app, base_url="http://127.0.0.1", headers=AUTH) as client:
        response = client.get("/v1/models")

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "chatgpt_web_authentication_required"


def test_browser_authentication_probe_waits_for_headless_bootstrap(
    tmp_path: Path,
) -> None:
    pytest.importorskip("playwright.async_api")
    from app.chatgpt_web_bridge.browser import (
        AUTHENTICATION_PROBE_TIMEOUT_SECONDS,
        PlaywrightChatGPTBrowser,
    )

    class Composer:
        last: Composer

        def __init__(self) -> None:
            self.last = self
            self.wait_timeout: float | None = None

        async def wait_for(self, *, state: str, timeout: float) -> None:
            assert state == "visible"
            self.wait_timeout = timeout

    class Page:
        def __init__(self) -> None:
            self.composer = Composer()

        def locator(self, _: str) -> Composer:
            return self.composer

    async def scenario() -> None:
        browser = PlaywrightChatGPTBrowser(
            BridgeSettings(
                profile_dir=tmp_path / "profile",
                navigation_timeout_seconds=30,
            )
        )
        page = Page()

        async def prepare() -> Page:
            return page

        async def login_required(_: Page) -> bool:
            return False

        async def no_page_error(_: Page) -> None:
            return None

        browser._prepare_temporary_chat = prepare  # type: ignore[method-assign]
        browser._login_required = login_required  # type: ignore[method-assign]
        browser._raise_page_error = no_page_error  # type: ignore[method-assign]

        assert await browser.authenticated() is True
        assert page.composer.wait_timeout == AUTHENTICATION_PROBE_TIMEOUT_SECONDS * 1_000

    asyncio.run(scenario())


def test_browser_reports_interactive_verification_before_authentication_probe(
    tmp_path: Path,
) -> None:
    pytest.importorskip("playwright.async_api")
    from app.chatgpt_web_bridge.browser import PlaywrightChatGPTBrowser

    class Page:
        url = (
            "https://chatgpt.com/?temporary-chat=true"
            "&__cf_chl_rt_tk=VERIFICATION_TOKEN"
        )

        def locator(self, _: str) -> None:
            raise AssertionError("verification URL should fail before querying the DOM")

    async def scenario() -> None:
        browser = PlaywrightChatGPTBrowser(
            BridgeSettings(profile_dir=tmp_path / "profile", headless=True)
        )
        page = Page()

        async def prepare() -> Page:
            return page

        browser._prepare_temporary_chat = prepare  # type: ignore[method-assign]

        with pytest.raises(BridgeWorkerError) as raised:
            await browser.authenticated()

        assert raised.value.status_code == 503
        assert raised.value.code == "chatgpt_web_browser_verification_required"

    asyncio.run(scenario())


def test_browser_authentication_probe_does_not_report_missing_composer_as_login(
    tmp_path: Path,
) -> None:
    pytest.importorskip("playwright.async_api")
    from playwright.async_api import TimeoutError as PlaywrightTimeoutError

    from app.chatgpt_web_bridge.browser import PlaywrightChatGPTBrowser

    class Composer:
        last: Composer

        def __init__(self) -> None:
            self.last = self

        async def wait_for(self, *, state: str, timeout: float) -> None:
            del state, timeout
            raise PlaywrightTimeoutError("composer did not appear")

    class Page:
        def __init__(self) -> None:
            self.composer = Composer()

        def locator(self, _: str) -> Composer:
            return self.composer

    async def scenario() -> None:
        browser = PlaywrightChatGPTBrowser(
            BridgeSettings(profile_dir=tmp_path / "profile")
        )
        page = Page()

        async def prepare() -> Page:
            return page

        async def login_required(_: Page) -> bool:
            return False

        async def no_page_error(_: Page) -> None:
            return None

        browser._prepare_temporary_chat = prepare  # type: ignore[method-assign]
        browser._login_required = login_required  # type: ignore[method-assign]
        browser._raise_page_error = no_page_error  # type: ignore[method-assign]

        with pytest.raises(BridgeWorkerError) as raised:
            await browser.authenticated()

        assert raised.value.status_code == 503
        assert raised.value.code == "chatgpt_web_browser_not_ready"

    asyncio.run(scenario())


def test_browser_reuses_a_prepared_temporary_chat(tmp_path: Path) -> None:
    pytest.importorskip("playwright.async_api")
    from app.chatgpt_web_bridge.browser import PlaywrightChatGPTBrowser
    from app.chatgpt_web_bridge.selectors import CHATGPT_TEMPORARY_CHAT_URL

    class FakePage:
        def __init__(self) -> None:
            self.url = CHATGPT_TEMPORARY_CHAT_URL

        def is_closed(self) -> bool:
            return False

    async def scenario() -> None:
        browser = PlaywrightChatGPTBrowser(
            BridgeSettings(profile_dir=tmp_path / "profile")
        )
        page = FakePage()
        browser._page = page  # type: ignore[assignment]
        navigation_count = 0

        async def navigate(candidate: FakePage) -> None:
            nonlocal navigation_count
            navigation_count += 1
            candidate.url = CHATGPT_TEMPORARY_CHAT_URL

        async def dismiss(_: FakePage) -> None:
            return None

        browser._navigate_to_temporary_chat = navigate  # type: ignore[method-assign]
        browser._dismiss_temporary_chat_onboarding = dismiss  # type: ignore[method-assign]

        await browser._prepare_temporary_chat()
        await browser._prepare_temporary_chat()

        assert navigation_count == 1

        browser._temporary_chat_ready = False
        await browser._prepare_temporary_chat()

        assert navigation_count == 2

    asyncio.run(scenario())


def test_worker_cancel_stops_an_active_browser_turn() -> None:
    async def scenario() -> None:
        started = asyncio.Event()

        class FakeAutomation:
            def __init__(self) -> None:
                self.stop_count = 0

            async def start(self) -> None:
                return None

            async def close(self) -> None:
                return None

            async def authenticated(self) -> bool:
                return True

            async def stream_prompt(
                self,
                prompt: str,
                cancel_event: asyncio.Event,
            ) -> AsyncIterator[str]:
                assert prompt == "prompt"
                started.set()
                yield "partial"
                while not cancel_event.is_set():
                    await asyncio.sleep(0.01)

            async def stop(self) -> None:
                self.stop_count += 1

        automation = FakeAutomation()
        worker = ChatGPTWebBridgeWorker(automation)

        async def consume() -> list[str]:
            return [text async for text in worker.stream("request-1", "prompt", 10)]

        task = asyncio.create_task(consume())
        await asyncio.wait_for(started.wait(), timeout=1)
        assert await worker.cancel("request-1") is True
        with pytest.raises(BridgeWorkerError) as raised:
            await task

        assert raised.value.code == "request_cancelled"
        assert automation.stop_count == 1

    asyncio.run(scenario())


def test_worker_authentication_probe_does_not_wait_for_active_turn() -> None:
    async def scenario() -> None:
        started = asyncio.Event()
        release = asyncio.Event()

        class BlockingAutomation:
            async def start(self) -> None:
                return None

            async def close(self) -> None:
                return None

            async def authenticated(self) -> bool:
                return True

            async def stream_prompt(
                self,
                prompt: str,
                cancel_event: asyncio.Event,
            ) -> AsyncIterator[str]:
                started.set()
                await release.wait()
                yield prompt

            async def stop(self) -> None:
                release.set()

        worker = ChatGPTWebBridgeWorker(BlockingAutomation())

        async def consume() -> list[str]:
            return [text async for text in worker.stream("request-1", "prompt", 10)]

        task = asyncio.create_task(consume())
        await asyncio.wait_for(started.wait(), timeout=1)

        assert await asyncio.wait_for(worker.authenticated(), timeout=0.1) is True

        release.set()
        assert await task == ["prompt"]

    asyncio.run(scenario())


def test_worker_timeout_stops_the_browser_turn() -> None:
    async def scenario() -> None:
        class BlockingAutomation:
            def __init__(self) -> None:
                self.stop_count = 0

            async def start(self) -> None:
                return None

            async def close(self) -> None:
                return None

            async def authenticated(self) -> bool:
                return True

            async def stream_prompt(
                self,
                prompt: str,
                cancel_event: asyncio.Event,
            ) -> AsyncIterator[str]:
                await asyncio.Event().wait()
                yield prompt

            async def stop(self) -> None:
                self.stop_count += 1

        automation = BlockingAutomation()
        worker = ChatGPTWebBridgeWorker(automation)

        with pytest.raises(BridgeWorkerError) as raised:
            await anext(worker.stream("request-1", "prompt", 0.01))

        assert raised.value.code == "chatgpt_web_timeout"
        assert automation.stop_count == 1

    asyncio.run(scenario())


def translate_body() -> dict[str, object]:
    return {
        "requestId": "request-1",
        "model": "chatgpt-web",
        "prompt": "translate this",
        "timeoutSeconds": 30,
    }


@pytest.mark.parametrize("host", ["evil.example", "evil.example:8765", "0.0.0.0"])
def test_bridge_rejects_a_rebinding_host_header(tmp_path: Path, host: str) -> None:
    app = create_bridge_app(
        BridgeSettings(profile_dir=tmp_path / "profile", secret=SECRET),
        worker=FakeBridgeWorker(),
    )

    with TestClient(app, base_url="http://127.0.0.1", headers=AUTH) as client:
        rejected = client.post(
            "/v1/translate", json=translate_body(), headers={"Host": host}
        )
        allowed = client.get("/health", headers={"Host": "localhost:8765"})

    assert rejected.status_code == 400
    assert allowed.status_code == 200


def test_bridge_secret_is_required_on_api_routes(
    tmp_path: Path,
) -> None:
    worker = FakeBridgeWorker()
    app = create_bridge_app(
        BridgeSettings(profile_dir=tmp_path / "profile", secret=SECRET),
        worker=worker,
    )

    with TestClient(app, base_url="http://127.0.0.1") as client:
        missing = client.post("/v1/translate", json=translate_body())
        wrong = client.get("/v1/models", headers={"X-Bridge-Secret": "nope"})
        wrong_cancel = client.delete(
            "/v1/requests/request-1", headers={"X-Bridge-Secret": "nope"}
        )
        health = client.get("/health")
        ok = client.post(
            "/v1/translate",
            json=translate_body(),
            headers={"X-Bridge-Secret": "bridge-secret"},
        )

    assert missing.status_code == 401
    assert missing.json()["error"]["code"] == "chatgpt_web_bridge_unauthorized"
    assert wrong.status_code == 401
    assert wrong_cancel.status_code == 401
    assert worker.cancelled == []
    assert health.status_code == 200
    assert ok.status_code == 200
    assert "event: complete" in ok.text


def test_bridge_loads_secret_from_environment(tmp_path: Path) -> None:
    settings = BridgeSettings.from_environment(
        {
            "CHATGPT_WEB_PROFILE_DIR": str(tmp_path / "profile"),
            "CHATGPT_WEB_BRIDGE_SECRET": "  bridge-secret  ",
        }
    )
    blank = BridgeSettings.from_environment(
        {
            "CHATGPT_WEB_PROFILE_DIR": str(tmp_path / "profile"),
            "CHATGPT_WEB_BRIDGE_SECRET": "  ",
        }
    )

    assert settings.secret == "bridge-secret"
    assert "bridge-secret" not in repr(settings)
    assert blank.secret is None


class GrowingTextWorker(FakeBridgeWorker):
    async def stream(
        self,
        request_id: str,
        prompt: str,
        timeout_seconds: float,
    ) -> AsyncIterator[str]:
        yield "par"
        yield "partial"
        yield "Partial!"  # a re-render that is not a prefix extension


def test_bridge_deltas_carry_only_new_text(tmp_path: Path) -> None:
    app = create_bridge_app(
        BridgeSettings(profile_dir=tmp_path / "profile", secret=SECRET),
        worker=GrowingTextWorker(),
    )

    with TestClient(app, base_url="http://127.0.0.1", headers=AUTH) as client:
        response = client.post(
            "/v1/translate",
            json={"requestId": "request-1", "model": "chatgpt-web", "prompt": "p"},
        )

    assert response.text.split("\n\n")[:4] == [
        'event: delta\ndata: {"append":"par"}',
        'event: delta\ndata: {"append":"tial"}',
        'event: delta\ndata: {"text":"Partial!"}',
        'event: complete\ndata: {"text":"Partial!"}',
    ]


def test_bridge_refuses_to_start_without_a_secret(tmp_path: Path) -> None:
    with pytest.raises(ValueError, match="CHATGPT_WEB_BRIDGE_SECRET"):
        create_bridge_app(
            BridgeSettings(profile_dir=tmp_path / "profile"), worker=FakeBridgeWorker()
        )
