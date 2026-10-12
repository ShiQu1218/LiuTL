# 翻譯失敗處理設計

日期：2026-10-12
範圍：Android App（`android-app/`）。伺服器不變。

## 目標

個人使用情境下，讓翻譯失敗時 App「更穩更順」：暫時性問題自己恢復，其餘問題用一句話講清楚並給出下一步。

成功標準：

1. 主機剛喚醒、Tailscale 剛重連這類數秒內會恢復的失敗，不需要使用者介入。
2. 失敗後捲動頁面不再造成錯誤訊息反覆出現又消失。
3. 畫面上的錯誤是短標題加一句提示，技術細節收在「詳細資訊」。
4. 網頁載入問題不再佔用翻譯錯誤的位置。

## 現況缺陷

| # | 缺陷 | 位置 |
| --- | --- | --- |
| 1 | 沒有自動重試，任一批次失敗即整輪結束 | `TranslationEngine.kt` 批次迴圈、`NovelViewModel.process` |
| 2 | 失敗後 `translationEnabled` 仍為真，捲動會重送並清除錯誤，形成閃爍循環 | `NovelViewModel.onWebViewScrollIdle`、`process` |
| 3 | 錯誤橫幅是不可關閉、無動作的紅底小字 | `MainActivity.kt` `BrowserContent` 底部 |
| 4 | 錯誤是無型別字串，直接顯示 `exception.message` | `userFacingErrorMessage` |
| 5 | HTTP 503 一律顯示「本地 LLM 目前未就緒」，與 provider 無關 | `TranslationApiClient.translate` |
| 6 | 網頁錯誤與翻譯錯誤共用橫幅；主頁面 HTTP 4xx/5xx 會留下常駐紅條；`net::ERR_*` 原樣顯示 | `SecureNovelWebView` `onReceivedError`／`onReceivedHttpError` |

## 設計

### 1. 錯誤分類

新檔 `translation/TranslationFailure.kt`，純 Kotlin、不依賴 Android。

```kotlin
enum class FailureKind {
    UNREACHABLE, UNAUTHORIZED, PROVIDER_NOT_READY, TIMEOUT,
    MISCONFIGURED, REJECTED, INTERNAL,
}

enum class FailureAction { RETRY, OPEN_SETTINGS }

data class TranslationFailure(
    val kind: FailureKind,
    val title: String,
    val hint: String,
    val detail: String,
    val action: FailureAction,
)

fun classifyTranslationFailure(
    error: Throwable,
    provider: TranslationProvider,
): TranslationFailure
```

分類規則，由上而下第一個符合者勝出：

| 條件 | 分類 | 動作 |
| --- | --- | --- |
| `TranslationApiException.isConnectionFailure` | `UNREACHABLE` | RETRY |
| `InvalidServerUrlException` | `MISCONFIGURED` | OPEN_SETTINGS |
| HTTP 401 | `UNAUTHORIZED` | OPEN_SETTINGS |
| 錯誤碼屬於設定類（見下） | `MISCONFIGURED` | OPEN_SETTINGS |
| HTTP 409、422 | `MISCONFIGURED` | OPEN_SETTINGS |
| HTTP 504 | `TIMEOUT` | RETRY |
| HTTP 429、503 | `PROVIDER_NOT_READY` | RETRY |
| HTTP 413、502、其餘 `TranslationApiException` | `REJECTED` | RETRY |
| 其他例外 | `INTERNAL` | RETRY |

設定類錯誤碼：`provider_credential_missing`、`cloud_provider_credential_rejected`、`credential_encryption_not_configured`、`credential_encryption_key_invalid`、`credential_decryption_failed`、`cloud_gateway_token_not_configured`、`provider_credential_invalid`、`provider_credential_unsupported`。

`detail` 一律為原例外訊息（沿用 `userFacingErrorMessage` 的回退規則），因此既有訊息文字全部保留。`PROVIDER_NOT_READY` 與 `TIMEOUT` 的標題帶入 provider 的顯示名稱（本機翻譯伺服器／Gemini／OpenAI／xAI Grok／OpenRouter／ChatGPT Web）。

暫時性：`UNREACHABLE`、`PROVIDER_NOT_READY`、`TIMEOUT`。

配合變更（`TranslationApiClient.kt`）：

- `TranslationApiException` 新增 `isConnectionFailure: Boolean = false`，`describeConnectionFailure` 設為真。
- 新增 `InvalidServerUrlException : IllegalArgumentException`，由 `resolveEndpoint` 丟出；既有以 `IllegalArgumentException` 斷言的測試不受影響。
- 503 的提示改為依 provider 顯示名稱（修正缺陷 5）。

### 2. 自動重試

新檔 `ui/TranslationRetryTracker.kt`，純 Kotlin。

```kotlin
internal class TranslationRetryTracker(
    private val delaysMillis: List<Long> = listOf(2_000, 5_000, 15_000),
) {
    val attempt: Int
    fun nextDelayMillis(failure: TranslationFailure): Long?
    fun reset()
}
```

