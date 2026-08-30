from __future__ import annotations

import sys
import time
from collections.abc import Callable
from pathlib import Path

import pytest

from app.backend_control import (
    BackendProcessManager,
    CaddyProxyConfiguration,
    ManagedProcess,
    ProcessConflictError,
    ProcessState,
    ProxyConfigurationError,
    ServiceKey,
    ServiceSpec,
)


def _wait_until(predicate: Callable[[], bool], timeout_seconds: float = 5.0) -> None:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.05)
    raise AssertionError("condition was not reached before timeout")


def test_managed_process_streams_output_and_stops(tmp_path: Path) -> None:
    process = ManagedProcess(
        ServiceSpec(
            ServiceKey.API,
            "Test API",
            (
                sys.executable,
                "-u",
                "-c",
                "print('ready'); input()",
            ),
            graceful_shutdown=True,
        ),
        tmp_path,
    )

    try:
        assert process.start() is True
        assert process.start() is False
        _wait_until(lambda: any("ready" in line for line in process.drain_logs()))
        assert process.state is ProcessState.RUNNING
        assert process.pid is not None
    finally:
        process.stop()

    assert process.state is ProcessState.STOPPED


def test_manager_builds_managed_service_commands(tmp_path: Path) -> None:
    manager = BackendProcessManager(tmp_path, python_executable="python-test")

    assert manager.processes[ServiceKey.API].spec.command == (
        "python-test",
        "-u",
        "-m",
        "app.backend_control.worker",
        "api",
    )
    assert manager.processes[ServiceKey.BRIDGE].spec.command[-2:] == (
        "app.backend_control.worker",
        "bridge",
    )
    assert manager.processes[ServiceKey.LOGIN].spec.command[-1] == "login"


def test_login_and_bridge_do_not_share_profile_concurrently(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    manager = BackendProcessManager(tmp_path)
    monkeypatch.setattr(
        manager,
        "is_running",
        lambda key: key is ServiceKey.BRIDGE,
    )

    with pytest.raises(ProcessConflictError, match="先停止"):
        manager.start(ServiceKey.LOGIN)


def test_proxy_configuration_writes_token_free_caddyfile(tmp_path: Path) -> None:
    configuration = CaddyProxyConfiguration(
        domain="translator.example.test",
        bind_host="10.42.0.6",
        upstream_port=8787,
        caddy_executable=tmp_path / "caddy.exe",
        caddyfile_path=tmp_path / "caddy" / "Caddyfile",
        dns_resolvers=("9.9.9.9", "149.112.112.112"),
    )

    path = configuration.prepare_caddyfile()

    assert path.read_text(encoding="utf-8") == (
        "{\n"
        "\tauto_https disable_redirects\n"
        "}\n"
        "\n"
        "https://translator.example.test {\n"
        "\tbind 10.42.0.6\n"
        "\ttls {\n"
        "\t\tdns duckdns {env.DUCKDNS_TOKEN}\n"
        "\t\tresolvers 9.9.9.9 149.112.112.112\n"
        "\t}\n"
        "\treverse_proxy 127.0.0.1:8787\n"
        "}\n"
    )
    assert "DuckDNS Token" not in path.read_text(encoding="utf-8")


def test_manager_adds_proxy_from_external_environment_file(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    caddy = tmp_path / "caddy.exe"
    caddy.touch()
    (tmp_path / ".env").write_text(
        "\n".join(
            (
                "APP_PORT=8788",
                "VPN_PROXY_DOMAIN=translator.example.test",
                "VPN_PROXY_BIND_HOST=10.42.0.6",
                f"API_BEARER_TOKEN={'x' * 32}",
                "VPN_PROXY_DNS_RESOLVERS=9.9.9.9,149.112.112.112",
                f"VPN_PROXY_CADDY_EXECUTABLE={caddy}",
                f"VPN_PROXY_CADDYFILE={tmp_path / 'caddy' / 'Caddyfile'}",
            )
        ),
        encoding="utf-8",
    )
    monkeypatch.setenv("DUCKDNS_TOKEN", "test-token")
    for name in (
        "VPN_PROXY_DOMAIN",
        "VPN_PROXY_BIND_HOST",
        "VPN_PROXY_CADDY_EXECUTABLE",
        "VPN_PROXY_CADDYFILE",
        "APP_PORT",
        "API_BEARER_TOKEN",
    ):
        monkeypatch.delenv(name, raising=False)

    manager = BackendProcessManager(tmp_path, python_executable="python-test")

    assert manager.proxy is not None
    assert manager.processes[ServiceKey.PROXY].spec.command == (
        str(caddy),
        "run",
        "--config",
        str(tmp_path / "caddy" / "Caddyfile"),
        "--adapter",
        "caddyfile",
    )
    assert "test-token" not in (tmp_path / "caddy" / "Caddyfile").read_text(
        encoding="utf-8"
    )
    assert "resolvers 9.9.9.9 149.112.112.112" in (
        tmp_path / "caddy" / "Caddyfile"
    ).read_text(encoding="utf-8")


def test_proxy_configuration_rejects_non_ipv4_dns_resolver(tmp_path: Path) -> None:
    (tmp_path / ".env").write_text(
        "VPN_PROXY_DOMAIN=translator.example.test\n"
        "VPN_PROXY_BIND_HOST=10.42.0.6\n"
        f"API_BEARER_TOKEN={'x' * 32}\n"
        "VPN_PROXY_DNS_RESOLVERS=dns.example.test\n",
        encoding="utf-8",
    )

    with pytest.raises(ProxyConfigurationError, match="IPv4"):
        CaddyProxyConfiguration.from_server_dir(tmp_path)


def test_proxy_configuration_requires_a_gateway_token(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    (tmp_path / ".env").write_text(
        "VPN_PROXY_DOMAIN=translator.example.test\n"
        "VPN_PROXY_BIND_HOST=10.42.0.6\n",
        encoding="utf-8",
    )
    for name in ("VPN_PROXY_DOMAIN", "VPN_PROXY_BIND_HOST", "API_BEARER_TOKEN"):
        monkeypatch.delenv(name, raising=False)

    with pytest.raises(ProxyConfigurationError, match="API_BEARER_TOKEN"):
        CaddyProxyConfiguration.from_server_dir(tmp_path)


def test_proxy_configuration_rejects_a_wildcard_bind(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    (tmp_path / ".env").write_text(
        "VPN_PROXY_DOMAIN=translator.example.test\n"
        "VPN_PROXY_BIND_HOST=0.0.0.0\n"
        f"API_BEARER_TOKEN={'x' * 32}\n",
        encoding="utf-8",
    )
    for name in ("VPN_PROXY_DOMAIN", "VPN_PROXY_BIND_HOST", "API_BEARER_TOKEN"):
        monkeypatch.delenv(name, raising=False)

    with pytest.raises(ProxyConfigurationError, match="特定"):
        CaddyProxyConfiguration.from_server_dir(tmp_path)
