# 後端控制台監督與健康狀態 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 讓桌面後端控制台自動重啟異常結束的服務、顯示真實健康狀態、可自動啟動，並把日誌保存到檔案。

**Architecture:** 邏輯放在不依賴 tkinter 的新模組（`supervisor.py`、`health.py`、`preferences.py`、`logfile.py`），以注入的 clock／fetch／manager 做單元測試；`ui.py` 只負責以背景執行緒驅動它們並呈現結果。

**Tech Stack:** Python 3.11+、tkinter、httpx、python-dotenv、pytest、mypy、ruff。

**Spec:** `docs/superpowers/specs/2026-10-12-backend-control-supervision-design.md`

## Global Constraints

- 所有路徑相對於 `server/`；套件為 `app.backend_control`。
- 不新增任何相依套件（`httpx`、`python-dotenv` 已可用）。
- 新模組不得 import `tkinter`；只有 `ui.py` 可以。
- 測試不得建立 Tk 視窗、不得連線到真實服務、不得執行真實的 `tailscale`。
- 使用者可見文字一律為台灣繁體中文。
- 型別註記完整；`from __future__ import annotations` 置頂，風格比照 `processes.py`。
- 驗證命令（於 `server/` 目錄，PowerShell）：
  - `.\.venv\Scripts\python.exe -m pytest -q -p no:warnings`（基準線 127 項通過）
  - `.\.venv\Scripts\python.exe -m mypy app`（基準線 `Success: no issues found`）
  - `.\.venv\Scripts\python.exe -m ruff check <本 task 新增或修改的檔案>`：不得有該 task 引入的新錯誤（repo 既有 18 個 ruff 錯誤不在範圍，不要順手修）。
- 每個 task 結束時 commit，訊息沿用 conventional commits。只 `git add server docs`，不要 `git add -A`。

## Review Focus

1. 服務一啟動就立刻崩潰（例如埠號被占用）→ 必須依退避重試並在用完後停止，不得形成無間隔的重啟風暴（Task 2 `crash loop backs off then gives up`）。
2. 使用者按「停止」後 → 絕不可被自動重啟（Task 1 意圖追蹤；Task 2 `stopped service is never restarted`）。
3. ChatGPT 登入視窗開著時 Bridge 的自動重啟會丟 `ProcessConflictError` → tick 不得中斷，其他服務照常監督（Task 2 `start failure does not abort tick`）。
4. 偏好設定檔被手動改壞或內容不是物件（例如 `[]`、`"x"`、`{"auto_start": "yes"}`）→ 回預設值，不得讓控制台開不起來（Task 3）。
5. `/ready` 或 `/health` 回傳非 JSON、JSON 不是物件、缺欄位 → 仍須回傳一個 `ServiceHealth`，不得拋例外（Task 3 `malformed bodies never raise`）。

---

### Task 1: 程序生命週期資訊與意圖追蹤

**Files:**
- Modify: `app/backend_control/processes.py`
- Test: `tests/test_backend_control.py`（新增案例）

**Interfaces:**
- Produces:
  ```python
  class ManagedProcess:
      def __init__(self, spec, cwd, *, environment=None,
                   clock: Callable[[], float] = time.monotonic) -> None
      @property
      def exited_unexpectedly(self) -> bool    # 已結束且非 stop() 要求；從未啟動為 False
      @property
      def uptime_seconds(self) -> float | None # 執行中才有值

  class ManagedTailscaleServe:
      # _lock 為 threading.RLock；refresh() 取得鎖
      # refresh() 只在 (狀態, 訊息) 與上次不同時才寫入 _logs
      exited_unexpectedly: bool   # 恆為 False 的 property
      uptime_seconds: float | None  # 恆為 None 的 property

  class BackendProcessManager:
      def is_desired(self, key: ServiceKey) -> bool
      def restart(self, key: ServiceKey) -> None
      def restart_all(self) -> None
  ```
  `start(key)` 在底層 `start()` 返回（不論 True／False）後把 key 記為想要；丟例外時不記。`stop(key)` 先把 key 記為不想要再停止。`restart(key)`：`stop(key)` 後 `start(key)`。`restart_all()`：對 `API`、`BRIDGE` 中目前 `is_desired` 的服務依序 `restart`；`SERVE` 與 `LOGIN` 不動。

