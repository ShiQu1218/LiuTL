from __future__ import annotations

import os
import signal
import subprocess
import sys
import threading
from collections.abc import Mapping
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from queue import Empty, Queue

from .proxy import CaddyProxyConfiguration


class ServiceKey(StrEnum):
    API = "api"
    BRIDGE = "bridge"
    PROXY = "proxy"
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
    ) -> None:
        self.spec = spec
        self.cwd = cwd
        self._environment = dict(environment) if environment is not None else None
        self._process: subprocess.Popen[str] | None = None
        self._requested_stop = False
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


class BackendProcessManager:
    """Coordinate the API, browser bridge, and one-shot login process."""

    def __init__(
        self,
        server_dir: Path,
        *,
        python_executable: str | None = None,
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
        self.server_dir = server_dir.resolve()
        self.proxy = CaddyProxyConfiguration.from_server_dir(self.server_dir)
        self._proxy_environment: Mapping[str, str] | None = None
        if self.proxy is not None:
            self.proxy.require_executable()
            self.proxy.prepare_caddyfile()
            self._proxy_environment = self.proxy.environment()
            specs.insert(
                2,
                ServiceSpec(
                    ServiceKey.PROXY,
                    "VPN HTTPS Proxy",
                    self.proxy.command,
                ),
            )
        self.processes = {}
        for spec in specs:
            environment = (
                self._proxy_environment if spec.key is ServiceKey.PROXY else None
            )
            self.processes[spec.key] = ManagedProcess(
                spec,
                self.server_dir,
                environment=environment,
            )

    def start(self, key: ServiceKey) -> bool:
        if key is ServiceKey.BRIDGE and self.is_running(ServiceKey.LOGIN):
            raise ProcessConflictError("ChatGPT 登入視窗仍在執行，請先完成登入")
        if key is ServiceKey.LOGIN and self.is_running(ServiceKey.BRIDGE):
            raise ProcessConflictError("請先停止 ChatGPT Web Bridge 再開啟登入視窗")
        return self.processes[key].start()

    def stop(self, key: ServiceKey) -> bool:
        return self.processes[key].stop()

    def start_all(self) -> None:
        if ServiceKey.PROXY in self.processes:
            self.start(ServiceKey.PROXY)
        self.start(ServiceKey.BRIDGE)
        self.start(ServiceKey.API)

    def stop_all(self) -> None:
        for key in (
            ServiceKey.API,
            ServiceKey.BRIDGE,
            ServiceKey.PROXY,
            ServiceKey.LOGIN,
        ):
            if key in self.processes:
                self.stop(key)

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
