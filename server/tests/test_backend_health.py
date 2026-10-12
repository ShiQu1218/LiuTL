from __future__ import annotations

from pathlib import Path

import pytest

from app.backend_control.health import (
    HealthLevel,
    ServicePorts,
    load_service_ports,
    probe_api,
    probe_bridge,
)

API_HEALTH = "http://127.0.0.1:8787/health"
API_READY = "http://127.0.0.1:8787/ready"
BRIDGE_HEALTH = "http://127.0.0.1:8765/health"

Response = tuple[int, object] | Exception


class FakeFetch:
    def __init__(self, responses: dict[str, Response]) -> None:
        self.responses = responses
        self.requested: list[str] = []

    def __call__(self, url: str) -> tuple[int, object]:
        self.requested.append(url)
        response = self.responses[url]
        if isinstance(response, Exception):
            raise response
        return response


def api_with_ready(ready: Response) -> FakeFetch:
    return FakeFetch({API_HEALTH: (200, {"status": "ok"}), API_READY: ready})


def not_ready(code: str) -> Response:
    return 503, {"error": {"code": code, "message": "x"}}


def test_api_down_when_health_unreachable() -> None:
    fetch = FakeFetch({API_HEALTH: OSError("refused")})
    health = probe_api(8787, fetch)
    assert health.level is HealthLevel.DOWN
    assert health.summary == "沒有回應"
    assert fetch.requested == [API_HEALTH]


def test_api_down_when_health_not_200() -> None:
    health = probe_api(8787, FakeFetch({API_HEALTH: (500, None)}))
    assert health.level is HealthLevel.DOWN
    assert health.summary == "沒有回應"


def test_api_ok_when_ready() -> None:
    fetch = api_with_ready((200, {"status": "ready", "model": "qwen3.5-9b"}))
    health = probe_api(8787, fetch)
    assert health.level is HealthLevel.OK
    assert health.summary == "正常 · 模型 qwen3.5-9b"


def test_api_degraded_when_model_missing() -> None:
    health = probe_api(8787, api_with_ready(not_ready("model_not_available")))
    assert health.level is HealthLevel.DEGRADED
    assert health.summary == "LM Studio 未載入設定的模型（雲端 API 不受影響）"


@pytest.mark.parametrize(
    "code", ["lm_studio_unavailable", "lm_studio_not_ready", "lm_studio_timeout"]
)
def test_api_degraded_when_lm_studio_down(code: str) -> None:
    health = probe_api(8787, api_with_ready(not_ready(code)))
    assert health.level is HealthLevel.DEGRADED
    assert health.summary == "LM Studio 未啟動（雲端 API 不受影響）"


def test_api_degraded_when_cache_unavailable() -> None:
    health = probe_api(8787, api_with_ready(not_ready("cache_unavailable")))
    assert health.level is HealthLevel.DEGRADED
    assert health.summary == "快取資料庫無法使用"


def test_api_degraded_with_unknown_code() -> None:
    health = probe_api(8787, api_with_ready((503, {"error": {"code": "weird"}})))
    assert health.level is HealthLevel.DEGRADED
    assert health.summary == "尚未就緒（weird）"


def test_api_degraded_when_ready_unreachable() -> None:
    health = probe_api(8787, api_with_ready(OSError("boom")))
    assert health.level is HealthLevel.DEGRADED
    assert health.summary == "尚未就緒（無回應）"


@pytest.mark.parametrize("response", [OSError("refused"), (500, None)])
def test_bridge_down(response: Response) -> None:
    health = probe_bridge(8765, FakeFetch({BRIDGE_HEALTH: response}))
    assert health.level is HealthLevel.DOWN
    assert health.summary == "沒有回應"


def test_bridge_ok_when_authenticated() -> None:
    fetch = FakeFetch({BRIDGE_HEALTH: (200, {"status": "ok", "authenticated": True})})
    health = probe_bridge(8765, fetch)
    assert health.level is HealthLevel.OK
    assert health.summary == "正常 · 已登入 ChatGPT"


def test_bridge_degraded_when_not_authenticated() -> None:
    fetch = FakeFetch({BRIDGE_HEALTH: (200, {"status": "ok", "authenticated": False})})
    health = probe_bridge(8765, fetch)
    assert health.level is HealthLevel.DEGRADED
    assert health.summary == "尚未登入 ChatGPT，請先停止 Bridge 再按「開啟 ChatGPT 登入」"


def test_malformed_bodies_never_raise() -> None:
    for ready in [(200, None), (200, []), (200, {"model": 5})]:
        health = probe_api(8787, api_with_ready(ready))
        assert health.level is HealthLevel.OK
        assert health.summary == "正常"
    for ready in [(503, "x"), (503, {"error": "x"})]:
        health = probe_api(8787, api_with_ready(ready))
        assert health.level is HealthLevel.DEGRADED
        assert health.summary == "尚未就緒（HTTP 503）"
    for body in [None, [], {"authenticated": "yes"}]:
        health = probe_bridge(8765, FakeFetch({BRIDGE_HEALTH: (200, body)}))
        assert health.level is HealthLevel.DEGRADED
        assert health.summary.startswith("尚未登入 ChatGPT")


def test_ports_default_without_env_file(tmp_path: Path) -> None:
    assert load_service_ports(tmp_path, {}) == ServicePorts(8787, 8765)


def test_ports_read_from_env_file(tmp_path: Path) -> None:
    (tmp_path / ".env").write_text(
        "APP_PORT=9001\nCHATGPT_WEB_BRIDGE_PORT=9002\n", encoding="utf-8"
    )
    assert load_service_ports(tmp_path, {}) == ServicePorts(9001, 9002)


def test_environment_overrides_env_file(tmp_path: Path) -> None:
    (tmp_path / ".env").write_text(
        "APP_PORT=9001\nCHATGPT_WEB_BRIDGE_PORT=9002\n", encoding="utf-8"
    )
    assert load_service_ports(tmp_path, {"APP_PORT": "9100"}) == ServicePorts(9100, 9002)


def test_invalid_ports_fall_back_to_defaults(tmp_path: Path) -> None:
    (tmp_path / ".env").write_text(
        "APP_PORT=abc\nCHATGPT_WEB_BRIDGE_PORT=70000\n", encoding="utf-8"
    )
    assert load_service_ports(tmp_path, {}) == ServicePorts(8787, 8765)
    assert load_service_ports(tmp_path, {"APP_PORT": "0"}) == ServicePorts(8787, 8765)