- [ ] **Step 1: 寫失敗測試**（沿用檔內 `_wait_until` 與以 `sys.executable -c` 啟動子程序的方式）

  - `test_unexpected_exit_is_reported`：啟動 `sys.executable -c "import sys; sys.exit(3)"`，等到 `state is ProcessState.FAILED`，斷言 `exited_unexpectedly is True`、`uptime_seconds is None`。
  - `test_clean_unrequested_exit_is_unexpected`：啟動 `sys.executable -c "pass"`，等到 `pid is None`，斷言 `state is ProcessState.STOPPED` 且 `exited_unexpectedly is True`。
  - `test_requested_stop_is_not_unexpected`：啟動 `print('ready'); input()`（`graceful_shutdown=True`）後 `stop()`，斷言 `exited_unexpectedly is False`。
  - `test_never_started_process_is_not_unexpected`：新建未啟動的 `ManagedProcess`，`exited_unexpectedly is False`、`uptime_seconds is None`。
  - `test_uptime_uses_injected_clock`：注入 `clock` 回傳可變數值；啟動前設為 `100.0`，啟動後改為 `112.5`，斷言 `uptime_seconds == 12.5`；最後 `stop()`。
  - `test_manager_tracks_desired_services`：`BackendProcessManager(tmp_path)`，以 `monkeypatch` 把 `manager.processes[ServiceKey.API]` 換成記錄呼叫的假物件（`start()` 回 `True`、`stop()` 回 `True`、`state` 為 `STOPPED`）。初始 `is_desired(API) is False`；`start(API)` 後為 `True`；`stop(API)` 後為 `False`。
  - `test_failed_start_is_not_desired`：`start(ServiceKey.LOGIN)` 在 Bridge 執行中（沿用既有測試的 `monkeypatch.setattr(manager, "is_running", ...)`）丟 `ProcessConflictError` 後，`is_desired(LOGIN) is False`。
  - `test_restart_all_only_restarts_desired_services`：API 與 BRIDGE 換成假物件，只 `start(API)`；`restart_all()` 後 API 的呼叫紀錄為 `["start", "stop", "start"]`，BRIDGE 為 `[]`。
  - `test_serve_refresh_logs_conflict_once`：以回傳衝突設定的假 runner 建立 `ManagedTailscaleServe`（參考檔內既有衝突測試的 runner 寫法），`drain_logs()` 後再呼叫 `refresh()` 兩次，斷言第二、三次後 `drain_logs() == []`。

- [ ] **Step 2: 執行並確認失敗**

  Run: `.\.venv\Scripts\python.exe -m pytest -q -p no:warnings tests/test_backend_control.py`
  Expected: 新測試以 `AttributeError`／`TypeError` 失敗。

- [ ] **Step 3: 實作 Interfaces 區塊**

  `ManagedProcess` 在 `start()` 內 `Popen` 成功後記錄 `self._started_at = self._clock()`。意圖以 `self._desired: set[ServiceKey]` 保存。

- [ ] **Step 4: 執行整套驗證**

  Run: Global Constraints 的三個命令（ruff 目標 `app/backend_control/processes.py tests/test_backend_control.py`）。
  Expected: pytest 全過、mypy 無錯誤、ruff 無新錯誤。

- [ ] **Step 5: Commit**

  ```bash
  git add server
  git commit -m "feat(server): track process lifecycle and desired services"
  ```

---

### Task 2: 自動重啟 supervisor

**Files:**
- Create: `app/backend_control/supervisor.py`
- Modify: `app/backend_control/__init__.py`（匯出 `RestartPolicy`、`ServiceSupervisor`）
- Test: `tests/test_backend_supervisor.py`（新增）

