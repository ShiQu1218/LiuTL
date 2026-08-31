from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
from collections.abc import Callable
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import Any, Final

from ..config import MIN_REMOTE_BEARER_TOKEN_LENGTH

_DOMAIN_PATTERN: Final = re.compile(
    r"(?=.{1,253}\Z)(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+"
    r"[A-Za-z]{2,63}\Z"
)
_LEGACY_PROXY_KEYS: Final = (
    "VPN_PROXY_DOMAIN",
    "VPN_PROXY_BIND_HOST",
    "VPN_PROXY_CADDY_DIR",
    "VPN_PROXY_CADDY_EXECUTABLE",
    "VPN_PROXY_CADDYFILE",
    "VPN_PROXY_DNS_RESOLVERS",
)


class TailscaleConfigurationError(RuntimeError):
    """Raised when the private Tailscale HTTPS entry point is misconfigured."""


class TailscaleAuthorizationRequired(TailscaleConfigurationError):
    """Raised when the tailnet administrator must enable Serve HTTPS once."""

    def __init__(self, authorization_url: str | None) -> None:
        self.authorization_url = authorization_url
        url_hint = f"：{authorization_url}" if authorization_url else ""
        super().__init__(
            "Tailscale Serve 尚未在此 tailnet 完成一次性啟用；"
            f"請登入管理頁啟用後再重試{url_hint}"
        )


class ServeConfigurationState(StrEnum):
    STOPPED = "stopped"
    RUNNING = "running"
    CONFLICT = "conflict"


CommandRunner = Callable[[tuple[str, ...]], subprocess.CompletedProcess[str]]


