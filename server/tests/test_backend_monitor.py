from __future__ import annotations

import threading

import pytest

from app.backend_control import monitor as monitor_module
from app.backend_control.health import HealthLevel, ServiceHealth, ServicePorts
from app.backend_control.monitor import BackendMonitor, lines_to_trim, status_text
from app.backend_control.processes import ProcessState, ServiceKey


def test_status_text_rows() -> None:
    running, stopped, failed = ProcessState.RUNNING, ProcessState.STOPPED, ProcessState.FAILED
    assert status_text(running, 42, restart_pending=False, gave_up=False) == "執行中 · 42"
    assert status_text(running, None, restart_pending=False, gave_up=False) == "執行中"
    assert status_text(failed, None, restart_pending=False, gave_up=True) == "已停止自動重啟"
    assert status_text(failed, None, restart_pending=True, gave_up=False) == "等待自動重啟"
    assert status_text(failed, None, restart_pending=False, gave_up=False) == "異常結束"
    assert status_text(stopped, None, restart_pending=False, gave_up=False) == "已停止"
    assert status_text(failed, None, restart_pending=True, gave_up=True) == "已停止自動重啟"


def test_lines_to_trim() -> None:
    assert lines_to_trim(1999) == 0
    assert lines_to_trim(2000) == 0
    assert lines_to_trim(2001) == 1
    assert lines_to_trim(2500) == 500
    assert lines_to_trim(5, max_lines=3) == 2


class FakeProcess:
    def __init__(self, state: ProcessState) -> None:
        self.state = state


class FakeManager:
    def __init__(self, states: dict[ServiceKey, ProcessState]) -> None:
        self.processes = {key: FakeProcess(state) for key, state in states.items()}


class FakeSupervisor:
    def __init__(self, fail: bool = False, ticks_to_signal: int = 2) -> None:
        self.ticks = 0
        self.fail = fail
        self.threads: set[threading.Thread] = set()
        self._ticks_to_signal = ticks_to_signal
        self.ticked_enough = threading.Event()

    def tick(self) -> None:
        self.ticks += 1
        self.threads.add(threading.current_thread())
        if self.ticks >= self._ticks_to_signal:
            self.ticked_enough.set()
        if self.fail:
            raise RuntimeError("boom")


class Clock:
    def __init__(self) -> None:
        self.now = 100.0

    def __call__(self) -> float:
        return self.now


OK = ServiceHealth(HealthLevel.OK, "正常")


def _make(
    supervisor: FakeSupervisor,
    events: list[tuple[ServiceKey, ServiceHealth | None]],
    clock: Clock | None = None,
    api_probe: object = None,
) -> BackendMonitor:
    manager = FakeManager({ServiceKey.API: ProcessState.RUNNING, ServiceKey.BRIDGE: ProcessState.STOPPED})

    def default_probe(port: int) -> ServiceHealth:
        return OK

    def api(port: int) -> ServiceHealth:
        if callable(api_probe):
            result = api_probe(port)
            assert isinstance(result, ServiceHealth)
            return result
        return default_probe(port)

    return BackendMonitor(
        manager,
        supervisor,
        ServicePorts(api=1, bridge=2),
        on_health=lambda key, health: events.append((key, health)),
        probes={ServiceKey.API: api, ServiceKey.BRIDGE: default_probe},
        clock=clock or Clock(),
    )


def test_run_once_ticks_supervisor_every_call() -> None:
    supervisor = FakeSupervisor()
    monitor = _make(supervisor, [])
    for _ in range(3):
        monitor.run_once()
    assert supervisor.ticks == 3


def test_health_is_probed_immediately_then_every_five_seconds() -> None:
    clock = Clock()
    events: list[tuple[ServiceKey, ServiceHealth | None]] = []
    monitor = _make(FakeSupervisor(), events, clock)
    monitor.run_once()
    assert events == [(ServiceKey.API, OK), (ServiceKey.BRIDGE, None)]
    clock.now += 4.9
    monitor.run_once()
    assert len(events) == 2
    clock.now += 0.1
    monitor.run_once()
    assert events[2:] == [(ServiceKey.API, OK), (ServiceKey.BRIDGE, None)]


def test_probe_failure_becomes_down() -> None:
    events: list[tuple[ServiceKey, ServiceHealth | None]] = []

    def failing(port: int) -> ServiceHealth:
        raise RuntimeError("nope")

    monitor = _make(FakeSupervisor(), events, api_probe=failing)
    monitor.run_once()
    assert events[0] == (ServiceKey.API, ServiceHealth(HealthLevel.DOWN, "沒有回應"))


def test_supervisor_failure_does_not_stop_probing() -> None:
    events: list[tuple[ServiceKey, ServiceHealth | None]] = []
    monitor = _make(FakeSupervisor(fail=True), events)
    monitor.run_once()
    assert (ServiceKey.API, OK) in events


def test_start_and_stop_run_in_background(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(monitor_module, "TICK_INTERVAL_SECONDS", 0.01)
    supervisor = FakeSupervisor()
    monitor = _make(supervisor, [])
    monitor.start()
    assert supervisor.ticked_enough.wait(timeout=10)
    monitor.stop()
    # stop() joins the loop thread, so once it returns no further tick can happen.
    assert supervisor.threads
    assert not any(thread.is_alive() for thread in supervisor.threads)
    assert threading.current_thread() not in supervisor.threads
    monitor.stop()