**Interfaces:**
- Consumes（Task 1）：`manager.processes: dict[ServiceKey, ...]`，其值具 `state`、`exited_unexpectedly`、`uptime_seconds`、`spec.display_name`；`ManagedTailscaleServe.refresh() -> ProcessState`；`manager.is_desired(key)`、`manager.start(key)`。
- Produces:
  ```python
  @dataclass(frozen=True, slots=True)
  class RestartPolicy:
      delays_seconds: tuple[float, ...] = (2.0, 5.0, 15.0, 30.0, 60.0)
      stable_seconds: float = 60.0
      serve_interval_seconds: float = 30.0

  class ServiceSupervisor:
      def __init__(
          self,
          manager: BackendProcessManager,
          *,
          log: Callable[[str, str], None],        # (來源, 訊息)
          policy: RestartPolicy = RestartPolicy(),
          clock: Callable[[], float] = time.monotonic,
      ) -> None
      enabled: bool                                # 可寫屬性，預設 True
      def tick(self) -> None
      def gave_up(self, key: ServiceKey) -> bool
      def restart_pending(self, key: ServiceKey) -> bool   # 已排定但尚未到時間
  ```
  日誌來源一律為該服務的 `spec.display_name`。固定訊息（`{n}` 為延遲秒數取整數、`{k}` 為第幾次，從 1 起算、`{m}` 為 `len(delays_seconds)`）：
  - 排定：`異常結束，{n} 秒後自動重啟（第 {k} 次）`
  - 執行重啟：`正在自動重啟（第 {k} 次）`
  - 放棄：`已連續自動重啟 {m} 次仍失敗，停止重試；請查看日誌後手動啟動`
  - 重啟時例外：`自動重啟失敗：{error}`
  - Serve 重建：`Tailscale Serve 設定已消失，正在重新建立`
  - Serve 重建例外：`重新建立 Tailscale Serve 失敗：{error}`

- [ ] **Step 1: 寫失敗測試 `tests/test_backend_supervisor.py`**

  以檔內自訂的 `FakeProcess`（可設定 `state`、`exited_unexpectedly`、`uptime_seconds`，並有 `spec.display_name`）、`FakeServe`（`refresh()` 回傳預設狀態並計數）與 `FakeManager`（`processes`、`desired: set`、`is_desired`、`start(key)` 記錄呼叫並可設定為丟例外）測試；`clock` 為可手動前進的假時鐘；`log` 收集成 list。`FakeManager.start(key)` 預設不改變程序狀態（模擬一啟動又崩潰）。

  - `crash loop backs off then gives up`：API 想要執行且 `exited_unexpectedly`。依序：`tick()` → 記錄排定 2 秒、無 start；前進 1.9 秒 `tick()` → 無 start；前進 0.1 秒 `tick()` → start 一次。重複驗證後續延遲為 5、15、30、60 秒，共 5 次 start。之後 `tick()` → `gave_up(API) is True`、放棄訊息恰好出現一次；再前進 600 秒並 `tick()` 十次 → start 次數仍為 5，放棄訊息仍為一次。
  - `stable uptime resets attempts`：兩次重啟後把程序設為 `RUNNING`、`uptime_seconds = 60.0`，`tick()`；再設為異常結束，下一次排定的延遲為 2 秒。
  - `short uptime does not reset attempts`：同上但 `uptime_seconds = 59.0`，下一次延遲為 15 秒。
  - `stopped service is never restarted`：API 不在 `desired` 且 `exited_unexpectedly` → `tick()` 多次、前進 1000 秒 → 無 start、無日誌。
  - `manual start clears give up`：放棄後把程序設為 `RUNNING`（`uptime_seconds = 1.0`）`tick()` → `gave_up(API) is False`。
  - `disabled supervisor does not restart`：`enabled = False` → 無 start、無排定訊息；設回 `True` 後 `tick()` 才排定。
  - `start failure does not abort tick`：`FakeManager.start` 對 BRIDGE 丟 `ProcessConflictError("x")`，API 正常；兩者皆異常結束。前進到兩者到期後 `tick()` → API 有 start、日誌含 `自動重啟失敗：x`，且不拋例外。
  - `restart pending reflects schedule`：排定後 `restart_pending(API) is True`；到期並 start 後為 `False`。
  - `serve is recreated when it disappears`：SERVE 想要執行、`refresh()` 回 `STOPPED` → 第一次 `tick()` 即 `start(SERVE)` 並記錄重建訊息；30 秒內再 `tick()` 不再呼叫 `refresh()`；滿 30 秒後才再查一次。
  - `serve conflict is left alone`：`refresh()` 回 `FAILED` → 無 start。
  - `serve is refreshed but not recreated when disabled`：`enabled = False`、`refresh()` 回 `STOPPED` → `refresh()` 有被呼叫、無 start。
  - `manager without serve is supported`：`processes` 不含 `SERVE` → `tick()` 不拋例外。

