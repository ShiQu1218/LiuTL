from __future__ import annotations

import os
import subprocess
import sys
import threading
import webbrowser
from collections.abc import Callable
from datetime import UTC, datetime
from functools import partial
from pathlib import Path
from queue import Empty, Queue
from tkinter import (
    BOTH,
    END,
    LEFT,
    RIGHT,
    BooleanVar,
    StringVar,
    Tk,
    X,
    messagebox,
    scrolledtext,
    ttk,
)

from .health import HealthLevel, ServiceHealth, load_service_ports
from .logfile import create_log_writer
from .monitor import BackendMonitor, lines_to_trim, status_text
from .preferences import ControlPreferences, load_preferences, save_preferences
from .processes import BackendProcessManager, ProcessState, ServiceKey
from .supervisor import ServiceSupervisor
from .tailscale import TailscaleAuthorizationRequired, TailscaleConfigurationError

STATE_STYLES = {
    ProcessState.STOPPED: "Stopped.TLabel",
    ProcessState.RUNNING: "Running.TLabel",
    ProcessState.FAILED: "Failed.TLabel",
}

HEALTH_STYLES = {
    HealthLevel.OK: "Running.TLabel",
    HealthLevel.DEGRADED: "Warning.TLabel",
    HealthLevel.DOWN: "Failed.TLabel",
}


