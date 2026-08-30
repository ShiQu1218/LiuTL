from __future__ import annotations

import argparse
import asyncio
from pathlib import Path

import uvicorn

from .app import create_bridge_app
from .browser import PlaywrightChatGPTBrowser
from .settings import BridgeSettings


def main() -> None:
    parser = argparse.ArgumentParser(description="Local ChatGPT Web browser bridge")
    parser.add_argument("command", choices=("login", "serve"))
    parser.add_argument("--port", type=int)
    parser.add_argument("--profile-dir", type=Path)
    parser.add_argument("--browser-channel")
    parser.add_argument("--headless", action="store_true")
    parser.add_argument("--login-timeout", type=float, default=600.0)
    args = parser.parse_args()

    settings = BridgeSettings.from_environment(
        port=args.port,
        profile_dir=args.profile_dir,
        browser_channel=args.browser_channel,
        headless=True if args.headless else None,
    )

    if args.command == "login":
        asyncio.run(_login(settings, args.login_timeout))
        return
    uvicorn.run(
        create_bridge_app(settings),
        host=settings.host,
        port=settings.port,
        log_level="info",
    )


async def _login(settings: BridgeSettings, timeout_seconds: float) -> None:
    login_settings = BridgeSettings(
        host=settings.host,
        port=settings.port,
        profile_dir=settings.profile_dir,
        browser_channel=settings.browser_channel,
        headless=False,
        navigation_timeout_seconds=settings.navigation_timeout_seconds,
        completion_settle_seconds=settings.completion_settle_seconds,
    )
    browser = PlaywrightChatGPTBrowser(login_settings)
    await browser.start()
    try:
        print("請在開啟的瀏覽器完成 ChatGPT 登入；偵測到輸入框後會保存本機 profile。")
        await browser.wait_for_login(timeout_seconds)
        print(
            f"ChatGPT Web 登入狀態已保存在：{login_settings.profile_dir.expanduser().resolve()}"
        )
    finally:
        await browser.close()


if __name__ == "__main__":
    main()
