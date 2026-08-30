from __future__ import annotations

import sys
import time
from collections.abc import Callable
from pathlib import Path

import pytest

from app.backend_control import (
    BackendProcessManager,
    ManagedProcess,
    ProcessConflictError,
    ProcessState,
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
