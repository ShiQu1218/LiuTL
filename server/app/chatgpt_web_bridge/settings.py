from __future__ import annotations

import math
import os
from collections.abc import Mapping
from dataclasses import dataclass, field
from pathlib import Path

from dotenv import dotenv_values

SUPPORTED_BROWSER_CHANNELS = frozenset({"chrome", "msedge", "chromium"})


def default_profile_dir(env: Mapping[str, str] | None = None) -> Path:
    values = os.environ if env is None else env
    if values.get("LOCALAPPDATA"):
        root = Path(values["LOCALAPPDATA"])
    elif values.get("XDG_DATA_HOME"):
        root = Path(values["XDG_DATA_HOME"])
    elif values.get("HOME"):
        root = Path(values["HOME"]) / ".local" / "share"
    else:
        root = Path.home() / ".local" / "share"
    return root / "NovelTranslator" / "chatgpt-web-profile"


@dataclass(frozen=True, slots=True)
class BridgeSettings:
    host: str = "127.0.0.1"
    port: int = 8765
    profile_dir: Path = field(default_factory=default_profile_dir)
    browser_channel: str = "chrome"
    headless: bool = False
    navigation_timeout_seconds: float = 60.0
    completion_settle_seconds: float = 1.0
    secret: str | None = field(default=None, repr=False)

    @classmethod
    def from_environment(
        cls,
        env: Mapping[str, str] | None = None,
        *,
        port: int | None = None,
        profile_dir: Path | None = None,
        browser_channel: str | None = None,
        headless: bool | None = None,
        navigation_timeout_seconds: float | None = None,
        completion_settle_seconds: float | None = None,
    ) -> BridgeSettings:
        values = _runtime_environment(env)
        configured_port = _integer(values.get("CHATGPT_WEB_BRIDGE_PORT"), 8765)
        configured_profile_dir = Path(
            values.get("CHATGPT_WEB_PROFILE_DIR") or default_profile_dir(values)
        )
        configured_headless = _boolean(values.get("CHATGPT_WEB_HEADLESS"), False)
        configured_browser_channel = (
            (values.get("CHATGPT_WEB_BROWSER_CHANNEL") or "chrome").strip().lower()
        )
        configured_navigation_timeout = _number(
            values.get("CHATGPT_WEB_NAVIGATION_TIMEOUT_SECONDS"),
            60.0,
        )
        configured_completion_settle = _number(
            values.get("CHATGPT_WEB_COMPLETION_SETTLE_SECONDS"),
            1.0,
        )
        settings = cls(
            port=configured_port if port is None else port,
            profile_dir=configured_profile_dir if profile_dir is None else profile_dir,
            browser_channel=(
                configured_browser_channel
                if browser_channel is None
                else browser_channel.strip().lower()
            ),
            headless=configured_headless if headless is None else headless,
            navigation_timeout_seconds=(
                configured_navigation_timeout
                if navigation_timeout_seconds is None
                else navigation_timeout_seconds
            ),
            completion_settle_seconds=(
                configured_completion_settle
                if completion_settle_seconds is None
                else completion_settle_seconds
            ),
            secret=(values.get("CHATGPT_WEB_BRIDGE_SECRET") or "").strip() or None,
        )
        settings.validate()
        return settings

    def validate(self) -> None:
        if self.host != "127.0.0.1":
            raise ValueError("The ChatGPT Web bridge host must remain 127.0.0.1")
        if not 1 <= self.port <= 65_535:
            raise ValueError("CHATGPT_WEB_BRIDGE_PORT must be between 1 and 65535")
        if self.browser_channel not in SUPPORTED_BROWSER_CHANNELS:
            channels = ", ".join(sorted(SUPPORTED_BROWSER_CHANNELS))
            raise ValueError(f"CHATGPT_WEB_BROWSER_CHANNEL must be one of: {channels}")
        if (
            not math.isfinite(self.navigation_timeout_seconds)
            or self.navigation_timeout_seconds <= 0
        ):
            raise ValueError(
                "CHATGPT_WEB_NAVIGATION_TIMEOUT_SECONDS must be a positive finite number"
            )
        if (
            not math.isfinite(self.completion_settle_seconds)
            or self.completion_settle_seconds <= 0
        ):
            raise ValueError(
                "CHATGPT_WEB_COMPLETION_SETTLE_SECONDS must be a positive finite number"
            )

    def prepare_profile_dir(self, *, cwd: Path | None = None) -> Path:
        profile = self.profile_dir.expanduser().resolve()
        repository_root = _find_git_root(profile) or _find_git_root(
            (cwd or Path.cwd()).resolve()
        )
        if repository_root is not None and _is_relative_to(profile, repository_root):
            raise ValueError(
                "CHATGPT_WEB_PROFILE_DIR must be outside the Git repository"
            )
        profile.mkdir(parents=True, exist_ok=True, mode=0o700)
        if os.name != "nt":
            profile.chmod(0o700)
        return profile


def _find_git_root(path: Path) -> Path | None:
    for candidate in (path, *path.parents):
        if (candidate / ".git").exists():
            return candidate
    return None


def _is_relative_to(path: Path, parent: Path) -> bool:
    try:
        path.relative_to(parent)
    except ValueError:
        return False
    return True


def _integer(value: str | None, default: int) -> int:
    try:
        return int(value) if value is not None else default
    except ValueError as exc:
        raise ValueError("CHATGPT_WEB_BRIDGE_PORT must be an integer") from exc


def _number(value: str | None, default: float) -> float:
    try:
        return float(value) if value is not None else default
    except ValueError as exc:
        raise ValueError("ChatGPT Web bridge timeout settings must be numeric") from exc


def _boolean(value: str | None, default: bool) -> bool:
    if value is None:
        return default
    normalized = value.strip().lower()
    if normalized in {"1", "true", "yes", "on"}:
        return True
    if normalized in {"0", "false", "no", "off"}:
        return False
    raise ValueError("CHATGPT_WEB_HEADLESS must be a boolean")


def _runtime_environment(env: Mapping[str, str] | None) -> Mapping[str, str]:
    if env is not None:
        return env
    values = {
        key: value for key, value in dotenv_values(".env").items() if value is not None
    }
    values.update(os.environ)
    return values
