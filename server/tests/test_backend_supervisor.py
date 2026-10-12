from __future__ import annotations

from dataclasses import dataclass, field

from app.backend_control import ProcessConflictError, ProcessState, ServiceKey
from app.backend_control.supervisor import ServiceSupervisor


@dataclass
class FakeSpec:
    display_name: str


@dataclass
class FakeProcess:
    spec: FakeSpec
    state: ProcessState = ProcessState.STOPPED
    exited_unexpectedly: bool = False
    uptime_seconds: float | None = None


@dataclass
class FakeServe(FakeProcess):
    refresh_result: ProcessState = ProcessState.RUNNING
    refresh_calls: int = 0

    def refresh(self) -> ProcessState:
        self.refresh_calls += 1
        return self.refresh_result


@dataclass
class FakeManager:
    processes: dict[ServiceKey, FakeProcess] = field(default_factory=dict)
    desired: set[ServiceKey] = field(default_factory=set)
    started: list[ServiceKey] = field(default_factory=list)
    fail: dict[ServiceKey, Exception] = field(default_factory=dict)

    def is_desired(self, key: ServiceKey) -> bool:
        return key in self.desired

    def start(self, key: ServiceKey) -> bool:
        self.started.append(key)
        if key in self.fail:
            raise self.fail[key]
        return True


class Clock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now

    def advance(self, seconds: float) -> None:
        self.now += seconds


class Harness:
    def __init__(self, *, with_serve: bool = True) -> None:
        self.clock = Clock()
        self.logs: list[tuple[str, str]] = []
        self.manager = FakeManager()
        self.api = FakeProcess(FakeSpec("API"))
        self.bridge = FakeProcess(FakeSpec("Bridge"))
        self.serve = FakeServe(FakeSpec("Serve"))
        self.manager.processes[ServiceKey.API] = self.api
        self.manager.processes[ServiceKey.BRIDGE] = self.bridge
        if with_serve:
            self.manager.processes[ServiceKey.SERVE] = self.serve
        self.supervisor = ServiceSupervisor(
            self.manager,
            log=lambda source, message: self.logs.append((source, message)),
            clock=self.clock,
        )

    def crash_api(self) -> None:
        self.manager.desired.add(ServiceKey.API)
        self.api.state = ProcessState.FAILED
        self.api.exited_unexpectedly = True
        self.api.uptime_seconds = None

    def messages(self, source: str = "API") -> list[str]:
        return [m for s, m in self.logs if s == source]

    def run_restart(self, delay: float) -> None:
        before = len(self.manager.started)
        self.supervisor.tick()
        assert len(self.manager.started) == before
        self.clock.advance(delay)
        self.supervisor.tick()
        assert len(self.manager.started) == before + 1


def test_crash_loop_backs_off_then_gives_up() -> None:
    h = Harness()
    h.crash_api()

    h.supervisor.tick()
    assert h.messages() == ["異常結束，2 秒後自動重啟（第 1 次）"]
    assert h.manager.started == []
    h.clock.advance(1.9)
    h.supervisor.tick()
    assert h.manager.started == []
    h.clock.advance(0.1)
    h.supervisor.tick()
    assert h.manager.started == [ServiceKey.API]
    assert "正在自動重啟（第 1 次）" in h.messages()

    for index, delay in enumerate((5, 15, 30, 60), start=2):
        h.supervisor.tick()
        assert f"異常結束，{delay} 秒後自動重啟（第 {index} 次）" in h.messages()
        h.clock.advance(delay - 0.1)
        h.supervisor.tick()
        assert len(h.manager.started) == index - 1
        h.clock.advance(0.1)
        h.supervisor.tick()
        assert len(h.manager.started) == index

    assert len(h.manager.started) == 5
    h.supervisor.tick()
    give_up = "已連續自動重啟 5 次仍失敗，停止重試；請查看日誌後手動啟動"
    assert h.supervisor.gave_up(ServiceKey.API) is True
    assert h.messages().count(give_up) == 1

    for _ in range(10):
        h.clock.advance(600)
        h.supervisor.tick()
    assert len(h.manager.started) == 5
    assert h.messages().count(give_up) == 1


def _two_restarts(h: Harness) -> None:
    h.crash_api()
    h.run_restart(2.0)
    h.run_restart(5.0)


def _recover_then_crash(h: Harness, uptime: float) -> None:
    h.api.state = ProcessState.RUNNING
    h.api.exited_unexpectedly = False
    h.api.uptime_seconds = uptime
    h.supervisor.tick()
    h.api.state = ProcessState.FAILED
    h.api.exited_unexpectedly = True
    h.api.uptime_seconds = None
    h.supervisor.tick()


