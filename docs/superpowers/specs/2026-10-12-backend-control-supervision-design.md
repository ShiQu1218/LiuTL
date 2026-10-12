# 後端控制台監督與健康狀態設計

日期：2026-10-12
範圍：`server/app/backend_control/`（Windows／macOS 桌面控制台）。翻譯 API、Bridge 與 Android App 不變。

## 目標

個人使用情境下，讓電腦端後端「開了就不用管」：服務掛掉會自己回來，哪裡不正常一眼看得出來。

成功標準：

1. 翻譯 API 或 ChatGPT Web Bridge 異常結束後，控制台自動重啟，不需人工介入。
2. 控制台顯示的是「服務是否真的可用」，不只是「程序是否存在」。
3. 可設定開啟控制台時自動啟動全部服務。
4. 當機後仍查得到先前的日誌。

## 現況缺陷

| # | 缺陷 | 位置 |
| --- | --- | --- |
| 1 | 服務異常結束後不會重啟，狀態只變成紅字 | `processes.py` `ManagedProcess`、`ui.py` `_poll` |
| 2 | 執行一段時間後才當掉也顯示「啟動失敗」 | `ui.py` `STATE_LABELS` |
| 3 | 狀態只看程序是否存活：LM Studio 沒開、模型沒載入、ChatGPT 未登入時仍顯示「執行中」 | `ui.py` `_poll` |
| 4 | Tailscale Serve 狀態只在啟動／停止時查詢；設定消失後仍顯示執行中 | `processes.py` `ManagedTailscaleServe.state` |
| 5 | 每次開啟控制台都要手動按「全部啟動」 | `ui.py` |
| 6 | 日誌只存在視窗內且無上限；控制台關閉或當機後即消失 | `ui.py` `_append_log` |
| 7 | 修改 `.env` 後必須關閉並重開控制台 | `ui.py` `_open_settings` |

## 設計

### 1. 程序生命週期資訊（`processes.py`）

`ManagedProcess` 新增：

- `exited_unexpectedly: bool`：程序已結束且不是由 `stop()` 要求（不論 exit code）。
- `uptime_seconds: float | None`：執行中時距啟動的秒數（`time.monotonic`，可注入 clock）。

`ManagedTailscaleServe`：`_lock` 改為 `RLock`，`refresh()` 取得鎖；`refresh()` 只在狀態或訊息改變時寫入日誌，避免週期性查詢洗版。

`BackendProcessManager` 新增：

- 使用者意圖：`start(key)` 成功或已在執行時記為「想要執行」，`stop(key)` 記為「不想要」；`is_desired(key) -> bool`。
- `restart(key) -> None`、`restart_all() -> None`（只重啟目前想要執行的服務；Serve 不重啟）。

### 2. 自動重啟（新檔 `supervisor.py`）

```python
@dataclass(frozen=True, slots=True)
class RestartPolicy:
    delays_seconds: tuple[float, ...] = (2.0, 5.0, 15.0, 30.0, 60.0)
    stable_seconds: float = 60.0
    serve_interval_seconds: float = 30.0

class ServiceSupervisor:
    def __init__(self, manager, *, log, policy=RestartPolicy(), clock=time.monotonic): ...
    enabled: bool          # 預設 True
    def tick(self) -> None
    def gave_up(self, key: ServiceKey) -> bool
```

`tick()` 對 `API`、`BRIDGE`：

- 不想要執行 → 清除該服務紀錄。
- 執行中 → 清除待重啟時間與放棄旗標；執行滿 `stable_seconds` 後重試次數歸零。
- 異常結束且 `enabled`：
  - 尚未排程：若已用完 `delays_seconds` → 標記放棄並記錄一次；否則排定 `now + delays[attempts]` 並記錄。
  - 已到排程時間：`attempts += 1`、呼叫 `manager.start(key)`；例外記錄後視同一次失敗的重啟。

`tick()` 對 `SERVE`（存在時），每 `serve_interval_seconds` 一次：`refresh()`；若想要執行、`enabled` 且狀態為已停止 → `manager.start(SERVE)` 並記錄；例外只記錄。狀態為衝突／失敗時不動作。

`enabled = False` 時不重啟、不重建，但仍更新 Serve 狀態。

### 3. 健康檢查（新檔 `health.py`）

```python
class HealthLevel(StrEnum): OK, DEGRADED, DOWN
@dataclass(frozen=True, slots=True)
class ServiceHealth: level: HealthLevel; summary: str
@dataclass(frozen=True, slots=True)
class ServicePorts: api: int = 8787; bridge: int = 8765

def load_service_ports(server_dir: Path, environ: Mapping[str, str] | None = None) -> ServicePorts
def probe_api(port: int, fetch: Fetch = http_get) -> ServiceHealth
def probe_bridge(port: int, fetch: Fetch = http_get) -> ServiceHealth
```

