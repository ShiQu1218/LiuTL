from __future__ import annotations

import time
from collections.abc import Callable, Mapping
from contextlib import suppress
from dataclasses import dataclass
from typing import Protocol, cast

from .processes import ProcessState, ServiceKey

SUPERVISED_KEYS = (ServiceKey.API, ServiceKey.BRIDGE)


class _Spec(Protocol):
    @property
    def display_name(self) -> str: ...


class _Process(Protocol):
    @property
    def spec(self) -> _Spec: ...

    @property
    def state(self) -> ProcessState: ...

    @property
    def exited_unexpectedly(self) -> bool: ...

    @property
    def uptime_seconds(self) -> float | None: ...


class _Serve(_Process, Protocol):
    def refresh(self) -> ProcessState: ...


class _Manager(Protocol):
    @property
    def processes(self) -> Mapping[ServiceKey, _Process]: ...

    def is_desired(self, key: ServiceKey) -> bool: ...

    def start(self, key: ServiceKey) -> bool: ...


@dataclass(frozen=True, slots=True)
class RestartPolicy:
    delays_seconds: tuple[float, ...] = (2.0, 5.0, 15.0, 30.0, 60.0)
    stable_seconds: float = 60.0
    serve_interval_seconds: float = 30.0


DEFAULT_POLICY = RestartPolicy()


@dataclass(slots=True)
class _Record:
    attempts: int = 0
    due_at: float | None = None
    gave_up: bool = False


class ServiceSupervisor:
    def __init__(
        self,
        manager: _Manager,
        *,
        log: Callable[[str, str], None],
        policy: RestartPolicy = DEFAULT_POLICY,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._manager = manager
        self._log = log
        self._policy = policy
        self._clock = clock
        self._records = {key: _Record() for key in SUPERVISED_KEYS}
        self._next_serve_check: float | None = None
        self.enabled = True

    def gave_up(self, key: ServiceKey) -> bool:
        record = self._records.get(key)
        return record is not None and record.gave_up

    def restart_pending(self, key: ServiceKey) -> bool:
        record = self._records.get(key)
        return record is not None and record.due_at is not None

    def tick(self) -> None:
        now = self._clock()
        for key in SUPERVISED_KEYS:
            with suppress(Exception):  # tick must never raise
                self._supervise(key, now)
        with suppress(Exception):
            self._supervise_serve(now)

    def _supervise(self, key: ServiceKey, now: float) -> None:
        process = self._manager.processes.get(key)
        if process is None:
            return
        record = self._records[key]
        if not self._manager.is_desired(key):
            self._records[key] = _Record()
            return
        if process.state is ProcessState.RUNNING:
            record.due_at = None
            record.gave_up = False
            uptime = process.uptime_seconds
            if uptime is not None and uptime >= self._policy.stable_seconds:
                record.attempts = 0
            return
        if not (process.exited_unexpectedly and self.enabled):
            return
        if record.gave_up:
            return
        source = process.spec.display_name
        delays = self._policy.delays_seconds
        if record.due_at is None:
            if record.attempts >= len(delays):
                record.gave_up = True
                self._log(
                    source,
                    f"已連續自動重啟 {len(delays)} 次仍失敗，停止重試；請查看日誌後手動啟動",
                )
                return
            delay = delays[record.attempts]
            record.due_at = now + delay
            self._log(
                source,
                f"異常結束，{int(delay)} 秒後自動重啟（第 {record.attempts + 1} 次）",
            )
            return
        if now < record.due_at:
            return
        record.attempts += 1
        record.due_at = None
        self._log(source, f"正在自動重啟（第 {record.attempts} 次）")
        try:
            self._manager.start(key)
        except Exception as error:  # noqa: BLE001 - restart failure is only logged
            self._log(source, f"自動重啟失敗：{error}")

    def _supervise_serve(self, now: float) -> None:
        process = self._manager.processes.get(ServiceKey.SERVE)
        if process is None:
            return
        if self._next_serve_check is not None and now < self._next_serve_check:
            return
        self._next_serve_check = now + self._policy.serve_interval_seconds
        state = cast(_Serve, process).refresh()
        if not (
            self._manager.is_desired(ServiceKey.SERVE)
            and self.enabled
            and state is ProcessState.STOPPED
        ):
            return
        source = process.spec.display_name
        self._log(source, "Tailscale Serve 設定已消失，正在重新建立")
        try:
            self._manager.start(ServiceKey.SERVE)
        except Exception as error:  # noqa: BLE001 - recreate failure is only logged
            self._log(source, f"重新建立 Tailscale Serve 失敗：{error}")