- 非暫時性回傳 `null`。
- `TIMEOUT` 只允許 1 次重試（翻譯逾時代價高，不值得重複等待）。
- 其餘暫時性依序回傳 2、5、15 秒，用完回傳 `null`。
- 回傳非 `null` 時 `attempt` 加一。

`NovelViewModel` 接線：

- `process` 的 `TRANSLATE_VIEWPORT` 失敗時分類並詢問 tracker。
  - 有延遲：保持 `isTranslating = true`，設定 `retryNotice`，啟動 `retryJob` 等待後以相同 `pageEpoch` 重新 `submit`。
  - 無延遲：`translationEnabled = false`、`isTranslating = false`、設定 `failure`、tracker 重置。
- `translateViewport` 成功一次即 `reset()`。
- `retryJob` 等待期間，`onWebViewScrollIdle` 不送出新請求——這是消除缺陷 2 的關鍵，計數不會因捲動而重置或繞過退避。
- `cancelPageWork()` 取消 `retryJob`、重置 tracker、清除 `retryNotice`。切頁、切分頁、取消翻譯都經過它。
- `RESTORE_CACHE` 失敗不重試，直接以 `failure` 呈現。
- 重試放在 ViewModel 而非 `TranslationEngine`，Engine 維持單次嘗試語意，既有 Engine 測試不變。已成功的批次已在快取，重試不會重翻。

### 3. UI 狀態

`NovelUiState` 移除 `errorMessage: String?`，新增：

```kotlin
val failure: TranslationFailure? = null
val retryNotice: RetryNotice? = null      // data class RetryNotice(title, delaySeconds, attempt)
val pageNotice: PageNotice? = null        // data class PageNotice(id: Long, text: String)
```

- 翻譯失敗 → `failure`。
- 非翻譯的操作訊息（網址輸入、書籤、下載、隱密瀏覽限制、分頁未就緒、找不到可翻譯段落、清除快取失敗、renderer 重建）→ `pageNotice`。
- 翻譯設定儲存失敗只顯示在設定面板既有的 `translationSettingsError`，不再同時跳主畫面錯誤。

新增 ViewModel 方法：`onFailureDismissed()`、`onRetryTranslation()`（清除 failure、重置 tracker、重新啟用翻譯）、`onPageNoticeShown(id)`。

### 4. 呈現

新檔 `ui/FailureCard.kt`，內含兩個 composable，不再擴大 `MainActivity.kt`：

- `FailureCard(failure, onAction, onDismiss)`：標題、提示、主要動作鈕（重試／開啟翻譯設定）、關閉鈕、可展開的「詳細資訊」。取代原紅色橫幅的位置。
- `PageNoticePill(notice, onShown)`：輕量提示，顯示 4 秒後呼叫 `onShown(notice.id)`。

動態島：`retryNotice != null` 時標題顯示其 `title`，副標顯示「N 秒後重試（第 M 次）」，不顯示進度條；「取消」維持原行為。`shouldShowTranslationProgressIsland` 改為 `failure == null && isTranslating`。

### 5. 網頁載入錯誤

- `onReceivedHttpError` 不再回報：頁面本身已呈現錯誤內容。
- 新增純函式 `describeWebLoadError(description: String): String`（`web/WebLoadErrors.kt`），將常見 `net::ERR_*` 轉為白話，未知者回傳「網頁載入失敗：<原文>」。
- `onWebError` 改寫入 `pageNotice`，不再影響 `isTranslating`。

## 測試

單元測試（JUnit，無 Android 依賴）：

- `TranslationFailureTest`：分類表每一列至少一條；`detail` 保留原訊息；provider 名稱帶入。
- `TranslationRetryTrackerTest`：退避順序、用完回傳 `null`、`TIMEOUT` 只一次、非暫時性不重試、`reset` 歸零。
- `WebLoadErrorsTest`：已知代碼對應、未知代碼回退。
- `TranslationApiClientTest`：連線失敗帶 `isConnectionFailure`、無效網址丟 `InvalidServerUrlException`、503 提示依 provider。
- `TranslationProgressIslandTest`：改用 `failure` 欄位，新增重試等待期間仍顯示動態島。

`NovelViewModel` 依賴 DataStore、`android.util.Log` 與 `Bundle`，專案沒有 Robolectric，因此重試接線不做 ViewModel 層單元測試；邏輯集中在可測的 tracker 與分類函式，接線由程式碼審查與實機驗收把關。

完成條件：`gradlew testDebugUnitTest` 全數通過。卡片外觀與實際重試行為需在實機確認。

## 文件

`docs/acceptance.md` F 節補上自動重試、錯誤卡片與網頁提示的驗收項目。

## 不在範圍

字串抽至 `strings.xml`、拆解 `MainActivity.kt`、伺服器錯誤訊息改寫、主動健康監測、翻譯進度顯示改版。