def test_stable_uptime_resets_attempts() -> None:
    h = Harness()
    _two_restarts(h)
    _recover_then_crash(h, 60.0)
    assert h.messages()[-1] == "異常結束，2 秒後自動重啟（第 1 次）"


def test_short_uptime_does_not_reset_attempts() -> None:
    h = Harness()
    _two_restarts(h)
    _recover_then_crash(h, 59.0)
    assert h.messages()[-1] == "異常結束，15 秒後自動重啟（第 3 次）"


def test_stopped_service_is_never_restarted() -> None:
    h = Harness()
    h.api.state = ProcessState.FAILED
    h.api.exited_unexpectedly = True
    for _ in range(5):
        h.supervisor.tick()
        h.clock.advance(1000)
    assert h.manager.started == []
    assert h.logs == []


def test_manual_start_clears_give_up() -> None:
    h = Harness()
    h.crash_api()
    for delay in (2.0, 5.0, 15.0, 30.0, 60.0):
        h.run_restart(delay)
    h.supervisor.tick()
    assert h.supervisor.gave_up(ServiceKey.API) is True
    h.api.state = ProcessState.RUNNING
    h.api.exited_unexpectedly = False
    h.api.uptime_seconds = 1.0
    h.supervisor.tick()
    assert h.supervisor.gave_up(ServiceKey.API) is False


def test_disabled_supervisor_does_not_restart() -> None:
    h = Harness()
    h.crash_api()
    h.supervisor.enabled = False
    h.supervisor.tick()
    h.clock.advance(100)
    h.supervisor.tick()
    assert h.manager.started == []
    assert h.logs == []
    h.supervisor.enabled = True
    h.supervisor.tick()
    assert h.messages() == ["異常結束，2 秒後自動重啟（第 1 次）"]


def test_start_failure_does_not_abort_tick() -> None:
    h = Harness()
    h.crash_api()
    h.manager.desired.add(ServiceKey.BRIDGE)
    h.bridge.state = ProcessState.FAILED
    h.bridge.exited_unexpectedly = True
    h.manager.fail[ServiceKey.BRIDGE] = ProcessConflictError("x")
    h.supervisor.tick()
    h.clock.advance(2.0)
    h.supervisor.tick()
    assert ServiceKey.API in h.manager.started
    assert ServiceKey.BRIDGE in h.manager.started
    assert "自動重啟失敗：x" in h.messages("Bridge")


def test_restart_pending_reflects_schedule() -> None:
    h = Harness()
    h.crash_api()
    assert h.supervisor.restart_pending(ServiceKey.API) is False
    h.supervisor.tick()
    assert h.supervisor.restart_pending(ServiceKey.API) is True
    h.clock.advance(2.0)
    h.supervisor.tick()
    assert h.supervisor.restart_pending(ServiceKey.API) is False


def test_serve_is_recreated_when_it_disappears() -> None:
    h = Harness()
    h.manager.desired.add(ServiceKey.SERVE)
    h.serve.refresh_result = ProcessState.STOPPED
    h.supervisor.tick()
    assert h.manager.started == [ServiceKey.SERVE]
    assert "Tailscale Serve 設定已消失，正在重新建立" in h.messages("Serve")
    h.clock.advance(29.0)
    h.supervisor.tick()
    assert h.serve.refresh_calls == 1
    h.clock.advance(1.0)
    h.supervisor.tick()
    assert h.serve.refresh_calls == 2


def test_serve_recreate_failure_is_logged() -> None:
    h = Harness()
    h.manager.desired.add(ServiceKey.SERVE)
    h.serve.refresh_result = ProcessState.STOPPED
    h.manager.fail[ServiceKey.SERVE] = ProcessConflictError("busy")
    h.supervisor.tick()
    assert "重新建立 Tailscale Serve 失敗：busy" in h.messages("Serve")


def test_serve_conflict_is_left_alone() -> None:
    h = Harness()
    h.manager.desired.add(ServiceKey.SERVE)
    h.serve.refresh_result = ProcessState.FAILED
    h.supervisor.tick()
    assert h.manager.started == []


def test_serve_is_refreshed_but_not_recreated_when_disabled() -> None:
    h = Harness()
    h.manager.desired.add(ServiceKey.SERVE)
    h.serve.refresh_result = ProcessState.STOPPED
    h.supervisor.enabled = False
    h.supervisor.tick()
    assert h.serve.refresh_calls == 1
    assert h.manager.started == []


def test_manager_without_serve_is_supported() -> None:
    h = Harness(with_serve=False)
    h.manager.desired.add(ServiceKey.SERVE)
    h.supervisor.tick()
    assert h.manager.started == []