- [ ] **Step 2: 執行並確認失敗**

  Run: `.\.venv\Scripts\python.exe -m pytest -q -p no:warnings tests/test_backend_supervisor.py`
  Expected: `ModuleNotFoundError`／`ImportError`。

- [ ] **Step 3: 實作 `supervisor.py`**

  依 spec「自動重啟」一節的規則。每個受監督服務保存 `attempts: int`、`due_at: float | None`、`gave_up: bool`。受監督的程序服務固定為 `(ServiceKey.API, ServiceKey.BRIDGE)`。`manager.start` 的例外以 `except Exception` 接住（附 `# noqa: BLE001` 與原因，比照 `ui.py` 的寫法）。`tick()` 本身不得拋出例外。

- [ ] **Step 4: 執行整套驗證**

  Run: Global Constraints 的三個命令（ruff 目標 `app/backend_control/supervisor.py app/backend_control/__init__.py tests/test_backend_supervisor.py`）。
  Expected: 全部通過。

- [ ] **Step 5: Commit**

  ```bash
  git add server
  git commit -m "feat(server): supervise and restart backend services"
  ```

---

### Task 3: 健康探測、偏好設定與日誌檔

**Files:**
- Create: `app/backend_control/health.py`、`app/backend_control/preferences.py`、`app/backend_control/logfile.py`
- Modify: `app/backend_control/__init__.py`（匯出下列公開名稱）
- Test: `tests/test_backend_health.py`、`tests/test_backend_preferences.py`（新增）

**Interfaces:**
- Produces:
  ```python
  # health.py
  class HealthLevel(StrEnum): OK = "ok"; DEGRADED = "degraded"; DOWN = "down"
  @dataclass(frozen=True, slots=True)
  class ServiceHealth: level: HealthLevel; summary: str
  @dataclass(frozen=True, slots=True)
  class ServicePorts: api: int = 8787; bridge: int = 8765
  Fetch = Callable[[str], tuple[int, object]]
  def http_get(url: str) -> tuple[int, object]      # httpx，逾時 3 秒；連線失敗丟 OSError；內文非 JSON 時第二項為 None
  def load_service_ports(server_dir: Path, environ: Mapping[str, str] | None = None) -> ServicePorts
  def probe_api(port: int, fetch: Fetch = http_get) -> ServiceHealth
  def probe_bridge(port: int, fetch: Fetch = http_get) -> ServiceHealth

  # preferences.py
  @dataclass(frozen=True, slots=True)
  class ControlPreferences: auto_start: bool = False; auto_restart: bool = True
  def preferences_path(server_dir: Path) -> Path           # server_dir / "data" / "backend-control.json"
  def load_preferences(server_dir: Path) -> ControlPreferences
  def save_preferences(server_dir: Path, preferences: ControlPreferences) -> None

  # logfile.py
  def log_file_path(server_dir: Path) -> Path              # server_dir / "data" / "logs" / "backend-control.log"
  def create_log_writer(server_dir: Path) -> Callable[[str, str], None]   # (來源, 訊息)
  ```
  `http_get` 把 `httpx.HTTPError` 轉成 `OSError`。探測 URL 固定為 `http://127.0.0.1:{port}/health` 與 `http://127.0.0.1:{port}/ready`。`probe_api` 先打 `/health`，成功才打 `/ready`。