@dataclass(frozen=True, slots=True)
class TailscaleServeConfiguration:
    executable: Path
    upstream_port: int
    exposure_host: str

    @classmethod
    def from_server_dir(cls, server_dir: Path) -> TailscaleServeConfiguration | None:
        values = _load_environment_file(server_dir / ".env")
        enabled = _boolean(
            _configured_value("TAILSCALE_SERVE_ENABLED", values) or "false",
            "TAILSCALE_SERVE_ENABLED",
        )
        legacy_keys = [
            name for name in _LEGACY_PROXY_KEYS if _configured_value(name, values)
        ]
        if legacy_keys:
            raise TailscaleConfigurationError(
                "已停用的 VPN_PROXY_* 設定仍有值："
                + ", ".join(legacy_keys)
                + "；請清除後改用 TAILSCALE_SERVE_ENABLED"
            )
        if not enabled:
            return None

        app_host = (_configured_value("APP_HOST", values) or "127.0.0.1").lower()
        if app_host not in {"127.0.0.1", "localhost"}:
            raise TailscaleConfigurationError(
                "桌面控制台使用 Tailscale Serve 時，APP_HOST 必須維持 127.0.0.1"
            )
        exposure_host = _validate_exposure_host(
            _required_value("API_EXPOSURE_HOST", values)
        )
        token = _configured_value("API_BEARER_TOKEN", values)
        if token is None or len(token) < MIN_REMOTE_BEARER_TOKEN_LENGTH:
            raise TailscaleConfigurationError(
                "Tailscale Serve 需要至少 "
                f"{MIN_REMOTE_BEARER_TOKEN_LENGTH} 字元的 API_BEARER_TOKEN"
            )
        executable = _tailscale_executable(
            _configured_value("TAILSCALE_EXECUTABLE", values)
        )
        upstream_port = _integer(
            _configured_value("APP_PORT", values) or "8787",
            "APP_PORT",
        )
        return cls(
            executable=executable,
            upstream_port=upstream_port,
            exposure_host=exposure_host,
        )

    @property
    def target(self) -> str:
        return f"http://127.0.0.1:{self.upstream_port}"

    @property
    def public_url(self) -> str:
        return f"https://{self.exposure_host}/"

    @property
    def start_command(self) -> tuple[str, ...]:
        return (
            str(self.executable),
            "serve",
            "--bg",
            "--yes",
            self.target,
        )

    @property
    def status_command(self) -> tuple[str, ...]:
        return (str(self.executable), "serve", "status", "--json")

    @property
    def reset_command(self) -> tuple[str, ...]:
        return (str(self.executable), "serve", "reset")

    @property
    def identity_command(self) -> tuple[str, ...]:
        return (str(self.executable), "status", "--json")

    def inspect(self, runner: CommandRunner | None = None) -> ServeConfigurationState:
        result = _run_required(runner or _run_command, self.status_command)
        try:
            payload = json.loads(result.stdout or "{}")
        except json.JSONDecodeError as error:
            raise TailscaleConfigurationError(
                "tailscale serve status 未回傳有效 JSON"
            ) from error
        if not payload:
            return ServeConfigurationState.STOPPED
        if _is_owned_serve_config(payload, self.exposure_host, self.target):
            return ServeConfigurationState.RUNNING
        return ServeConfigurationState.CONFLICT

    def enable(self, runner: CommandRunner | None = None) -> list[str]:
        command_runner = runner or _run_command
        self._require_online_identity(command_runner)
        state = self.inspect(command_runner)
        if state is ServeConfigurationState.RUNNING:
            return [f"已在 {self.public_url} 提供服務"]
        if state is ServeConfigurationState.CONFLICT:
            raise TailscaleConfigurationError(
                "此節點已有其他 Serve 設定；請先確認用途，避免覆寫其他服務"
            )
        result = _run_required(command_runner, self.start_command)
        if self.inspect(command_runner) is not ServeConfigurationState.RUNNING:
            raise TailscaleConfigurationError("Tailscale Serve 啟動後未出現預期路由")
        return _output_lines(result) + [f"HTTPS 入口：{self.public_url}"]

    def disable(self, runner: CommandRunner | None = None) -> list[str]:
        command_runner = runner or _run_command
        state = self.inspect(command_runner)
        if state is ServeConfigurationState.STOPPED:
            return ["Tailscale Serve 已停止"]
        if state is ServeConfigurationState.CONFLICT:
            raise TailscaleConfigurationError(
                "目前 Serve 設定不是本專案的 loopback API 路由，未執行 reset"
            )
        result = _run_required(command_runner, self.reset_command)
        if self.inspect(command_runner) is not ServeConfigurationState.STOPPED:
            raise TailscaleConfigurationError("Tailscale Serve reset 後仍有設定")
        return _output_lines(result) + ["Tailscale Serve 已停止"]

    def _require_online_identity(self, runner: CommandRunner) -> None:
        result = _run_required(runner, self.identity_command)
        try:
            payload: dict[str, Any] = json.loads(result.stdout)
            backend_state = payload.get("BackendState")
            self_node = payload.get("Self") or {}
            online = self_node.get("Online") is True
            dns_name = str(self_node.get("DNSName") or "").rstrip(".").lower()
        except (json.JSONDecodeError, AttributeError, TypeError) as error:
            raise TailscaleConfigurationError(
                "tailscale status 未回傳有效的本機節點資訊"
            ) from error
        if backend_state != "Running" or not online:
            raise TailscaleConfigurationError("Tailscale 節點目前未連線")
        if dns_name != self.exposure_host:
            raise TailscaleConfigurationError(
                "API_EXPOSURE_HOST 與目前 Tailscale MagicDNS 不一致："
                f"預期 {dns_name or '<missing>'}，設定為 {self.exposure_host}"
            )


def _run_command(command: tuple[str, ...]) -> subprocess.CompletedProcess[str]:
    environment = os.environ.copy()
    # The macOS app-bundled binary needs this when launched outside a terminal.
    environment["TAILSCALE_BE_CLI"] = "1"
    return subprocess.run(
        command,
        check=False,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=20,
        env=environment,
        creationflags=(
            getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
        ),
    )


def _run_required(
    runner: CommandRunner,
    command: tuple[str, ...],
) -> subprocess.CompletedProcess[str]:
    try:
        result = runner(command)
    except subprocess.TimeoutExpired as error:
        detail = _subprocess_error_output(error)
        if _serve_authorization_required(detail):
            raise TailscaleAuthorizationRequired(
                _serve_authorization_url(detail)
            ) from error
        raise TailscaleConfigurationError("Tailscale CLI 執行逾時") from error
    except (OSError, subprocess.SubprocessError) as error:
        raise TailscaleConfigurationError(
            f"執行 Tailscale CLI 失敗：{error}"
        ) from error
    if result.returncode != 0:
        detail = (result.stdout or "").strip() or f"exit code {result.returncode}"
        if _serve_authorization_required(detail):
            raise TailscaleAuthorizationRequired(_serve_authorization_url(detail))
        raise TailscaleConfigurationError(f"Tailscale CLI 執行失敗：{detail}")
    return result


