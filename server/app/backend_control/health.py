from __future__ import annotations

import os
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path

import httpx
from dotenv import dotenv_values

DEFAULT_API_PORT = 8787
DEFAULT_BRIDGE_PORT = 8765
PROBE_TIMEOUT_SECONDS = 3.0

Fetch = Callable[[str], tuple[int, object]]


class HealthLevel(StrEnum):
    OK = "ok"
    DEGRADED = "degraded"
    DOWN = "down"


@dataclass(frozen=True, slots=True)
class ServiceHealth:
    level: HealthLevel
    summary: str


@dataclass(frozen=True, slots=True)
class ServicePorts:
    api: int = DEFAULT_API_PORT
    bridge: int = DEFAULT_BRIDGE_PORT


def http_get(url: str) -> tuple[int, object]:
    try:
        response = httpx.get(url, timeout=PROBE_TIMEOUT_SECONDS, follow_redirects=False)
    except httpx.HTTPError as exc:
        raise OSError(str(exc)) from exc
    try:
        body: object = response.json()
    except ValueError:
        body = None
    return response.status_code, body


def _parse_port(value: object, default: int) -> int:
    if not isinstance(value, str):
        return default
    try:
        port = int(value.strip())
    except ValueError:
        return default
    return port if 1 <= port <= 65535 else default


def load_service_ports(server_dir: Path, environ: Mapping[str, str] | None = None) -> ServicePorts:
    values = os.environ if environ is None else environ
    file_values = dotenv_values(server_dir / ".env")

    def lookup(key: str) -> object:
        return values.get(key, file_values.get(key))

    return ServicePorts(
        api=_parse_port(lookup("APP_PORT"), DEFAULT_API_PORT),
        bridge=_parse_port(lookup("CHATGPT_WEB_BRIDGE_PORT"), DEFAULT_BRIDGE_PORT),
    )


def _get(fetch: Fetch, url: str) -> tuple[int, object] | None:
    try:
        return fetch(url)
    except OSError:
        return None


def _error_code(body: object) -> str | None:
    if not isinstance(body, dict):
        return None
    error = body.get("error")
    if not isinstance(error, dict):
        return None
    code = error.get("code")
    return code if isinstance(code, str) and code else None


def _not_ready_summary(status: int, body: object) -> str:
    code = _error_code(body)
    if code == "model_not_available":
        return "LM Studio 未載入設定的模型（雲端 API 不受影響）"
    if code in {"lm_studio_unavailable", "lm_studio_not_ready", "lm_studio_timeout"}:
        return "LM Studio 未啟動（雲端 API 不受影響）"
    if code == "cache_unavailable":
        return "快取資料庫無法使用"
    return f"尚未就緒（{code or f'HTTP {status}'}）"


def probe_api(port: int, fetch: Fetch = http_get) -> ServiceHealth:
    base = f"http://127.0.0.1:{port}"
    health = _get(fetch, f"{base}/health")
    if health is None or health[0] != 200:
        return ServiceHealth(HealthLevel.DOWN, "沒有回應")
    ready = _get(fetch, f"{base}/ready")
    if ready is None:
        return ServiceHealth(HealthLevel.DEGRADED, "尚未就緒（無回應）")
    status, body = ready
    if status != 200:
        return ServiceHealth(HealthLevel.DEGRADED, _not_ready_summary(status, body))
    model = body.get("model") if isinstance(body, dict) else None
    if isinstance(model, str) and model:
        return ServiceHealth(HealthLevel.OK, f"正常 · 模型 {model}")
    return ServiceHealth(HealthLevel.OK, "正常")


def probe_bridge(port: int, fetch: Fetch = http_get) -> ServiceHealth:
    response = _get(fetch, f"http://127.0.0.1:{port}/health")
    if response is None or response[0] != 200:
        return ServiceHealth(HealthLevel.DOWN, "沒有回應")
    body = response[1]
    if isinstance(body, dict) and body.get("authenticated") is True:
        return ServiceHealth(HealthLevel.OK, "正常 · 已登入 ChatGPT")
    return ServiceHealth(
        HealthLevel.DEGRADED, "尚未登入 ChatGPT，請先停止 Bridge 再按「開啟 ChatGPT 登入」"
    )
