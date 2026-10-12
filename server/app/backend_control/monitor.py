from __future__ import annotations

import threading
import time
from collections.abc import Callable, Mapping
from contextlib import suppress
from typing import Protocol

from .health import HealthLevel, ServiceHealth, ServicePorts, probe_api, probe_bridge
from .processes import ProcessState, ServiceKey

HEALTH_INTERVAL_SECONDS = 5.0
TICK_INTERVAL_SECONDS = 1.0
MAX_LOG_LINES = 2_000

PROBED_KEYS = (ServiceKey.API, ServiceKey.BRIDGE)


class _Process(Protocol):
    @property
    def state(self) -> ProcessState: ...


class _Manager(Protocol):
    @property
    def processes(self) -> Mapping[ServiceKey, _Process]: ...


class _Supervisor(Protocol):
    def tick(self) -> None: ...


def status_text(
    state: ProcessState, pid: int | None, *, restart_pending: bool, gave_up: bool
) -> str:
    if state is ProcessState.RUNNING:
        return f"執行中 · {pid}" if pid is not None else "執行中"
    if gave_up:
        return "已停止自動重啟"
    if restart_pending:
        return "等待自動重啟"
    if state is ProcessState.FAILED:
        return "異常結束"
    return "已停止"


def lines_to_trim(current_lines: int, max_lines: int = MAX_LOG_LINES) -> int:
    return max(0, current_lines - max_lines)


class BackendMonitor:
    def __init__(
        self,
        manager: _Manager,
        supervisor: _Supervisor,
        ports: ServicePorts,
        *,
        on_health: Callable[[ServiceKey, ServiceHealth | None], None],
        probes: Mapping[ServiceKey, Callable[[int], ServiceHealth]] | None = None,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._manager = manager
        self._supervisor = supervisor
        self._on_health = on_health
        self._clock = clock
        self._targets: dict[ServiceKey, tuple[int, Callable[[int], ServiceHealth]]] = {}
        chosen = probes or {}
        self._targets[ServiceKey.API] = (ports.api, chosen.get(ServiceKey.API, probe_api))
        self._targets[ServiceKey.BRIDGE] = (
            ports.bridge,
            chosen.get(ServiceKey.BRIDGE, probe_bridge),
        )
        self._next_probe: float | None = None
        self._stop_event = threading.Event()
        self._thread: threading.Thread | None = None

    def run_once(self) -> None:
        with suppress(Exception):  # the monitor loop must survive
            self._supervisor.tick()
        with suppress(Exception):
            self._probe_if_due()

    def _probe_if_due(self) -> None:
        now = self._clock()
        if self._next_probe is not None and now < self._next_probe:
            return
        self._next_probe = now + HEALTH_INTERVAL_SECONDS
        for key in PROBED_KEYS:
            process = self._manager.processes.get(key)
            if process is None or process.state is not ProcessState.RUNNING:
                self._on_health(key, None)
                continue
            port, probe = self._targets[key]
            try:
                health: ServiceHealth = probe(port)
            except Exception:  # noqa: BLE001 - probe failure means no response
                health = ServiceHealth(HealthLevel.DOWN, "沒有回應")
            self._on_health(key, health)

    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._stop_event.clear()
        self._thread = threading.Thread(
            target=self._loop, name="backend-control-monitor", daemon=True
        )
        self._thread.start()

    def stop(self, timeout_seconds: float = 3.0) -> None:
        self._stop_event.set()
        thread = self._thread
        if thread is not None and thread is not threading.current_thread():
            thread.join(timeout_seconds)

    def _loop(self) -> None:
        while not self._stop_event.is_set():
            self.run_once()
            self._stop_event.wait(TICK_INTERVAL_SECONDS)