- [ ] **Step 1: 寫失敗測試 `tests/test_backend_health.py`**

  `fetch` 以 dict（URL → `(status, body)` 或例外實例）做假實作。

  | 測試名稱 | 假回應 | 期望 |
  | --- | --- | --- |
  | `api down when health unreachable` | `/health` 丟 `OSError` | `DOWN`、`沒有回應`，且 `/ready` 未被請求 |
  | `api down when health not 200` | `/health` → `(500, None)` | `DOWN`、`沒有回應` |
  | `api ok when ready` | `/health` 200；`/ready` → `(200, {"status": "ready", "model": "qwen3.5-9b"})` | `OK`、`正常 · 模型 qwen3.5-9b` |
  | `api degraded when model missing` | `/ready` → `(503, {"error": {"code": "model_not_available", "message": "x"}})` | `DEGRADED`、`LM Studio 未載入設定的模型（雲端 API 不受影響）` |
  | `api degraded when lm studio down` | `/ready` 503，code 分別為 `lm_studio_unavailable`、`lm_studio_not_ready`、`lm_studio_timeout` | `DEGRADED`、`LM Studio 未啟動（雲端 API 不受影響）` |
  | `api degraded when cache unavailable` | `/ready` 503 `cache_unavailable` | `DEGRADED`、`快取資料庫無法使用` |
  | `api degraded with unknown code` | `/ready` → `(503, {"error": {"code": "weird"}})` | `DEGRADED`、`尚未就緒（weird）` |
  | `api degraded when ready unreachable` | `/health` 200；`/ready` 丟 `OSError` | `DEGRADED`、`尚未就緒（無回應）` |
  | `bridge down` | `/health` 丟 `OSError`；另一例 `(500, None)` | `DOWN`、`沒有回應` |
  | `bridge ok when authenticated` | `(200, {"status": "ok", "authenticated": True})` | `OK`、`正常 · 已登入 ChatGPT` |
  | `bridge degraded when not authenticated` | `(200, {"status": "ok", "authenticated": False})` | `DEGRADED`、`尚未登入 ChatGPT，請先停止 Bridge 再按「開啟 ChatGPT 登入」` |
  | `malformed bodies never raise` | API `/ready` 分別回 `(200, None)`、`(200, [])`、`(200, {"model": 5})`、`(503, "x")`、`(503, {"error": "x"})`；Bridge 回 `(200, None)`、`(200, [])`、`(200, {"authenticated": "yes"})` | API 200 缺模型名稱 → `OK`、`正常`；API 503 無 code → `DEGRADED`、`尚未就緒（HTTP 503）`；Bridge 全部 → `DEGRADED`（未登入訊息） |

  埠號（`tmp_path` 當 `server_dir`）：
  - `ports default without env file`：`load_service_ports(tmp_path, {}) == ServicePorts(8787, 8765)`。
  - `ports read from env file`：`.env` 內容 `APP_PORT=9001\nCHATGPT_WEB_BRIDGE_PORT=9002\n` → `ServicePorts(9001, 9002)`。
  - `environment overrides env file`：同上 `.env`，`environ={"APP_PORT": "9100"}` → `ServicePorts(9100, 9002)`。
  - `invalid ports fall back to defaults`：`APP_PORT=abc`、`CHATGPT_WEB_BRIDGE_PORT=70000` → `ServicePorts(8787, 8765)`；`APP_PORT=0` 亦回 8787。

