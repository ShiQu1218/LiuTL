from __future__ import annotations

import os
import signal
import subprocess
import sys
import threading
import time
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from queue import Empty, Queue

from .bridge_secret import ensure_bridge_secret
from .tailscale import (
    CommandRunner,
    ServeConfigurationState,
    TailscaleConfigurationError,
    TailscaleServeConfiguration,
)


class ServiceKey(StrEnum):
    API = "api"
    BRIDGE = "bridge"
    SERVE = "serve"
    LOGIN = "login"


class ProcessState(StrEnum):
    STOPPED = "stopped"
    RUNNING = "running"
    FAILED = "failed"


class ProcessConflictError(RuntimeError):
    """Raised when two processes would compete for the same browser profile."""


@dataclass(frozen=True, slots=True)
class ServiceSpec:
    key: ServiceKey
    display_name: str
    command: tuple[str, ...]
    graceful_shutdown: bool = False


class ManagedProcess:
    """Own one child process and expose non-blocking output/status inspection."""

    def __init__(
        self,
        spec: ServiceSpec,
        cwd: Path,
        *,
        environment: Mapping[str, str] | None = None,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.spec = spec
        self.cwd = cwd
        self._environment = dict(environment) if environment is not None else None
        self._process: subprocess.Popen[str] | None = None
        self._requested_stop = False
        self._clock = clock
        self._started_at: float | None = None
        self._logs: Queue[str] = Queue()
        self._lock = threading.Lock()

    @property
    def pid(self) -> int | None:
        process = self._process
        if process is None or process.poll() is not None:
            return None
        return process.pid

    @property
    def state(self) -> ProcessState:
        process = self._process
        if process is None:
            return ProcessState.STOPPED
        exit_code = process.poll()
        if exit_code is None:
            return ProcessState.RUNNING
        if self._requested_stop or exit_code == 0:
            return ProcessState.STOPPED
        return ProcessState.FAILED

    @property
    def exited_unexpectedly(self) -> bool:
        process = self._process
        if process is None or process.poll() is None:
            return False
        return not self._requested_stop

    @property
    def uptime_seconds(self) -> float | None:
        started_at = self._started_at
        if started_at is None or self.state is not ProcessState.RUNNING:
            return None
        return self._clock() - started_at

    def start(self) -> bool:
        with self._lock:
            if self.state is ProcessState.RUNNING:
                return False
            self._requested_stop = False
            creationflags = 0
            if os.name == "nt":
                creationflags = (
                    subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.CREATE_NO_WINDOW
                )
            process = subprocess.Popen(
                self.spec.command,
                cwd=self.cwd,
                stdin=(
                    subprocess.PIPE
                    if self.spec.graceful_shutdown
                    else subprocess.DEVNULL
                ),
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                encoding="utf-8",
                errors="replace",
                bufsize=1,
                creationflags=creationflags,
                start_new_session=os.name != "nt",
                env=self._environment,
            )
            self._process = process
            self._started_at = self._clock()
            self._logs.put(f"已啟動（PID {process.pid}）")
            reader = threading.Thread(
                target=self._read_output,
                args=(process,),
                name=f"{self.spec.key}-output",
                daemon=True,
            )
            reader.start()
            return True

    def stop(self, timeout_seconds: float = 8.0) -> bool:
        with self._lock:
            process = self._process
            if process is None or process.poll() is not None:
                return False
            self._requested_stop = True

        if self.spec.graceful_shutdown and process.stdin is not None:
            try:
                process.stdin.write("stop\n")
                process.stdin.flush()
                process.wait(timeout=timeout_seconds)
                self._logs.put("已停止")
                return True
            except (BrokenPipeError, OSError, subprocess.TimeoutExpired):
                pass

        self._terminate_tree(process, timeout_seconds)
        self._logs.put("已停止")
        return True

    def log(self, message: str) -> None:
        self._logs.put(message)

    def drain_logs(self) -> list[str]:
        lines: list[str] = []
        while True:
            try:
                lines.append(self._logs.get_nowait())
            except Empty:
                return lines

    def _read_output(self, process: subprocess.Popen[str]) -> None:
        stream = process.stdout
        if stream is not None:
            for line in stream:
                cleaned = line.rstrip("\r\n")
                if cleaned:
                    self._logs.put(cleaned)
            stream.close()
        exit_code = process.wait()
        if not self._requested_stop:
            if exit_code == 0:
                self._logs.put("程序已結束")
            else:
                self._logs.put(f"程序異常結束（exit code {exit_code}）")

    @staticmethod
    def _terminate_tree(process: subprocess.Popen[str], timeout_seconds: float) -> None:
        if process.poll() is not None:
            return
        if os.name == "nt":
            subprocess.run(
                ["taskkill", "/PID", str(process.pid), "/T", "/F"],
                check=False,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                timeout=timeout_seconds,
            )
        else:
            try:
                _kill_process_group(process.pid, signal.SIGTERM)
            except ProcessLookupError:
                return
        try:
            process.wait(timeout=timeout_seconds)
        except subprocess.TimeoutExpired:
            if os.name == "nt":
                process.kill()
            else:
                try:
                    _kill_process_group(
                        process.pid,
                        getattr(signal, "SIGKILL", signal.SIGTERM),
                    )
                except ProcessLookupError:
                    return
            process.wait(timeout=timeout_seconds)
        except ProcessLookupError:
            return


class ManagedTailscaleServe:
    """Manage the daemon-owned persistent Tailscale Serve configuration."""

    def __init__(
        self,
        spec: ServiceSpec,
        configuration: TailscaleServeConfiguration,
        *,
        runner: CommandRunner | None = None,
    ) -> None:
        self.spec = spec
        self.configuration = configuration
        self._runner = runner
        self._logs: Queue[str] = Queue()
        self._lock = threading.RLock()
        self._state = ProcessState.STOPPED
        self._last_refresh: tuple[ProcessState, str] | None = None
        self.refresh()

    @property
    def pid(self) -> int | None:
        return None

    @property
    def exited_unexpectedly(self) -> bool:
        return False

    @property
    def uptime_seconds(self) -> float | None:
        return None

    @property
    def state(self) -> ProcessState:
        return self._state

    def refresh(self) -> ProcessState:
        with self._lock:
            message = ""
            try:
                state = self.configuration.inspect(self._runner)
            except TailscaleConfigurationError as error:
                self._state = ProcessState.FAILED
                message = str(error)
            else:
                if state is ServeConfigurationState.CONFLICT:
                    self._state = ProcessState.FAILED
                    message = "此節點已有非本專案的 Tailscale Serve 設定，請先確認用途"
                elif state is ServeConfigurationState.RUNNING:
                    self._state = ProcessState.RUNNING
                else:
                    self._state = ProcessState.STOPPED
            result = (self._state, message)
            if message and result != self._last_refresh:
                self._logs.put(message)
            self._last_refresh = result
            return self._state

    def start(self) -> bool:
        with self._lock:
            if self.refresh() is ProcessState.RUNNING:
                return False
            lines = self.configuration.enable(self._runner)
            self._state = ProcessState.RUNNING
            for line in lines:
                self._logs.put(line)
            return True

    def stop(self, timeout_seconds: float = 8.0) -> bool:
        del timeout_seconds
        with self._lock:
            if self.refresh() is ProcessState.STOPPED:
                return False
            lines = self.configuration.disable(self._runner)
            self._state = ProcessState.STOPPED
            for line in lines:
                self._logs.put(line)
            return True

    def drain_logs(self) -> list[str]:
        lines: list[str] = []
        while True:
            try:
                lines.append(self._logs.get_nowait())
            except Empty:
                return lines


class BackendProcessManager:
    """Coordinate the API, Tailscale Serve, browser bridge, and login process."""

    def __init__(
        self,
        server_dir: Path,
        *,
        python_executable: str | None = None,
        tailscale_runner: CommandRunner | None = None,
    ) -> None:
        executable = python_executable or sys.executable
        specs: list[ServiceSpec] = [
            ServiceSpec(
                ServiceKey.API,
                "翻譯 API",
                (
                    executable,
                    "-u",
                    "-m",
                    "app.backend_control.worker",
                    "api",
                ),
                graceful_shutdown=True,
            ),
            ServiceSpec(
                ServiceKey.BRIDGE,
                "ChatGPT Web Bridge",
                (
                    executable,
                    "-u",
                    "-m",
                    "app.backend_control.worker",
                    "bridge",
                ),
                graceful_shutdown=True,
            ),
            ServiceSpec(
                ServiceKey.LOGIN,
                "ChatGPT 登入",
                (
                    executable,
                    "-u",
                    "-m",
                    "app.chatgpt_web_bridge",
                    "login",
                ),
            ),
        ]
        self._desired: set[ServiceKey] = set()
        self.server_dir = server_dir.resolve()
        self.serve = TailscaleServeConfiguration.from_server_dir(self.server_dir)
        self.processes: dict[ServiceKey, ManagedProcess | ManagedTailscaleServe] = {}
        for spec in specs:
            self.processes[spec.key] = ManagedProcess(
                spec,
                self.server_dir,
            )
        if self.serve is not None:
            serve_spec = ServiceSpec(
                ServiceKey.SERVE,
                "Tailscale Serve",
                self.serve.start_command,
            )
            self.processes[ServiceKey.SERVE] = ManagedTailscaleServe(
                serve_spec,
                self.serve,
                runner=tailscale_runner,
            )

    def start(self, key: ServiceKey) -> bool:
        if key is ServiceKey.BRIDGE and self.is_running(ServiceKey.LOGIN):
            raise ProcessConflictError("ChatGPT 登入視窗仍在執行，請先完成登入")
        if key is ServiceKey.LOGIN and self.is_running(ServiceKey.BRIDGE):
            raise ProcessConflictError("請先停止 ChatGPT Web Bridge 再開啟登入視窗")
        if key in (ServiceKey.API, ServiceKey.BRIDGE) and self._ensure_bridge_secret(key):
            # A running API read .env before the secret existed.
            if key is ServiceKey.BRIDGE and self.is_running(ServiceKey.API):
                self.restart(ServiceKey.API)
        started = self.processes[key].start()
        self._desired.add(key)
        return started

    def _ensure_bridge_secret(self, key: ServiceKey) -> bool:
        try:
            return ensure_bridge_secret(self.server_dir)
        except (OSError, ValueError) as error:  # ValueError: .env is not UTF-8
            if key is ServiceKey.BRIDGE:
                raise RuntimeError(
                    f"Cannot write CHATGPT_WEB_BRIDGE_SECRET to server/.env: {error}"
                ) from error
            # The API serves every other provider without it; only ChatGPT Web
            # stays unavailable, and starting the bridge reports why.
            self.processes[key].log(
                f"CHATGPT_WEB_BRIDGE_SECRET not written ({error}); ChatGPT Web is unavailable"
            )
            return False

    def stop(self, key: ServiceKey) -> bool:
        self._desired.discard(key)
        return self.processes[key].stop()

    def is_desired(self, key: ServiceKey) -> bool:
        return key in self._desired

    def restart(self, key: ServiceKey) -> None:
        self.stop(key)
        self.start(key)

    def restart_all(self) -> None:
        for key in (ServiceKey.API, ServiceKey.BRIDGE):
            if self.is_desired(key):
                self.restart(key)

    def start_all(self) -> None:
        # One service failing to start (e.g. the bridge without a secret) must
        # not keep the others, notably Tailscale Serve for the API, down.
        first_error: Exception | None = None
        for key in (ServiceKey.API, ServiceKey.BRIDGE, ServiceKey.SERVE):
            if key in self.processes:
                try:
                    self.start(key)
                except Exception as error:  # noqa: BLE001 - start remaining services
                    if first_error is None:
                        first_error = error
        if first_error is not None:
            raise first_error

    def stop_all(self) -> None:
        first_error: Exception | None = None
        for key in (
            ServiceKey.SERVE,
            ServiceKey.API,
            ServiceKey.BRIDGE,
            ServiceKey.LOGIN,
        ):
            if key in self.processes:
                try:
                    self.stop(key)
                except Exception as error:  # noqa: BLE001 - stop remaining services
                    if first_error is None:
                        first_error = error
        if first_error is not None:
            raise first_error

    def is_running(self, key: ServiceKey) -> bool:
        return self.processes[key].state is ProcessState.RUNNING

    def any_running(self) -> bool:
        return any(
            process.state is ProcessState.RUNNING for process in self.processes.values()
        )


def _kill_process_group(pid: int, signal_number: int) -> None:
    get_process_group = getattr(os, "getpgid", None)
    kill_process_group = getattr(os, "killpg", None)
    if get_process_group is None or kill_process_group is None:
        raise ProcessLookupError(pid)
    kill_process_group(get_process_group(pid), signal_number)
