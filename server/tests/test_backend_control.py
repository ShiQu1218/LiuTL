from __future__ import annotations

import json
import subprocess
import sys
import time
from collections.abc import Callable
from pathlib import Path

import pytest

from app.backend_control import (
    BackendProcessManager,
    ManagedProcess,
    ManagedTailscaleServe,
    ProcessConflictError,
    ProcessState,
    ServiceKey,
    ServiceSpec,
    TailscaleAuthorizationRequired,
    TailscaleConfigurationError,
    TailscaleServeConfiguration,
)


def _wait_until(predicate: Callable[[], bool], timeout_seconds: float = 5.0) -> None:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.05)
    raise AssertionError("condition was not reached before timeout")


def _completed(
    command: tuple[str, ...],
    stdout: str = "",
    returncode: int = 0,
) -> subprocess.CompletedProcess[str]:
    return subprocess.CompletedProcess(command, returncode, stdout=stdout, stderr=None)


def _serve_status(
    configuration: TailscaleServeConfiguration,
) -> dict[str, object]:
    return {
        "TCP": {"443": {"HTTPS": True}},
        "Web": {
            f"{configuration.exposure_host}:443": {
                "Handlers": {"/": {"Proxy": configuration.target}}
            }
        },
    }


def test_managed_process_streams_output_and_stops(tmp_path: Path) -> None:
    process = ManagedProcess(
        ServiceSpec(
            ServiceKey.API,
            "Test API",
            (sys.executable, "-u", "-c", "print('ready'); input()"),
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
    assert ServiceKey.SERVE not in manager.processes


def test_login_and_bridge_do_not_share_profile_concurrently(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    manager = BackendProcessManager(tmp_path)
    monkeypatch.setattr(manager, "is_running", lambda key: key is ServiceKey.BRIDGE)

    with pytest.raises(ProcessConflictError, match="先停止"):
        manager.start(ServiceKey.LOGIN)


def test_tailscale_configuration_uses_loopback_api_and_magicdns(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    executable = tmp_path / "tailscale.exe"
    executable.touch()
    (tmp_path / ".env").write_text(
        "\n".join(
            (
                "APP_HOST=127.0.0.1",
                "APP_PORT=8788  # api",
                "API_EXPOSURE_HOST=translator.example-tailnet.ts.net",
                f"API_BEARER_TOKEN={'x' * 32}",
                "TAILSCALE_SERVE_ENABLED=true",
                f"TAILSCALE_EXECUTABLE={executable}",
            )
        ),
        encoding="utf-8",
    )
    for name in (
        "APP_HOST",
        "APP_PORT",
        "API_EXPOSURE_HOST",
        "API_BEARER_TOKEN",
        "TAILSCALE_SERVE_ENABLED",
        "TAILSCALE_EXECUTABLE",
    ):
        monkeypatch.delenv(name, raising=False)

    configuration = TailscaleServeConfiguration.from_server_dir(tmp_path)

    assert configuration is not None
    assert configuration.target == "http://127.0.0.1:8788"
    assert configuration.public_url == "https://translator.example-tailnet.ts.net/"
    assert configuration.start_command == (
        str(executable.resolve()),
        "serve",
        "--bg",
        "--yes",
        "http://127.0.0.1:8788",
    )


def test_managed_tailscale_serve_verifies_identity_and_persists_route(
    tmp_path: Path,
) -> None:
    executable = tmp_path / "tailscale.exe"
    executable.touch()
    configuration = TailscaleServeConfiguration(
        executable=executable,
        upstream_port=8787,
        exposure_host="translator.example-tailnet.ts.net",
    )
    running = False
    commands: list[tuple[str, ...]] = []

    def runner(command: tuple[str, ...]) -> subprocess.CompletedProcess[str]:
        nonlocal running
        commands.append(command)
        if command == configuration.identity_command:
            return _completed(
                command,
                json.dumps(
                    {
                        "BackendState": "Running",
                        "Self": {
                            "Online": True,
                            "DNSName": "translator.example-tailnet.ts.net.",
                        },
                    }
                ),
            )
        if command == configuration.status_command:
            payload = _serve_status(configuration) if running else {}
            return _completed(command, json.dumps(payload))
        if command == configuration.start_command:
            running = True
            return _completed(command, "Available within your tailnet")
        if command == configuration.reset_command:
            running = False
            return _completed(command)
        raise AssertionError(f"unexpected command: {command}")

    service = ManagedTailscaleServe(
        ServiceSpec(ServiceKey.SERVE, "Tailscale Serve", configuration.start_command),
        configuration,
        runner=runner,
    )

    assert service.state is ProcessState.STOPPED
    assert service.start() is True
    assert service.state is ProcessState.RUNNING
    assert service.start() is False
    assert any("HTTPS 入口" in line for line in service.drain_logs())
    assert service.stop() is True
    assert service.state is ProcessState.STOPPED
    assert configuration.identity_command in commands
    assert configuration.start_command in commands
    assert configuration.reset_command in commands


@pytest.mark.parametrize(
    "mutate",
    (
        lambda payload: payload["Web"]["translator.example-tailnet.ts.net:443"][
            "Handlers"
        ].update({"/other": {"Proxy": "http://127.0.0.1:9999"}}),
        lambda payload: payload["Web"]["translator.example-tailnet.ts.net:443"][
            "Handlers"
        ]["/"].update({"Proxy": "http://127.0.0.1:8787/other"}),
        lambda payload: payload.update(
            {"AllowFunnel": {"translator.example-tailnet.ts.net:443": True}}
        ),
    ),
)
def test_tailscale_inspect_treats_any_additional_route_as_conflict(
    tmp_path: Path,
    mutate: Callable[[dict[str, object]], object],
) -> None:
    configuration = TailscaleServeConfiguration(
        executable=tmp_path / "tailscale.exe",
        upstream_port=8787,
        exposure_host="translator.example-tailnet.ts.net",
    )
    payload = _serve_status(configuration)
    mutate(payload)

    state = configuration.inspect(
        lambda command: _completed(command, json.dumps(payload))
    )

    assert state.value == "conflict"


def test_tailscale_disable_preserves_unowned_serve_configuration(
    tmp_path: Path,
) -> None:
    configuration = TailscaleServeConfiguration(
        executable=tmp_path / "tailscale.exe",
        upstream_port=8787,
        exposure_host="translator.example-tailnet.ts.net",
    )
    payload = _serve_status(configuration)
    payload["AllowFunnel"] = {"translator.example-tailnet.ts.net:443": True}
    commands: list[tuple[str, ...]] = []

    def runner(command: tuple[str, ...]) -> subprocess.CompletedProcess[str]:
        commands.append(command)
        return _completed(command, json.dumps(payload))

    with pytest.raises(TailscaleConfigurationError, match="未執行 reset"):
        configuration.disable(runner)

    assert configuration.reset_command not in commands


def test_tailscale_enable_reports_one_time_authorization_url(tmp_path: Path) -> None:
    configuration = TailscaleServeConfiguration(
        executable=tmp_path / "tailscale.exe",
        upstream_port=8787,
        exposure_host="translator.example-tailnet.ts.net",
    )

    def runner(command: tuple[str, ...]) -> subprocess.CompletedProcess[str]:
        if command == configuration.identity_command:
            return _completed(
                command,
                json.dumps(
                    {
                        "BackendState": "Running",
                        "Self": {
                            "Online": True,
                            "DNSName": "translator.example-tailnet.ts.net.",
                        },
                    }
                ),
            )
        if command == configuration.status_command:
            return _completed(command, "{}")
        if command == configuration.start_command:
            raise subprocess.TimeoutExpired(
                command,
                20,
                output=(
                    "Serve is not enabled on your tailnet.\n"
                    "https://login.tailscale.com/f/serve?node=example\n"
                ),
            )
        raise AssertionError(f"unexpected command: {command}")

    with pytest.raises(TailscaleAuthorizationRequired) as captured:
        configuration.enable(runner)

    assert captured.value.authorization_url == (
        "https://login.tailscale.com/f/serve?node=example"
    )


def test_tailscale_enable_handles_nonzero_authorization_response(
    tmp_path: Path,
) -> None:
    configuration = TailscaleServeConfiguration(
        executable=tmp_path / "tailscale.exe",
        upstream_port=8787,
        exposure_host="translator.example-tailnet.ts.net",
    )

    def runner(command: tuple[str, ...]) -> subprocess.CompletedProcess[str]:
        if command == configuration.identity_command:
            return _completed(
                command,
                json.dumps(
                    {
                        "BackendState": "Running",
                        "Self": {
                            "Online": True,
                            "DNSName": "translator.example-tailnet.ts.net.",
                        },
                    }
                ),
            )
        if command == configuration.status_command:
            return _completed(command, "{}")
        return _completed(
            command,
            "Serve is not enabled. https://login.tailscale.com/f/serve?node=example",
            returncode=1,
        )

    with pytest.raises(TailscaleAuthorizationRequired) as captured:
        configuration.enable(runner)

    assert captured.value.authorization_url is not None


@pytest.mark.parametrize(
    ("identity", "message"),
    (
        (
            {
                "BackendState": "Stopped",
                "Self": {
                    "Online": False,
                    "DNSName": "translator.example-tailnet.ts.net.",
                },
            },
            "未連線",
        ),
        (
            {
                "BackendState": "Running",
                "Self": {
                    "Online": True,
                    "DNSName": "different.example-tailnet.ts.net.",
                },
            },
            "不一致",
        ),
    ),
)
def test_tailscale_enable_requires_online_matching_node_identity(
    tmp_path: Path,
    identity: dict[str, object],
    message: str,
) -> None:
    configuration = TailscaleServeConfiguration(
        executable=tmp_path / "tailscale.exe",
        upstream_port=8787,
        exposure_host="translator.example-tailnet.ts.net",
    )
    commands: list[tuple[str, ...]] = []

    def runner(command: tuple[str, ...]) -> subprocess.CompletedProcess[str]:
        commands.append(command)
        return _completed(command, json.dumps(identity))

    with pytest.raises(TailscaleConfigurationError, match=message):
        configuration.enable(runner)

    assert commands == [configuration.identity_command]


def test_manager_adds_tailscale_serve_from_environment(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    executable = tmp_path / "tailscale.exe"
    executable.touch()
    (tmp_path / ".env").write_text(
        "\n".join(
            (
                "APP_HOST=127.0.0.1",
                "APP_PORT=8787",
                "API_EXPOSURE_HOST=translator.example-tailnet.ts.net",
                f"API_BEARER_TOKEN={'x' * 32}",
                "TAILSCALE_SERVE_ENABLED=true",
                f"TAILSCALE_EXECUTABLE={executable}",
            )
        ),
        encoding="utf-8",
    )
    monkeypatch.delenv("TAILSCALE_SERVE_ENABLED", raising=False)

    def runner(command: tuple[str, ...]) -> subprocess.CompletedProcess[str]:
        assert command[-3:] == ("serve", "status", "--json")
        return _completed(command, "{}")

    manager = BackendProcessManager(tmp_path, tailscale_runner=runner)

    assert manager.serve is not None
    assert ServiceKey.SERVE in manager.processes
    assert manager.processes[ServiceKey.SERVE].state is ProcessState.STOPPED


def test_manager_stop_all_continues_after_serve_error(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    manager = BackendProcessManager(tmp_path)
    manager.processes[ServiceKey.SERVE] = manager.processes[ServiceKey.API]
    stopped: list[ServiceKey] = []

    def stop(key: ServiceKey) -> bool:
        stopped.append(key)
        if key is ServiceKey.SERVE:
            raise TailscaleConfigurationError("conflict")
        return True

    monkeypatch.setattr(manager, "stop", stop)

    with pytest.raises(TailscaleConfigurationError, match="conflict"):
        manager.stop_all()

    assert stopped == [
        ServiceKey.SERVE,
        ServiceKey.API,
        ServiceKey.BRIDGE,
        ServiceKey.LOGIN,
    ]


def test_tailscale_configuration_requires_a_gateway_token(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    executable = tmp_path / "tailscale.exe"
    executable.touch()
    (tmp_path / ".env").write_text(
        "TAILSCALE_SERVE_ENABLED=true\n"
        "APP_HOST=127.0.0.1\n"
        "API_EXPOSURE_HOST=translator.example-tailnet.ts.net\n"
        f"TAILSCALE_EXECUTABLE={executable}\n",
        encoding="utf-8",
    )
    monkeypatch.delenv("API_BEARER_TOKEN", raising=False)

    with pytest.raises(TailscaleConfigurationError, match="API_BEARER_TOKEN"):
        TailscaleServeConfiguration.from_server_dir(tmp_path)


def test_tailscale_configuration_rejects_legacy_proxy_settings(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    (tmp_path / ".env").write_text(
        "VPN_PROXY_DOMAIN=translator.example.test\n",
        encoding="utf-8",
    )
    monkeypatch.delenv("VPN_PROXY_DOMAIN", raising=False)

    with pytest.raises(TailscaleConfigurationError, match="VPN_PROXY_DOMAIN"):
        TailscaleServeConfiguration.from_server_dir(tmp_path)


def _python_process(
    tmp_path: Path,
    code: str,
    *,
    graceful_shutdown: bool = False,
    clock: Callable[[], float] = time.monotonic,
) -> ManagedProcess:
    return ManagedProcess(
        ServiceSpec(
            ServiceKey.API,
            "Test API",
            (sys.executable, "-u", "-c", code),
            graceful_shutdown=graceful_shutdown,
        ),
        tmp_path,
        clock=clock,
    )


def test_unexpected_exit_is_reported(tmp_path: Path) -> None:
    process = _python_process(tmp_path, "import sys; sys.exit(3)")

    try:
        process.start()
        _wait_until(lambda: process.state is ProcessState.FAILED)

        assert process.exited_unexpectedly is True
        assert process.uptime_seconds is None
    finally:
        process.stop()


def test_clean_unrequested_exit_is_unexpected(tmp_path: Path) -> None:
    process = _python_process(tmp_path, "pass")

    try:
        process.start()
        _wait_until(lambda: process.pid is None)

        assert process.state is ProcessState.STOPPED
        assert process.exited_unexpectedly is True
    finally:
        process.stop()


def test_requested_stop_is_not_unexpected(tmp_path: Path) -> None:
    process = _python_process(
        tmp_path, "print('ready'); input()", graceful_shutdown=True
    )

    try:
        process.start()
        _wait_until(lambda: any("ready" in line for line in process.drain_logs()))
    finally:
        process.stop()

    assert process.exited_unexpectedly is False


def test_never_started_process_is_not_unexpected(tmp_path: Path) -> None:
    process = _python_process(tmp_path, "pass")

    assert process.exited_unexpectedly is False
    assert process.uptime_seconds is None


def test_uptime_uses_injected_clock(tmp_path: Path) -> None:
    now = [100.0]
    process = _python_process(
        tmp_path,
        "print('ready'); input()",
        graceful_shutdown=True,
        clock=lambda: now[0],
    )

    try:
        process.start()
        now[0] = 112.5

        assert process.uptime_seconds == 12.5
    finally:
        process.stop()


class _FakeService:
    def __init__(self) -> None:
        self.calls: list[str] = []
        self.state = ProcessState.STOPPED

    def start(self) -> bool:
        self.calls.append("start")
        return True

    def stop(self) -> bool:
        self.calls.append("stop")
        return True

    def log(self, message: str) -> None:
        self.calls.append(f"log:{message}")


def test_manager_tracks_desired_services(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    manager = BackendProcessManager(tmp_path)
    monkeypatch.setitem(manager.processes, ServiceKey.API, _FakeService())

    assert manager.is_desired(ServiceKey.API) is False
    manager.start(ServiceKey.API)
    assert manager.is_desired(ServiceKey.API) is True
    manager.stop(ServiceKey.API)
    assert manager.is_desired(ServiceKey.API) is False


def test_failed_start_is_not_desired(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    manager = BackendProcessManager(tmp_path)
    monkeypatch.setattr(manager, "is_running", lambda key: key is ServiceKey.BRIDGE)

    with pytest.raises(ProcessConflictError):
        manager.start(ServiceKey.LOGIN)

    assert manager.is_desired(ServiceKey.LOGIN) is False


def test_restart_all_only_restarts_desired_services(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    manager = BackendProcessManager(tmp_path)
    api = _FakeService()
    bridge = _FakeService()
    monkeypatch.setitem(manager.processes, ServiceKey.API, api)
    monkeypatch.setitem(manager.processes, ServiceKey.BRIDGE, bridge)

    manager.start(ServiceKey.API)
    manager.restart_all()

    assert api.calls == ["start", "stop", "start"]
    assert bridge.calls == []


def test_serve_refresh_logs_conflict_once(tmp_path: Path) -> None:
    configuration = TailscaleServeConfiguration(
        executable=tmp_path / "tailscale.exe",
        upstream_port=8787,
        exposure_host="translator.example-tailnet.ts.net",
    )
    payload = _serve_status(configuration)
    payload["AllowFunnel"] = {"translator.example-tailnet.ts.net:443": True}

    service = ManagedTailscaleServe(
        ServiceSpec(ServiceKey.SERVE, "Tailscale Serve", configuration.start_command),
        configuration,
        runner=lambda command: _completed(command, json.dumps(payload)),
    )

    assert service.drain_logs() != []
    service.refresh()
    service.refresh()
    assert service.drain_logs() == []
    assert service.exited_unexpectedly is False
    assert service.uptime_seconds is None


BRIDGE_SECRET_KEY = "CHATGPT_WEB_BRIDGE_SECRET"


def _env_secret(server_dir: Path) -> str | None:
    from dotenv import dotenv_values

    return dotenv_values(server_dir / ".env").get(BRIDGE_SECRET_KEY)


def _fake_manager(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> BackendProcessManager:
    monkeypatch.delenv(BRIDGE_SECRET_KEY, raising=False)
    manager = BackendProcessManager(tmp_path)
    for key in (ServiceKey.API, ServiceKey.BRIDGE):
        monkeypatch.setitem(manager.processes, key, _FakeService())
    return manager


@pytest.mark.parametrize("key", [ServiceKey.API, ServiceKey.BRIDGE])
def test_starting_a_service_generates_a_missing_bridge_secret(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, key: ServiceKey
) -> None:
    (tmp_path / ".env").write_text(
        "APP_PORT=8787\nCHATGPT_WEB_BRIDGE_SECRET=\nLOG_LEVEL=info\n", encoding="utf-8"
    )
    manager = _fake_manager(tmp_path, monkeypatch)

    manager.start(key)

    secret = _env_secret(tmp_path)
    assert secret is not None and len(secret) >= 32
    content = (tmp_path / ".env").read_text(encoding="utf-8")
    assert content.count(BRIDGE_SECRET_KEY) == 1
    assert "APP_PORT=8787" in content and "LOG_LEVEL=info" in content


def test_existing_bridge_secret_is_kept(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    (tmp_path / ".env").write_text("CHATGPT_WEB_BRIDGE_SECRET=mine\n", encoding="utf-8")
    manager = _fake_manager(tmp_path, monkeypatch)

    manager.start(ServiceKey.API)
    manager.start(ServiceKey.BRIDGE)

    assert _env_secret(tmp_path) == "mine"


def test_bridge_secret_is_created_without_an_env_file(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    manager = _fake_manager(tmp_path, monkeypatch)

    manager.start(ServiceKey.BRIDGE)

    assert _env_secret(tmp_path)


def test_bridge_secret_from_process_environment_is_not_written(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    manager = _fake_manager(tmp_path, monkeypatch)
    monkeypatch.setenv(BRIDGE_SECRET_KEY, "from-environment")

    manager.start(ServiceKey.API)

    assert not (tmp_path / ".env").exists()


def test_generating_the_secret_restarts_a_running_api(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    manager = _fake_manager(tmp_path, monkeypatch)
    api = manager.processes[ServiceKey.API]
    monkeypatch.setattr(manager, "is_running", lambda key: key is ServiceKey.API)

    manager.start(ServiceKey.BRIDGE)

    # The API read .env before the secret existed and must pick it up.
    assert api.calls == ["stop", "start"]


@pytest.mark.skipif(sys.platform == "win32", reason="POSIX file modes")
def test_created_env_file_is_private(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    manager = _fake_manager(tmp_path, monkeypatch)

    manager.start(ServiceKey.BRIDGE)

    assert (tmp_path / ".env").stat().st_mode & 0o077 == 0


def test_concurrent_starts_generate_exactly_one_bridge_secret(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    import threading

    from app.backend_control import bridge_secret

    monkeypatch.delenv(BRIDGE_SECRET_KEY, raising=False)
    issued: list[str] = []

    def slow_token(_: int) -> str:
        # Widen the read-then-write window so unsynchronized callers overlap.
        time.sleep(0.05)
        token = f"secret-{len(issued)}-" + "x" * 40
        issued.append(token)
        return token

    monkeypatch.setattr(bridge_secret.secrets, "token_urlsafe", slow_token)
    results: list[bool] = []
    threads = [
        threading.Thread(
            target=lambda: results.append(bridge_secret.ensure_bridge_secret(tmp_path))
        )
        for _ in range(6)
    ]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()

    assert results.count(True) == 1
    assert _env_secret(tmp_path) == issued[0]


def test_api_starts_when_the_bridge_secret_cannot_be_written(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    from app.backend_control import bridge_secret

    manager = _fake_manager(tmp_path, monkeypatch)

    def read_only(*_args: object, **_kwargs: object) -> None:
        raise PermissionError("read-only .env")

    monkeypatch.setattr(bridge_secret, "set_key", read_only)

    # The API does not need the bridge secret to serve other providers.
    assert manager.start(ServiceKey.API) is True
    api_calls = manager.processes[ServiceKey.API].calls
    assert api_calls[-1] == "start"
    # The reason reaches the API's log pane, not only stderr.
    assert any("CHATGPT_WEB_BRIDGE_SECRET" in call for call in api_calls)
    # The bridge cannot run without it, so its start fails with a clear reason.
    with pytest.raises(RuntimeError, match="CHATGPT_WEB_BRIDGE_SECRET"):
        manager.start(ServiceKey.BRIDGE)
    assert manager.processes[ServiceKey.BRIDGE].calls == []


def test_start_all_starts_every_service_when_the_bridge_cannot_start(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    from app.backend_control import bridge_secret

    manager = _fake_manager(tmp_path, monkeypatch)
    monkeypatch.setitem(manager.processes, ServiceKey.SERVE, _FakeService())

    def read_only(*_args: object, **_kwargs: object) -> None:
        raise PermissionError("read-only .env")

    monkeypatch.setattr(bridge_secret, "set_key", read_only)

    with pytest.raises(RuntimeError, match="CHATGPT_WEB_BRIDGE_SECRET"):
        manager.start_all()
    # Tailscale Serve still starts so the API stays reachable from the phone.
    assert manager.processes[ServiceKey.SERVE].calls == ["start"]
    assert manager.processes[ServiceKey.API].calls[-1] == "start"