- [ ] **Step 2: 寫失敗測試 `tests/test_backend_preferences.py`**

  - `missing file returns defaults`：`load_preferences(tmp_path) == ControlPreferences(False, True)`。
  - `round trip`：`save_preferences(tmp_path, ControlPreferences(True, False))` 後讀回相等；檔案位於 `tmp_path/"data"/"backend-control.json"`；目錄會自動建立；同目錄不殘留暫存檔。
  - `corrupt or mistyped content returns defaults`：對檔案內容 `not json`、`[]`、`"x"`、`{"auto_start": "yes", "auto_restart": 0}` 各自讀取 → 預設值。
  - `partial content keeps valid fields`：`{"auto_start": true}` → `ControlPreferences(True, True)`。
  - `log writer creates directory and writes source and message`：`writer = create_log_writer(tmp_path); writer("翻譯 API", "已啟動")`；關閉 handler 後（測試可透過 `logging.shutdown()` 或 writer 暴露的 logger 名稱取得 handler 並 `close()`）`log_file_path(tmp_path)` 存在，內容含 `[翻譯 API] 已啟動`，且以 UTF-8 可讀。

- [ ] **Step 3: 執行並確認失敗**

  Run: `.\.venv\Scripts\python.exe -m pytest -q -p no:warnings tests/test_backend_health.py tests/test_backend_preferences.py`
  Expected: `ModuleNotFoundError`。

- [ ] **Step 4: 實作三個模組**

  - `load_service_ports`：以 `dotenv_values(server_dir / ".env")` 讀檔（不存在時視為空），`environ` 為 `None` 時用 `os.environ`；有效範圍 1–65535。
  - `save_preferences`：寫到同目錄的暫存檔後 `os.replace`；JSON 鍵為 `auto_start`、`auto_restart`。
  - `create_log_writer`：`logging.handlers.RotatingFileHandler(path, maxBytes=1_000_000, backupCount=3, encoding="utf-8")`，格式 `%(asctime)s [%(source)s] %(message)s`（`datefmt="%Y-%m-%d %H:%M:%S"`），logger 名稱 `app.backend_control.logfile`，`propagate = False`；重複呼叫不得累加 handler。writer 不得因寫檔失敗而拋例外（`logging` 預設即吞掉 handler 錯誤；建立目錄或 handler 失敗時回傳一個什麼都不做的 writer）。

- [ ] **Step 5: 執行整套驗證**

  Run: Global Constraints 的三個命令（ruff 目標為本 task 的五個檔案與 `__init__.py`）。
  Expected: 全部通過。

- [ ] **Step 6: Commit**

  ```bash
  git add server
  git commit -m "feat(server): add health probes, preferences and log file"
  ```

---

### Task 4: 控制台 UI 整合與文件

**Files:**
- Create: `app/backend_control/monitor.py`
- Modify: `app/backend_control/ui.py`
- Modify: `README.md`（`server/README.md` 第 38 行附近描述控制台的段落）、`../docs/deployment.md`（「日常使用可直接雙擊…」一段）、`../docs/acceptance.md`（I 節）
- Test: `tests/test_backend_monitor.py`（新增）