`Fetch = Callable[[str], tuple[int, object]]`，回傳（HTTP 狀態碼，已解析的 JSON 或 `None`），連不上時丟 `OSError`。預設實作以 `httpx` 同步請求、逾時 3 秒，只連 `127.0.0.1`。

| 探測 | 結果 | level | summary |
| --- | --- | --- | --- |
| API `/health` 連不上或非 200 | | DOWN | 沒有回應 |
| API `/ready` 200 | | OK | 正常 · 模型 `<model>` |
| API `/ready` 503 `model_not_available` | | DEGRADED | LM Studio 未載入設定的模型（雲端 API 不受影響） |
| API `/ready` 503 `lm_studio_*` | | DEGRADED | LM Studio 未啟動（雲端 API 不受影響） |
| API `/ready` 503 `cache_unavailable` | | DEGRADED | 快取資料庫無法使用 |
| API `/ready` 其他 | | DEGRADED | 尚未就緒（`<code 或 HTTP 狀態碼>`） |
| Bridge `/health` 連不上或非 200 | | DOWN | 沒有回應 |
| Bridge `/health` `authenticated: true` | | OK | 正常 · 已登入 ChatGPT |
| Bridge `/health` 其他 | | DEGRADED | 尚未登入 ChatGPT，請先停止 Bridge 再按「開啟 ChatGPT 登入」 |

埠號由 `server/.env` 與環境變數的 `APP_PORT`、`CHATGPT_WEB_BRIDGE_PORT` 取得（環境變數優先），無效或缺少時用預設值。

### 4. 偏好設定與日誌檔（新檔 `preferences.py`、`logfile.py`）

- `ControlPreferences(auto_start: bool = False, auto_restart: bool = True)`，存於 `server/data/backend-control.json`（`data/` 已被 git 忽略）。讀取時檔案不存在、損毀或型別不符一律回預設值；寫入採暫存檔後 `os.replace`。
- 日誌檔 `server/data/logs/backend-control.log`，`RotatingFileHandler`，單檔 1 MB、保留 3 份、UTF-8。每行格式與視窗相同：`[HH:MM:SS] [來源] 訊息`，檔案內另加日期。

### 5. 控制台 UI（`ui.py`）

- 每個服務的狀態欄顯示兩行：程序狀態（已停止／執行中 · PID／異常結束／重啟中）與健康摘要。健康等級以顏色區分（正常綠、需注意橘、沒有回應紅）。
- `FAILED` 的標籤由「啟動失敗」改為「異常結束」；supervisor 已排定重啟時顯示「等待自動重啟」，已放棄時顯示「已停止自動重啟」。
- 工具列新增「全部重新啟動」。「編輯後端設定」的提示改為：「儲存後按「全部重新啟動」套用；Tailscale Serve 相關設定需重新開啟控制台。」
- 新增兩個核取方塊：「開啟控制台時自動啟動全部服務」、「服務異常結束時自動重啟」，變更即寫入偏好設定。
- 背景監控執行緒每 1 秒呼叫 `supervisor.tick()`，每 5 秒對執行中的服務做健康探測；結果經佇列交回 UI 執行緒。關閉視窗時先停止該執行緒。
- 啟動時若 `auto_start` 為真，自動執行「全部啟動」。
- 視窗日誌最多保留 2,000 行，超過時刪除最舊的行；每行同時寫入日誌檔。

## 測試

`pytest`（不建立 Tk 視窗）：

- `processes`：`exited_unexpectedly`、`uptime_seconds`、意圖追蹤、`restart`、Serve `refresh()` 不重複記錄。
- `supervisor`：以假 manager 與假 clock 驗證退避順序、穩定後歸零、用完後放棄且只記錄一次、手動啟動清除放棄、`enabled=False` 不重啟、Serve 消失後重建、Serve 衝突不動作、`start` 丟例外不中斷 tick。
- `health`：上表每一列；埠號解析的預設值、環境變數優先、無效值回退。
- `preferences`：缺檔、損毀、型別不符回預設；寫入後可讀回。
- `logfile`：寫入建立目錄並包含來源與訊息。

完成條件：`python -m pytest` 全數通過、`python -m mypy app` 無錯誤、`python -m ruff check` 對新增與修改的檔案無新錯誤。UI 以一次性的建立後即銷毀視窗做冒煙測試；實際操作需使用者確認。

## 不在範圍

系統匣圖示、開機自動啟動控制台、不重開控制台即重新載入 Tailscale Serve 設定、LM Studio 的啟動管理、桌面通知。