def _output_lines(result: subprocess.CompletedProcess[str]) -> list[str]:
    return [line for line in (result.stdout or "").splitlines() if line.strip()]


def _subprocess_error_output(error: subprocess.TimeoutExpired) -> str:
    output = error.stdout or error.output or ""
    if isinstance(output, bytes):
        return output.decode("utf-8", errors="replace")
    return output


def _serve_authorization_required(output: str) -> bool:
    return "Serve is not enabled" in output or "/f/serve?node=" in output


def _serve_authorization_url(output: str) -> str | None:
    match = re.search(r"https://login\.tailscale\.com/\S+", output)
    return match.group(0) if match is not None else None


def _is_owned_serve_config(
    payload: object,
    exposure_host: str,
    target: str,
) -> bool:
    if not isinstance(payload, dict):
        return False
    expected = {
        "TCP": {"443": {"HTTPS": True}},
        "Web": {
            f"{exposure_host}:443": {
                "Handlers": {
                    "/": {"Proxy": target},
                }
            }
        },
    }
    return payload == expected


def _load_environment_file(path: Path) -> dict[str, str]:
    if not path.is_file():
        return {}
    values: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", maxsplit=1)
        normalized_key = key.strip().upper()
        if not normalized_key:
            continue
        normalized_value = value.strip()
        if (
            len(normalized_value) >= 2
            and normalized_value[0] in {"'", '"'}
            and normalized_value[-1] == normalized_value[0]
        ):
            normalized_value = normalized_value[1:-1]
        values[normalized_key] = normalized_value
    return values


def _configured_value(name: str, values: dict[str, str]) -> str | None:
    value = os.environ.get(name)
    if value is None:
        value = values.get(name)
    normalized = (value or "").strip()
    return normalized or None


def _required_value(name: str, values: dict[str, str]) -> str:
    value = _configured_value(name, values)
    if value is None:
        raise TailscaleConfigurationError(f"{name} 必須設定")
    return value


def _validate_exposure_host(value: str) -> str:
    host = value.strip().rstrip(".").lower()
    if not _DOMAIN_PATTERN.fullmatch(host) or not host.endswith(".ts.net"):
        raise TailscaleConfigurationError(
            "API_EXPOSURE_HOST 必須是完整的 Tailscale MagicDNS .ts.net 主機名稱"
        )
    return host


def _tailscale_executable(configured: str | None) -> Path:
    candidates: list[Path] = []
    if configured is not None:
        candidates.append(Path(os.path.expandvars(configured)).expanduser())
    discovered = shutil.which("tailscale")
    if discovered:
        candidates.append(Path(discovered))
    if os.name == "nt":
        for root in (os.environ.get("ProgramFiles"), os.environ.get("LOCALAPPDATA")):
            if root:
                candidates.append(Path(root) / "Tailscale" / "tailscale.exe")
                candidates.append(
                    Path(root) / "Programs" / "Tailscale" / "tailscale.exe"
                )
    else:
        candidates.extend(
            (
                Path("/usr/local/bin/tailscale"),
                Path("/Applications/Tailscale.app/Contents/MacOS/Tailscale"),
            )
        )
    for candidate in candidates:
        resolved = candidate.resolve()
        if resolved.is_file():
            return resolved
    raise TailscaleConfigurationError(
        "找不到 Tailscale CLI；可用 TAILSCALE_EXECUTABLE 指定完整路徑"
    )


def _boolean(value: str, name: str) -> bool:
    normalized = value.strip().lower()
    if normalized in {"1", "true", "yes", "on"}:
        return True
    if normalized in {"0", "false", "no", "off"}:
        return False
    raise TailscaleConfigurationError(f"{name} 必須是 true 或 false")


def _integer(value: str, name: str) -> int:
    try:
        number = int(value)
    except ValueError as error:
        raise TailscaleConfigurationError(f"{name} 必須是整數") from error
    if not 1 <= number <= 65_535:
        raise TailscaleConfigurationError(f"{name} 必須介於 1 到 65535")
    return number