**Interfaces:**
- Consumes：Task 1 `BackendProcessManager.restart_all/is_desired`、`exited_unexpectedly`；Task 2 `ServiceSupervisor`；Task 3 `probe_api`、`probe_bridge`、`load_service_ports`、`ServiceHealth`、`HealthLevel`、`load_preferences`、`save_preferences`、`ControlPreferences`、`create_log_writer`。
- Produces:
  ```python
  # monitor.py（不得 import tkinter）
  HEALTH_INTERVAL_SECONDS = 5.0
  TICK_INTERVAL_SECONDS = 1.0
  MAX_LOG_LINES = 2_000

  def status_text(state: ProcessState, pid: int | None, *, restart_pending: bool, gave_up: bool) -> str
  def lines_to_trim(current_lines: int, max_lines: int = MAX_LOG_LINES) -> int

  class BackendMonitor:
      def __init__(
          self,
          manager: BackendProcessManager,
          supervisor: ServiceSupervisor,
          ports: ServicePorts,
          *,
          on_health: Callable[[ServiceKey, ServiceHealth | None], None],
          probes: Mapping[ServiceKey, Callable[[int], ServiceHealth]] | None = None,
          clock: Callable[[], float] = time.monotonic,
      ) -> None
      def run_once(self) -> None     # supervisor.tick()；滿 HEALTH_INTERVAL_SECONDS 時探測
      def start(self) -> None        # 背景 daemon 執行緒，每 TICK_INTERVAL_SECONDS 呼叫 run_once
      def stop(self, timeout_seconds: float = 3.0) -> None
  ```
  `status_text` 的回傳值：
  | 條件（由上而下） | 文字 |
  | --- | --- |
  | `RUNNING` 且有 pid | `執行中 · {pid}` |
  | `RUNNING` 無 pid | `執行中` |
  | `gave_up` | `已停止自動重啟` |
  | `restart_pending` | `等待自動重啟` |
  | `FAILED` | `異常結束` |
  | 其他 | `已停止` |

  `BackendMonitor.run_once()`：先 `supervisor.tick()`；距上次探測滿 `HEALTH_INTERVAL_SECONDS`（首次立即）時，對 `API`、`BRIDGE`：程序 `RUNNING` → 呼叫對應 probe（`probe_api(ports.api)`／`probe_bridge(ports.bridge)`）並 `on_health(key, health)`；非 `RUNNING` → `on_health(key, None)`。probe 丟例外時視為 `ServiceHealth(HealthLevel.DOWN, "沒有回應")`。`run_once` 不得拋例外。

- [ ] **Step 1: 寫失敗測試 `tests/test_backend_monitor.py`**

  - `status text`：上表每一列各一個斷言，另加 `status_text(ProcessState.FAILED, None, restart_pending=True, gave_up=True) == "已停止自動重啟"`。
  - `lines to trim`：`lines_to_trim(1999) == 0`、`lines_to_trim(2000) == 0`、`lines_to_trim(2001) == 1`、`lines_to_trim(2500) == 500`、`lines_to_trim(5, max_lines=3) == 2`。
  - `run once ticks supervisor every call`：假 supervisor 計數；呼叫三次 → 3。
  - `health is probed immediately then every five seconds`：假 clock；API `RUNNING`、BRIDGE `STOPPED`；第一次 `run_once` → `on_health` 收到 `(API, <probe 結果>)` 與 `(BRIDGE, None)`；前進 4.9 秒 → 無新呼叫；再前進 0.1 秒 → 再各一次。
  - `probe failure becomes down`：API 的 probe 丟 `RuntimeError` → `on_health(API, ServiceHealth(HealthLevel.DOWN, "沒有回應"))`，`run_once` 不拋例外。
  - `supervisor failure does not stop probing`：假 supervisor 的 `tick` 丟例外 → `run_once` 不拋例外且仍會探測。
  - `start and stop run in background`：真實執行緒搭配很短的間隔（建構子或模組常數以 monkeypatch 改為 0.01 秒）；`start()` 後等到假 supervisor 計數 ≥ 2，`stop()` 後計數不再增加，且 `stop()` 可重複呼叫。

- [ ] **Step 2: 執行並確認失敗**

  Run: `.\.venv\Scripts\python.exe -m pytest -q -p no:warnings tests/test_backend_monitor.py`
  Expected: `ModuleNotFoundError`。

- [ ] **Step 3: 實作 `monitor.py`**