class BackendControlWindow:
    def __init__(self, root: Tk, server_dir: Path) -> None:
        self.root = root
        self.server_dir = server_dir
        self.manager = BackendProcessManager(server_dir)
        self._ui_logs: Queue[tuple[str, str]] = Queue()
        self._health_updates: Queue[tuple[ServiceKey, ServiceHealth | None]] = Queue()
        self._write_log = create_log_writer(server_dir)
        self._preferences = load_preferences(server_dir)
        self._auto_start_var = BooleanVar(value=self._preferences.auto_start)
        self._auto_restart_var = BooleanVar(value=self._preferences.auto_restart)
        self.supervisor = ServiceSupervisor(
            self.manager,
            log=lambda source, message: self._ui_logs.put((source, message)),
        )
        self.supervisor.enabled = self._preferences.auto_restart
        self._monitor = BackendMonitor(
            self.manager,
            self.supervisor,
            load_service_ports(server_dir),
            on_health=lambda key, health: self._health_updates.put((key, health)),
        )
        self._busy = BooleanVar(value=False)
        self._action_done = threading.Event()
        self._close_ready = threading.Event()
        self._closing = False
        self._status_vars = {
            ServiceKey.API: StringVar(value="已停止"),
            ServiceKey.BRIDGE: StringVar(value="已停止"),
        }
        if ServiceKey.SERVE in self.manager.processes:
            self._status_vars[ServiceKey.SERVE] = StringVar(value="已停止")
        self._health_vars = {key: StringVar(value="") for key in self._status_vars}
        self._health_labels: dict[ServiceKey, ttk.Label] = {}
        self._status_labels: dict[ServiceKey, ttk.Label] = {}
        self._start_buttons: dict[ServiceKey, ttk.Button] = {}
        self._stop_buttons: dict[ServiceKey, ttk.Button] = {}
        self._configure_window()
        self._build_content()
        self.root.protocol("WM_DELETE_WINDOW", self._request_close)
        self.root.after(250, self._poll)
        self._monitor.start()
        if self._preferences.auto_start:
            self.root.after(
                300, lambda: self._run_action("全部啟動", self.manager.start_all)
            )

    def _configure_window(self) -> None:
        self.root.title("小說翻譯器後端控制台")
        self.root.geometry("900x660")
        self.root.minsize(720, 480)
        style = ttk.Style(self.root)
        if "vista" in style.theme_names():
            style.theme_use("vista")
        style.configure("Title.TLabel", font=("Microsoft JhengHei UI", 18, "bold"))
        style.configure("Hint.TLabel", foreground="#555555")
        style.configure("Running.TLabel", foreground="#16794b")
        style.configure("Stopped.TLabel", foreground="#666666")
        style.configure("Failed.TLabel", foreground="#b42318")
        style.configure("Warning.TLabel", foreground="#b54708")

    def _build_content(self) -> None:
        container = ttk.Frame(self.root, padding=18)
        container.pack(fill=BOTH, expand=True)

        ttk.Label(
            container,
            text="小說翻譯器後端控制台",
            style="Title.TLabel",
        ).pack(anchor="w")
        ttk.Label(
            container,
            text="從同一個視窗管理 Tailscale Serve、翻譯 API、ChatGPT Web Bridge 與登入狀態。",
            style="Hint.TLabel",
        ).pack(anchor="w", pady=(3, 16))

        services = ttk.LabelFrame(container, text="服務", padding=12)
        services.pack(fill=X)
        services.columnconfigure(0, weight=1)

        self._service_row(
            services,
            0,
            ServiceKey.API,
            "翻譯 API",
            "手機 App、快取、Provider 與翻譯 pipeline",
        )
        if ServiceKey.SERVE in self.manager.processes:
            self._service_row(
                services,
                1,
                ServiceKey.SERVE,
                "Tailscale Serve",
                "MagicDNS HTTPS 與 tailnet-only API 入口",
            )
        self._service_row(
            services,
            2 if ServiceKey.SERVE in self.manager.processes else 1,
            ServiceKey.BRIDGE,
            "ChatGPT Web Bridge",
            "本機瀏覽器 Session 與 ChatGPT Web 串流",
        )

        toolbar = ttk.Frame(container)
        toolbar.pack(fill=X, pady=(12, 10))
        self.start_all_button = ttk.Button(
            toolbar,
            text="全部啟動",
            command=lambda: self._run_action("全部啟動", self.manager.start_all),
        )
        self.start_all_button.pack(side=LEFT)
        self.stop_all_button = ttk.Button(
            toolbar,
            text="全部停止",
            command=lambda: self._run_action("全部停止", self.manager.stop_all),
        )
        self.stop_all_button.pack(side=LEFT, padx=(8, 0))
        self.restart_all_button = ttk.Button(
            toolbar,
            text="全部重新啟動",
            command=lambda: self._run_action("全部重新啟動", self.manager.restart_all),
        )
        self.restart_all_button.pack(side=LEFT, padx=(8, 0))
        self.login_button = ttk.Button(
            toolbar,
            text="開啟 ChatGPT 登入",
            command=lambda: self._run_action(
                "ChatGPT 登入",
                lambda: self.manager.start(ServiceKey.LOGIN),
            ),
        )
        self.login_button.pack(side=LEFT, padx=(16, 0))
        ttk.Button(
            toolbar,
            text="編輯後端設定",
            command=self._open_settings,
        ).pack(side=RIGHT)

        options = ttk.Frame(container)
        options.pack(fill=X, pady=(0, 6))
        ttk.Checkbutton(
            options,
            text="開啟控制台時自動啟動全部服務",
            variable=self._auto_start_var,
            command=self._save_preferences,
        ).pack(side=LEFT)
        ttk.Checkbutton(
            options,
            text="服務異常結束時自動重啟",
            variable=self._auto_restart_var,
            command=self._save_preferences,
        ).pack(side=LEFT, padx=(16, 0))

        log_header = ttk.Frame(container)
        log_header.pack(fill=X, pady=(8, 4))
        ttk.Label(log_header, text="執行日誌").pack(side=LEFT)
        ttk.Button(log_header, text="清除", command=self._clear_logs).pack(side=RIGHT)

        self.log_text = scrolledtext.ScrolledText(
            container,
            height=16,
            wrap="word",
            state="disabled",
            font=("Cascadia Mono", 9),
        )
        self.log_text.pack(fill=BOTH, expand=True)
        self._append_log("控制台", "已就緒；可分別啟動服務或使用「全部啟動」。")

    def _service_row(
        self,
        parent: ttk.LabelFrame,
        row: int,
        key: ServiceKey,
        title: str,
        description: str,
    ) -> None:
        details = ttk.Frame(parent)
        details.grid(row=row, column=0, sticky="ew", pady=7)
        ttk.Label(
            details,
            text=title,
            font=("Microsoft JhengHei UI", 11, "bold"),
        ).pack(anchor="w")
        ttk.Label(details, text=description, style="Hint.TLabel").pack(anchor="w")
        status_box = ttk.Frame(parent)
        status_box.grid(row=row, column=1, padx=12)
        status = ttk.Label(
            status_box,
            textvariable=self._status_vars[key],
            width=14,
            anchor="center",
            style="Stopped.TLabel",
        )
        status.pack()
        health = ttk.Label(
            status_box,
            textvariable=self._health_vars[key],
            wraplength=220,
            justify="center",
            anchor="center",
            style="Hint.TLabel",
        )
        health.pack()
        start = ttk.Button(
            parent,
            text="啟動",
            width=9,
            command=partial(self._start_service, key),
        )
        start.grid(row=row, column=2, padx=(0, 6))
        stop = ttk.Button(
            parent,
            text="停止",
            width=9,
            command=partial(self._stop_service, key),
        )
        stop.grid(row=row, column=3)
        self._status_labels[key] = status
        self._health_labels[key] = health
        self._start_buttons[key] = start
        self._stop_buttons[key] = stop

    def _start_service(self, key: ServiceKey) -> None:
        name = self.manager.processes[key].spec.display_name

        def start() -> bool:
            return self.manager.start(key)

        self._run_action(f"啟動 {name}", start)

    def _stop_service(self, key: ServiceKey) -> None:
        name = self.manager.processes[key].spec.display_name

        def stop() -> bool:
            return self.manager.stop(key)

        self._run_action(f"停止 {name}", stop)

    def _run_action(self, label: str, action: Callable[[], object]) -> None:
        if self._busy.get():
            return
        self._busy.set(True)
        self._action_done.clear()
        self._ui_logs.put(("控制台", label))

        def worker() -> None:
            try:
                action()
            except TailscaleAuthorizationRequired as error:
                self._ui_logs.put(("錯誤", str(error)))
                if error.authorization_url:
                    try:
                        opened = webbrowser.open(error.authorization_url, new=2)
                    except (OSError, webbrowser.Error):
                        opened = False
                    message = (
                        "已開啟 Tailscale 一次性授權頁；完成後再按一次啟動。"
                        if opened
                        else "請複製日誌中的 Tailscale 授權網址到瀏覽器。"
                    )
                    self._ui_logs.put(("Tailscale Serve", message))
            except Exception as error:  # noqa: BLE001 - GUI action boundary
                self._ui_logs.put(("錯誤", str(error)))
            finally:
                self._action_done.set()

        threading.Thread(
            target=worker, name="backend-control-action", daemon=True
        ).start()

    def _poll(self) -> None:
        self._drain_logs()
        self._drain_health()
        if self._action_done.is_set():
            self._action_done.clear()
            self._busy.set(False)
        if self._close_ready.is_set():
            self.root.destroy()
            return

        busy = self._busy.get()
        any_pending = False
        for key in self._status_vars:
            process = self.manager.processes[key]
            state = process.state
            pending = key in (
                ServiceKey.API,
                ServiceKey.BRIDGE,
            ) and self.supervisor.restart_pending(key)
            any_pending = any_pending or pending
            self._status_vars[key].set(
                status_text(
                    state,
                    process.pid,
                    restart_pending=pending,
                    gave_up=self.supervisor.gave_up(key),
                )
            )
            self._status_labels[key].configure(style=STATE_STYLES[state])
            self._start_buttons[key].configure(
                state="disabled" if busy or state is ProcessState.RUNNING else "normal"
            )
            self._stop_buttons[key].configure(
                state="normal"
                if not busy and (state is ProcessState.RUNNING or pending)
                else "disabled"
            )

        bridge_running = self.manager.is_running(ServiceKey.BRIDGE)
        login_running = self.manager.is_running(ServiceKey.LOGIN)
        self.login_button.configure(
            state="disabled" if busy or bridge_running or login_running else "normal"
        )
        self.start_all_button.configure(state="disabled" if busy else "normal")
        any_running = self.manager.any_running()
        self.stop_all_button.configure(
            state="normal" if not busy and (any_running or any_pending) else "disabled"
        )
        self.restart_all_button.configure(
            state="normal" if not busy and any_running else "disabled"
        )
        self.root.after(250, self._poll)

    def _drain_health(self) -> None:
        while True:
            try:
                key, health = self._health_updates.get_nowait()
            except Empty:
                return
            if key not in self._health_vars:
                continue
            if health is None:
                self._health_vars[key].set("")
                continue
            self._health_vars[key].set(health.summary)
            self._health_labels[key].configure(style=HEALTH_STYLES[health.level])

    def _save_preferences(self) -> None:
        preferences = ControlPreferences(
            auto_start=self._auto_start_var.get(),
            auto_restart=self._auto_restart_var.get(),
        )
        self.supervisor.enabled = preferences.auto_restart
        try:
            save_preferences(self.server_dir, preferences)
        except OSError as error:
            self._append_log("控制台", f"無法儲存偏好設定：{error}")

    def _drain_logs(self) -> None:
        for process in self.manager.processes.values():
            for line in process.drain_logs():
                self._append_log(process.spec.display_name, line)
        while True:
            try:
                source, message = self._ui_logs.get_nowait()
            except Empty:
                return
            self._append_log(source, message)

    def _append_log(self, source: str, message: str) -> None:
        timestamp = datetime.now(tz=UTC).astimezone().strftime("%H:%M:%S")
        self.log_text.configure(state="normal")
        self.log_text.insert(END, f"[{timestamp}] [{source}] {message}\n")
        extra = lines_to_trim(
            int(self.log_text.index("end-1c").split(".")[0]) - 1
        )
        if extra:
            self.log_text.delete("1.0", f"{extra + 1}.0")
        self.log_text.see(END)
        self.log_text.configure(state="disabled")
        self._write_log(source, message)

    def _clear_logs(self) -> None:
        self.log_text.configure(state="normal")
        self.log_text.delete("1.0", END)
        self.log_text.configure(state="disabled")

    def _open_settings(self) -> None:
        path = self.server_dir / ".env"
        if not path.exists():
            messagebox.showerror("設定檔", f"找不到設定檔：{path}")
            return
        try:
            if os.name == "nt":
                subprocess.Popen(["notepad.exe", str(path)])
            elif sys.platform == "darwin":
                subprocess.Popen(["open", str(path)])
            else:
                subprocess.Popen(["xdg-open", str(path)])
            self._ui_logs.put(
                ("控制台", "儲存後按「全部重新啟動」套用；Tailscale Serve 相關設定需重新開啟控制台。")
            )
        except OSError as error:
            messagebox.showerror("設定檔", str(error))

    def _request_close(self) -> None:
        if self._closing:
            return
        if self.manager.any_running() and not messagebox.askyesno(
            "關閉控制台",
            "關閉控制台會一併停止目前執行中的後端服務。確定要繼續嗎？",
        ):
            return
        self._closing = True
        self._ui_logs.put(("控制台", "正在停止後端服務…"))

        def close_worker() -> None:
            try:
                self._monitor.stop()
                self.manager.stop_all()
            except Exception as error:  # noqa: BLE001 - close boundary
                self._ui_logs.put(("錯誤", f"停止服務時發生錯誤：{error}"))
            finally:
                self._close_ready.set()

        threading.Thread(
            target=close_worker,
            name="backend-control-close",
            daemon=True,
        ).start()


def main() -> None:
    server_dir = Path(__file__).resolve().parents[2]
    os.chdir(server_dir)
    root = Tk()
    try:
        BackendControlWindow(root, server_dir)
    except TailscaleConfigurationError as error:
        messagebox.showerror("Tailscale Serve 設定", str(error), parent=root)
        root.destroy()
        return
    root.mainloop()