- [ ] **Step 4: 改寫 `ui.py`**

  - `__init__`：建立 `create_log_writer(server_dir)`、`load_preferences(server_dir)`、`ServiceSupervisor(manager, log=<把 (來源, 訊息) 放入 self._ui_logs 的函式>)` 並把 `supervisor.enabled` 設為 `preferences.auto_restart`、`BackendMonitor(...)`，其 `on_health` 把結果放入執行緒安全的 `Queue`，由 `_poll` 取出後更新畫面。視窗建好後 `monitor.start()`；`preferences.auto_start` 為真時以 `self.root.after(300, ...)` 觸發一次「全部啟動」（沿用 `_run_action`）。
  - 狀態欄：每個服務在既有狀態標籤下方加一個健康摘要標籤（`StringVar`）。狀態文字改用 `status_text(...)`（Serve 的 `restart_pending`、`gave_up` 一律傳 `False`）。健康標籤樣式：`OK` → `Running.TLabel`、`DEGRADED` → 新樣式 `Warning.TLabel`（前景 `#b54708`）、`DOWN` → `Failed.TLabel`；無健康資料時為空字串。刪除不再使用的 `STATE_LABELS`；`STATE_STYLES` 保留。
  - 工具列：在「全部停止」後加「全部重新啟動」（`_run_action("全部重新啟動", self.manager.restart_all)`），忙碌或沒有服務執行時停用。
  - 工具列下方新增一列兩個 `ttk.Checkbutton`：`開啟控制台時自動啟動全部服務`、`服務異常結束時自動重啟`；變更時 `save_preferences` 並（後者）同步 `supervisor.enabled`；存檔失敗寫一行日誌，不跳對話框。
  - `_append_log`：插入後以 `lines_to_trim(<目前行數>)` 刪除最舊的行；同時呼叫 log writer。
  - `_open_settings` 的提示文字改為：`儲存後按「全部重新啟動」套用；Tailscale Serve 相關設定需重新開啟控制台。`
  - `_request_close` 的 `close_worker` 先 `self._monitor.stop()` 再 `stop_all()`，避免關閉途中被自動重啟。
  - 視窗預設大小改為 `900x660`。

- [ ] **Step 5: 更新文件**

  - `server/README.md` 描述控制台的段落與 `docs/deployment.md`「日常使用」段落各補一段，說明：服務異常結束會依 2／5／15／30／60 秒退避自動重啟，連續 5 次失敗後停止；狀態欄第二行顯示健康狀態（含 LM Studio 與 ChatGPT 登入）；可勾選開啟時自動啟動；日誌保存於 `server/data/logs/backend-control.log`；修改 `.env` 後按「全部重新啟動」即可，僅 Tailscale Serve 相關設定需重開控制台。並把 `server/README.md` 內「修改上述設定後，請重新開啟控制台。」保留（該句講的正是 Serve 設定）。
  - `docs/acceptance.md` I 節第一項之後插入：
    ```markdown
    - [ ] 以工作管理員結束翻譯 API 程序：控制台顯示「等待自動重啟」，約 2 秒後自動恢復為「執行中」，日誌有對應紀錄；按「停止」的服務不會被自動重啟。
    - [ ] 關閉 LM Studio 後 5 秒內，翻譯 API 的健康狀態顯示 LM Studio 未啟動；重新開啟後恢復為正常。未登入 ChatGPT 時 Bridge 顯示尚未登入。
    - [ ] 勾選「開啟控制台時自動啟動全部服務」後重開控制台，服務自動啟動；`server/data/logs/backend-control.log` 保留先前的日誌。
    ```

- [ ] **Step 6: 執行整套驗證與冒煙測試**

  Run: Global Constraints 的三個命令（ruff 目標 `app/backend_control tests/test_backend_monitor.py`，只看本 task 修改的檔案是否有新錯誤）。

  冒煙測試（建立後立即銷毀視窗，不進入 mainloop、不啟動任何服務；於 `server/` 執行）：
  ```powershell
  .\.venv\Scripts\python.exe -c "import os,tempfile,shutil,pathlib; from tkinter import Tk; from app.backend_control.ui import BackendControlWindow; d=pathlib.Path(tempfile.mkdtemp()); r=Tk(); w=BackendControlWindow(r,d); r.update(); w._monitor.stop(); r.destroy(); shutil.rmtree(d, ignore_errors=True); print('smoke ok')"
  ```
  Expected: 印出 `smoke ok`，無 traceback。（以空的暫存目錄當 `server_dir`，因此不會讀取真實 `.env`、不會執行 `tailscale`。）

- [ ] **Step 7: Commit**

  ```bash
  git add server docs
  git commit -m "feat(server): show service health and auto-restart in backend console"
  ```
