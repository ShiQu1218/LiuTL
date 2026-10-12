# 翻譯失敗處理 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 讓 Android App 的翻譯失敗可自動恢復（暫時性）或以短標題＋一句提示＋動作鈕呈現（其餘），並把網頁載入訊息與翻譯錯誤分開。

**Architecture:** 新增純 Kotlin 的錯誤分類（`TranslationFailure`）與重試計數（`TranslationRetryTracker`），`NovelViewModel` 以它們取代無型別的 `errorMessage` 字串並在 `process` 內排程重試；UI 以新檔 `FailureCard.kt` 的卡片與提示取代紅色橫幅。`TranslationEngine` 不變。

**Tech Stack:** Kotlin、Jetpack Compose Material3、kotlinx.coroutines、OkHttp、JUnit4、kotlinx-coroutines-test、MockWebServer。

**Spec:** `docs/superpowers/specs/2026-10-12-translation-failure-handling-design.md`

## Global Constraints

- 所有路徑相對於 `android-app/app/src/`；套件根為 `tw.luitl.noveltranslator`。
- 不新增任何 Gradle 相依套件；專案沒有 Robolectric，測試不得依賴 Android framework 類別。
- 不修改 `translation/TranslationEngine.kt` 與其測試。
- 使用者可見文字一律為台灣繁體中文，直接寫在 Kotlin 內（本次不抽 `strings.xml`）。
- 既有例外訊息文字保持不變，只有 Task 1 明列的 503 提示例外。
- 新 composable 放在 `ui/FailureCard.kt`，不得在 `MainActivity.kt` 內新增 composable 函式。
- 測試命令（於 `android-app/` 目錄）：`.\gradlew.bat testDebugUnitTest --console=plain`；單一類別加 `--tests "<FQCN>"`。完成條件是整套測試 `BUILD SUCCESSFUL`。
- 每個 task 結束時 commit；commit 訊息沿用 repo 的 conventional commits 風格（`feat:`、`fix:`、`docs:`）。不要 `git add` 根目錄那個已刪除的 `.bat`。

## Review Focus

1. 重試等待中使用者捲動頁面 → 不得立刻重送、不得重置計數（Task 3 接線；Task 2 `scroll does not reset attempts` 測試釘住 tracker 行為）。
2. 重試等待中切頁／切分頁／按取消 → 等待必須作廢，不得把舊頁的請求送到新頁（Task 3，`cancelPageWork` 取消 `retryJob`）。
3. 伺服器回傳沒有 `error.code` 的 503／非 JSON 內文（例如 Tailscale Serve 自己回的 502）→ 仍須分類，不得落到 `INTERNAL` 或拋例外（Task 1 `status without error code` 測試）。
4. 例外訊息為 null 或空白 → `detail` 不得為空字串（Task 1 `blank message` 測試）。
5. 連續出現多則 `pageNotice` → 後一則必須取代前一則且各自計時，舊的計時不得清掉新的（Task 3 `onPageNoticeShown` 以 id 比對；Task 4 以 `notice.id` 為 `LaunchedEffect` key）。

---

### Task 1: 錯誤分類與 API 例外標記

**Files:**
- Create: `main/java/tw/luitl/noveltranslator/translation/TranslationFailure.kt`
- Modify: `main/java/tw/luitl/noveltranslator/network/TranslationApiClient.kt`（`TranslationApiException`、`resolveEndpoint`、`describeConnectionFailure`、`translate` 內的 `statusHint`）
- Modify: `main/java/tw/luitl/noveltranslator/translation/TranslationProvider.kt`（新增 `displayName`）
- Test: `test/java/tw/luitl/noveltranslator/translation/TranslationFailureTest.kt`（新增）
- Test: `test/java/tw/luitl/noveltranslator/network/TranslationApiClientTest.kt`（新增案例）

**Interfaces:**
- Produces:
  ```kotlin
  // translation/TranslationProvider.kt
  val TranslationProvider.displayName: String   // 成員屬性
  // LOCAL_SERVER="本機翻譯伺服器" GEMINI="Gemini" OPENAI="OpenAI" GROK="xAI Grok"
  // OPENROUTER="OpenRouter" CHATGPT_WEB="ChatGPT Web"

  // network/TranslationApiClient.kt
  class TranslationApiException(
      message: String, cause: Throwable? = null,
      val httpStatusCode: Int? = null, val apiErrorCode: String? = null,
      val isConnectionFailure: Boolean = false,
  ) : Exception(message, cause)
  class InvalidServerUrlException(message: String) : IllegalArgumentException(message)

  // translation/TranslationFailure.kt
  enum class FailureKind { UNREACHABLE, UNAUTHORIZED, PROVIDER_NOT_READY, TIMEOUT, MISCONFIGURED, REJECTED, INTERNAL }
  enum class FailureAction { RETRY, OPEN_SETTINGS }
  data class TranslationFailure(
      val kind: FailureKind, val title: String, val hint: String,
      val detail: String, val action: FailureAction,
  ) { val isTransient: Boolean }   // UNREACHABLE、PROVIDER_NOT_READY、TIMEOUT 為真
  fun classifyTranslationFailure(error: Throwable, provider: TranslationProvider): TranslationFailure
  ```

- [ ] **Step 1: 寫失敗測試 `TranslationFailureTest`**

  以輔助函式 `api(status: Int?, code: String? = null, connection: Boolean = false) = TranslationApiException("原始訊息", httpStatusCode = status, apiErrorCode = code, isConnectionFailure = connection)` 建立輸入，provider 預設 `LOCAL_SERVER`。每條斷言 `kind`、`action`、`isTransient`：

  | 測試名稱 | 輸入 | kind | action | transient |
  | --- | --- | --- | --- | --- |
  | `connection failure is unreachable` | `api(null, connection = true)` | UNREACHABLE | RETRY | true |
  | `invalid server url opens settings` | `InvalidServerUrlException("x")` | MISCONFIGURED | OPEN_SETTINGS | false |
  | `401 is unauthorized` | `api(401, "unauthorized")` | UNAUTHORIZED | OPEN_SETTINGS | false |
  | `configuration error code overrides 503` | `api(503, "credential_encryption_not_configured")` | MISCONFIGURED | OPEN_SETTINGS | false |
  | `rejected credential overrides 502` | `api(502, "cloud_provider_credential_rejected")` | MISCONFIGURED | OPEN_SETTINGS | false |
  | `409 and 422 are misconfigured` | `api(409, "provider_credential_missing")`、`api(422, "cloud_model_unsupported")` | MISCONFIGURED | OPEN_SETTINGS | false |
  | `504 is timeout` | `api(504, "lm_studio_timeout")` | TIMEOUT | RETRY | true |
  | `429 and 503 are provider not ready` | `api(429, "cloud_provider_rate_limited")`、`api(503, "lm_studio_not_ready")` | PROVIDER_NOT_READY | RETRY | true |
  | `status without error code is still classified` | `api(503)`、`api(502)` | PROVIDER_NOT_READY／REJECTED | RETRY | true／false |
  | `413 and 502 and local validation are rejected` | `api(413, "batch_too_large")`、`api(502, "invalid_lm_studio_response")`、`api(null)` | REJECTED | RETRY | false |
  | `unknown exception is internal` | `IllegalStateException("boom")` | INTERNAL | RETRY | false |

  另外三條：
  - `detail keeps original message`：`classifyTranslationFailure(api(503, "lm_studio_not_ready"), LOCAL_SERVER).detail == "原始訊息"`。
  - `blank message falls back to exception type`：`classifyTranslationFailure(NullPointerException(), LOCAL_SERVER).detail == "操作失敗（NullPointerException）"`；`IllegalStateException("   ")` 同理得到 `"操作失敗（IllegalStateException）"`。
  - `provider name appears in title`：`api(503)` 搭配 `GEMINI` 的 `title` 含 `"Gemini"`；`api(504)` 搭配 `CHATGPT_WEB` 的 `title` 含 `"ChatGPT Web"`；`api(503)` 搭配 `LOCAL_SERVER` 的 `title` 含 `"本機翻譯伺服器"`。
  - `title and hint are never blank`：對上表每個輸入斷言 `title.isNotBlank() && hint.isNotBlank()`，且 `title.length <= 20`。

- [ ] **Step 2: 執行並確認失敗**

  Run: `.\gradlew.bat testDebugUnitTest --console=plain --tests "tw.luitl.noveltranslator.translation.TranslationFailureTest"`
  Expected: 編譯失敗（`classifyTranslationFailure` 未定義）。

- [ ] **Step 3: 實作 Interfaces 區塊列出的全部宣告**

  分類順序依 spec「錯誤分類」表由上而下。設定類錯誤碼集合照 spec 的八個字串逐字寫成 `private val CONFIGURATION_ERROR_CODES = setOf(...)`。`detail` 的回退規則：訊息 trim 後非空則用之，否則 `"操作失敗（${error::class.simpleName ?: "未知錯誤"}）"`。

  固定文案（`{p}` 為 `provider.displayName`）：

  | kind | title | hint |
  | --- | --- | --- |
  | UNREACHABLE | 連不到翻譯主機 | 請確認手機的 Tailscale 已連線，且翻譯主機已開機。 |
  | UNAUTHORIZED | 伺服器 Token 不正確 | 請在翻譯設定中重新輸入與伺服器相同的 Token。 |
  | PROVIDER_NOT_READY | {p}尚未就緒 | 服務可能正在啟動或暫時忙碌，稍後再試一次。 |
  | TIMEOUT | {p}翻譯逾時 | 這一批內容花太久沒有回應，可以重試或改用較快的模型。 |
  | MISCONFIGURED | 翻譯設定需要調整 | 請檢查翻譯設定中的伺服器網址、API 金鑰與模型。 |
  | REJECTED | 翻譯服務回覆異常 | 這一批內容沒有翻譯成功，重試通常可以解決。 |
  | INTERNAL | 發生未預期的錯誤 | 請重試；若持續發生，請查看詳細資訊。 |

  `TranslationApiClient.kt`：`describeConnectionFailure` 回傳的例外加 `isConnectionFailure = true`；`resolveEndpoint` 的三處 `IllegalArgumentException` 改丟 `InvalidServerUrlException`（訊息不變）；`translate` 內 `503 -> "本地 LLM 目前未就緒"` 改為 `503 -> "${providerDisplayName(payload.provider)}目前未就緒"`，其中以 `TranslationProvider.entries.firstOrNull { it.wireName == payload.provider }?.displayName ?: "翻譯服務"` 取得名稱。

- [ ] **Step 4: 在 `TranslationApiClientTest` 新增三條測試**

  - `connection failure is flagged`：`describeConnectionFailure(endpoint, ConnectException("refused")).isConnectionFailure` 為真。
  - `invalid base url throws InvalidServerUrlException`：對 `fetchHealth("not a url")` 斷言拋出的例外 `is InvalidServerUrlException`。
  - `503 hint names the selected provider`：MockWebServer 回 503 與 `{"error":{"code":"cloud_provider_unavailable","message":"x"}}`，payload `provider = "gemini"`，例外訊息含 `"Gemini目前未就緒"` 且不含 `"本地 LLM"`。沿用該檔既有的 MockWebServer 建置方式。

- [ ] **Step 5: 執行整套測試**

  Run: `.\gradlew.bat testDebugUnitTest --console=plain`
  Expected: `BUILD SUCCESSFUL`。若既有測試斷言了 `"本地 LLM 目前未就緒"`，改為新文案 `"本機翻譯伺服器目前未就緒"`。

- [ ] **Step 6: Commit**

  ```bash
  git add android-app/app/src
  git commit -m "feat(app): classify translation failures"
  ```

---

### Task 2: 重試計數與網頁載入錯誤文案

**Files:**
- Create: `main/java/tw/luitl/noveltranslator/ui/TranslationRetryTracker.kt`
- Create: `main/java/tw/luitl/noveltranslator/web/WebLoadErrors.kt`
- Test: `test/java/tw/luitl/noveltranslator/ui/TranslationRetryTrackerTest.kt`（新增）
- Test: `test/java/tw/luitl/noveltranslator/web/WebLoadErrorsTest.kt`（新增）

**Interfaces:**
- Consumes: Task 1 的 `TranslationFailure`、`FailureKind`、`classifyTranslationFailure`。
- Produces:
  ```kotlin
  // ui/TranslationRetryTracker.kt
  internal class TranslationRetryTracker(
      private val delaysMillis: List<Long> = listOf(2_000L, 5_000L, 15_000L),
  ) {
      val attempt: Int                                      // 已排定的重試次數，初始 0
      fun nextDelayMillis(failure: TranslationFailure): Long?   // 非 null 時 attempt 加一
      fun reset()
  }

  // web/WebLoadErrors.kt
  internal fun describeWebLoadError(description: String?): String
  ```

- [ ] **Step 1: 寫失敗測試 `TranslationRetryTrackerTest`**

  以 `failure(kind)` 輔助函式建立 `TranslationFailure(kind, "t", "h", "d", FailureAction.RETRY)`。

  - `transient failures back off then give up`：連續四次 `nextDelayMillis(failure(UNREACHABLE))` 依序為 `2_000L, 5_000L, 15_000L, null`；`attempt` 在前三次後依序為 1、2、3，第四次後仍為 3。
  - `timeout retries only once`：`nextDelayMillis(failure(TIMEOUT))` 第一次 `2_000L`，第二次 `null`。
  - `timeout after other retries is not retried`：先一次 `UNREACHABLE`（得 `2_000L`），再 `TIMEOUT` 得 `null`。
  - `non transient failures are never retried`：對 `UNAUTHORIZED, MISCONFIGURED, REJECTED, INTERNAL` 各自在新 tracker 上回傳 `null`，`attempt == 0`。
  - `reset restores the full schedule`：兩次 `UNREACHABLE` 後 `reset()`，`attempt == 0`，下一次回傳 `2_000L`。
  - `scroll does not reset attempts`：兩次 `UNREACHABLE` 之間不呼叫 `reset()`，第二次回傳 `5_000L`（釘住「只有成功才歸零」）。
  - `custom schedule is honoured`：`TranslationRetryTracker(listOf(10L))` 第一次 `10L`、第二次 `null`。

- [ ] **Step 2: 寫失敗測試 `WebLoadErrorsTest`**

  | 輸入 | 期望輸出 |
  | --- | --- |
  | `"net::ERR_NAME_NOT_RESOLVED"` | `"找不到這個網站，請確認網址是否正確"` |
  | `"net::ERR_INTERNET_DISCONNECTED"` | `"目前沒有網路連線"` |
  | `"net::ERR_ADDRESS_UNREACHABLE"` | `"目前沒有網路連線"` |
  | `"net::ERR_CONNECTION_TIMED_OUT"` | `"網站回應逾時"` |
  | `"net::ERR_TIMED_OUT"` | `"網站回應逾時"` |
  | `"net::ERR_CONNECTION_REFUSED"` | `"網站拒絕連線"` |
  | `"net::ERR_CONNECTION_RESET"` | `"與網站的連線中斷"` |
  | `"net::ERR_SSL_PROTOCOL_ERROR"` | `"網站的安全連線有問題"` |
  | `"net::ERR_CERT_DATE_INVALID"` | `"網站的安全連線有問題"` |
  | `"net::ERR_SOMETHING_NEW"` | `"網頁載入失敗：net::ERR_SOMETHING_NEW"` |
  | `null`、`"   "` | `"網頁載入失敗"` |

  規則：`ERR_SSL_` 與 `ERR_CERT_` 以前綴比對，其餘完整比對；輸入先 trim。

- [ ] **Step 3: 執行並確認失敗**

  Run: `.\gradlew.bat testDebugUnitTest --console=plain --tests "tw.luitl.noveltranslator.ui.TranslationRetryTrackerTest" --tests "tw.luitl.noveltranslator.web.WebLoadErrorsTest"`
  Expected: 編譯失敗。

- [ ] **Step 4: 實作兩個檔案**

  Tracker 規則：`!failure.isTransient` → `null`；`kind == TIMEOUT && attempt >= 1` → `null`；`attempt >= delaysMillis.size` → `null`；否則回傳 `delaysMillis[attempt]` 並遞增。

- [ ] **Step 5: 執行整套測試**

  Run: `.\gradlew.bat testDebugUnitTest --console=plain`
  Expected: `BUILD SUCCESSFUL`。

- [ ] **Step 6: Commit**

  ```bash
  git add android-app/app/src
  git commit -m "feat(app): add translation retry schedule and web error copy"
  ```

---

### Task 3: ViewModel 狀態與重試接線

**Files:**
- Modify: `main/java/tw/luitl/noveltranslator/ui/NovelViewModel.kt`
- Modify: `main/java/tw/luitl/noveltranslator/MainActivity.kt`（僅為維持編譯與測試的最小調整：`BrowserContent` 底部橫幅改讀 `state.failure?.title ?: state.pageNotice?.text`；`shouldShowTranslationProgressIsland`）
- Modify: `main/java/tw/luitl/noveltranslator/web/SecureNovelWebView.kt`（`onReceivedError`、`onReceivedHttpError`）
- Test: `test/java/tw/luitl/noveltranslator/TranslationProgressIslandTest.kt`
- Test: `test/java/tw/luitl/noveltranslator/ui/NovelViewModelErrorTest.kt`

**Interfaces:**
- Consumes: Task 1 `TranslationFailure`、`classifyTranslationFailure`；Task 2 `TranslationRetryTracker`、`describeWebLoadError`。
- Produces:
  ```kotlin
  // ui/NovelViewModel.kt
  data class RetryNotice(val title: String, val delaySeconds: Int, val attempt: Int)
  data class PageNotice(val id: Long, val text: String)

  // NovelUiState：移除 errorMessage，新增
  val failure: TranslationFailure? = null
  val retryNotice: RetryNotice? = null
  val pageNotice: PageNotice? = null

  // NovelViewModel 新增公開方法
  fun onFailureDismissed()
  fun onRetryTranslation()
  fun onPageNoticeShown(id: Long)

  // MainActivity.kt（既有函式，改寫條件）
  internal fun shouldShowTranslationProgressIsland(state: NovelUiState): Boolean
  //   = state.failure == null && state.isTranslating
  ```
  `userFacingErrorMessage(error: Throwable): String` 保留原簽章與行為。

- [ ] **Step 1: 更新測試**

  `TranslationProgressIslandTest`：
  - 既有 `error banner takes precedence over translation island` 改為傳入 `failure = TranslationFailure(FailureKind.INTERNAL, "t", "h", "d", FailureAction.RETRY)`，仍斷言 `false`。
  - 新增 `island stays visible while waiting to retry`：`NovelUiState(translationEnabled = true, isTranslating = true, retryNotice = RetryNotice("連不到翻譯主機", 5, 2))` → `true`。
  - 新增 `page notice does not hide the island`：`NovelUiState(isTranslating = true, pageNotice = PageNotice(1, "x"))` → `true`。

  `NovelViewModelErrorTest`：既有測試不動（`userFacingErrorMessage` 行為不變）。

- [ ] **Step 2: 執行並確認失敗**

  Run: `.\gradlew.bat testDebugUnitTest --console=plain --tests "tw.luitl.noveltranslator.TranslationProgressIslandTest"`
  Expected: 編譯失敗（`failure`、`RetryNotice`、`PageNotice` 未定義）。

- [ ] **Step 3: 改寫 `NovelUiState` 與通知輔助函式**

  - 移除 `errorMessage`，新增三個欄位。檔內所有 `errorMessage = null` 改為 `failure = null`（不要順手清 `pageNotice`）。
  - 新增私有欄位 `private var pageNoticeSequence = 0L`、`private val retryTracker = TranslationRetryTracker()`、`private var retryJob: Job? = null`。
  - 新增 `private fun showNotice(text: String)`：`pageNotice = PageNotice(++pageNoticeSequence, text)`。
  - 新增 `private fun showNotice(error: Throwable)`：`Log.e` 後以 `userFacingErrorMessage(error)` 呼叫上者。
  - `onPageNoticeShown(id)`：只有目前 `pageNotice?.id == id` 才清除（Review Focus 5）。
  - `onFailureDismissed()`：`failure = null`。

- [ ] **Step 4: 把非翻譯訊息改走 `showNotice`**

  下列呼叫點由 `showError(...)`／直接寫 `errorMessage` 改為 `showNotice(...)`，訊息文字不變：`onNavigateInput`、`onBookmarkToggle` 的隱密瀏覽限制、`launchBrowserMutation`、`confirmClearCache` 的失敗分支、`requestNavigation` 的「瀏覽器分頁尚未就緒」、`reportInputError`、`onTranslateClicked` 的「請先開啟要翻譯的網頁」、`process` 內「目前頁面找不到可翻譯的文字段落」、`onRendererGone` 的「網頁處理程序已中止，正在重新載入頁面」。

  - `onWebError`：改為 `showNotice(message)`，不再改動 `isPageLoading` 以外的翻譯狀態（保留 `isPageLoading = false`，移除 `isTranslating = false`）。
  - `saveSettings` 的 `onFailure`：移除 `showError(error)`，只保留 `translationSettingsError`。
  - 刪除舊的 `showError`；`process` 的 catch 改用下一步的新流程。

- [ ] **Step 5: 在 `process` 接上分類與重試**

  `catch (error: Throwable)`（保留其上的 `CancellationException` 重拋）在 `request.pageEpoch == pageEpoch` 時：

  ```kotlin
  Log.e(LOG_TAG, "翻譯劉覽器操作失敗", error)
  val failure = classifyTranslationFailure(error, settings.translationProvider)
  val delayMillis = if (request.mode == WorkMode.TRANSLATE_VIEWPORT) {
      retryTracker.nextDelayMillis(failure)
  } else {
      null
  }
  if (delayMillis != null) {
      retryScheduled = true
      scheduleRetry(request, failure, delayMillis)
  } else {
      retryTracker.reset()
      _uiState.update {
          it.copy(
              failure = failure,
              retryNotice = null,
              isTranslating = false,
              translationEnabled = if (request.mode == WorkMode.TRANSLATE_VIEWPORT) false else it.translationEnabled,
          )
      }
  }
  ```

  - `retryScheduled` 是 `process` 內的區域 `var`（初始 `false`）；`finally` 區塊在 `retryScheduled` 為真時不得把 `isTranslating` 設回 `false`。
  - `translateViewport` 正常返回後（`request.pageEpoch == pageEpoch` 分支內）呼叫 `retryTracker.reset()` 並在同一次 `update` 清除 `retryNotice`。
  - `TRANSLATE_VIEWPORT` 分支開頭既有的 `update`（設定 `isTranslating = true` 等）同時清除 `retryNotice`。
  - `private fun scheduleRetry(request: WorkRequest, failure: TranslationFailure, delayMillis: Long)`：設定 `retryNotice = RetryNotice(failure.title, ((delayMillis + 999) / 1000).toInt(), retryTracker.attempt)` 與 `isTranslating = true`；取消舊 `retryJob`，`retryJob = viewModelScope.launch { delay(delayMillis); if (request.pageEpoch == pageEpoch && _uiState.value.translationEnabled) workCoordinator.submit(request) }`。

- [ ] **Step 6: 讓等待可被取消、且不被捲動繞過**

  - `cancelPageWork()`：加上 `retryJob?.cancel(); retryJob = null; retryTracker.reset()`，並 `update { it.copy(retryNotice = null) }`。
  - `onWebViewScrollIdle`：在計算 `mode` 之前，若 `retryJob?.isActive == true` 直接 `return`（Review Focus 1）。
  - `onRetryTranslation()`：`failure = null` 後，若 `translationEnabled || isTranslating` 為假則呼叫 `onTranslateClicked()`。
  - `onCancelTranslation`、`onPageStarted`、`onUrlChanged`、`activateSession`、`applyBrowserSession` 既已呼叫 `cancelPageWork()`，確認這些路徑寫回的 state 不會把 `retryNotice` 留著。

- [ ] **Step 7: `SecureNovelWebView` 與 `MainActivity` 最小調整**

  - `onReceivedError`：`callbacks.onError(describeWebLoadError(error.description?.toString()))`。
  - `onReceivedHttpError`：移除對 `callbacks.onError` 的呼叫（保留 override 與主頁面判斷可省略，直接刪除整個 override 亦可）。
  - `MainActivity.kt`：`shouldShowTranslationProgressIsland` 依 Interfaces；底部紅色橫幅暫時以 `state.failure?.title ?: state.pageNotice?.text` 為文字、以其非 null 為可見條件（Task 4 會整塊取代）。

- [ ] **Step 8: 執行整套測試**

  Run: `.\gradlew.bat testDebugUnitTest --console=plain`
  Expected: `BUILD SUCCESSFUL`。再以 `Select-String -Path app\src -Pattern "errorMessage" -Recurse` 確認 `main` 與 `test` 皆無殘留。

- [ ] **Step 9: Commit**

  ```bash
  git add android-app/app/src
  git commit -m "feat(app): retry transient translation failures"
  ```

---

### Task 4: 錯誤卡片、頁面提示與動態島重試狀態

**Files:**
- Create: `main/java/tw/luitl/noveltranslator/ui/FailureCard.kt`
- Modify: `main/java/tw/luitl/noveltranslator/MainActivity.kt`（`BrowserContent` 底部橫幅區塊、`BrowserContent` 參數、`TranslationProgressIsland`、呼叫端）
- Modify: `docs/acceptance.md`（F 節）
- Test: `test/java/tw/luitl/noveltranslator/ui/FailureCardTest.kt`（新增）

**Interfaces:**
- Consumes: Task 1 `TranslationFailure`、`FailureAction`；Task 3 `RetryNotice`、`PageNotice`、`NovelViewModel.onFailureDismissed/onRetryTranslation/onPageNoticeShown`。
- Produces:
  ```kotlin
  // ui/FailureCard.kt
  internal fun failureActionLabel(action: FailureAction): String   // RETRY="重試" OPEN_SETTINGS="開啟翻譯設定"
  internal fun retryNoticeLabel(notice: RetryNotice): String       // "5 秒後重試（第 2 次）"
  internal const val PAGE_NOTICE_DURATION_MILLIS = 4_000L

  @Composable
  internal fun FailureCard(
      failure: TranslationFailure,
      onAction: (FailureAction) -> Unit,
      onDismiss: () -> Unit,
      modifier: Modifier = Modifier,
  )

  @Composable
  internal fun PageNoticePill(
      notice: PageNotice,
      onShown: (Long) -> Unit,
      modifier: Modifier = Modifier,
  )
  ```

- [ ] **Step 1: 寫失敗測試 `FailureCardTest`**

  - `action labels`：`failureActionLabel(FailureAction.RETRY) == "重試"`、`failureActionLabel(FailureAction.OPEN_SETTINGS) == "開啟翻譯設定"`。
  - `retry notice label shows delay and attempt`：`retryNoticeLabel(RetryNotice("x", 5, 2)) == "5 秒後重試（第 2 次）"`。
  - `page notice lasts four seconds`：`PAGE_NOTICE_DURATION_MILLIS == 4_000L`。

- [ ] **Step 2: 執行並確認失敗**

  Run: `.\gradlew.bat testDebugUnitTest --console=plain --tests "tw.luitl.noveltranslator.ui.FailureCardTest"`
  Expected: 編譯失敗。

- [ ] **Step 3: 實作 `FailureCard.kt`**

  - `FailureCard`：`Surface`，`MaterialTheme.colorScheme.errorContainer` 底、`onErrorContainer` 字、圓角 16.dp、外距水平 12.dp／垂直 8.dp。第一列為 `failure.title`（`titleSmall`、SemiBold）與右側關閉 `IconButton`（使用既有 `R.drawable.ic_close_24`，`contentDescription = "關閉錯誤訊息"`）。第二列 `failure.hint`（`bodySmall`）。第三列左側 `TextButton("詳細資訊"／展開後 "收合")` 切換 `rememberSaveable(failure) { mutableStateOf(false) }`，右側 `Button(failureActionLabel(failure.action))` 觸發 `onAction(failure.action)`。展開時在下方以 `bodySmall`、`alpha 0.8` 顯示 `failure.detail`，並包在 `SelectionContainer` 內方便複製。
  - `PageNoticePill`：置中膠囊，`inverseSurface` 底、`inverseOnSurface` 字、圓角 20.dp、`bodySmall`、最多兩行省略。`LaunchedEffect(notice.id) { delay(PAGE_NOTICE_DURATION_MILLIS); onShown(notice.id) }`（Review Focus 5）。

- [ ] **Step 4: 接到 `MainActivity.kt`**

  - `BrowserContent` 新增參數 `onFailureAction: (FailureAction) -> Unit`、`onFailureDismissed: () -> Unit`、`onPageNoticeShown: (Long) -> Unit`；把 Task 3 的暫時橫幅整塊換成：`AnimatedVisibility(visible = state.failure != null)` 內放 `FailureCard`（以 `remember` 保留最後一個非 null 的 failure 供退場動畫使用），其下 `state.pageNotice?.let { PageNoticePill(it, onPageNoticeShown) }`，`failure != null` 時不顯示 pill。
  - 呼叫端：`onFailureAction = { action -> viewModel.onFailureDismissed(); when (action) { FailureAction.RETRY -> viewModel.onRetryTranslation(); FailureAction.OPEN_SETTINGS -> openTranslationSettings() } }`、`onFailureDismissed = viewModel::onFailureDismissed`、`onPageNoticeShown = viewModel::onPageNoticeShown`。
  - `TranslationProgressIsland`：`state.retryNotice` 非 null 時，主標顯示 `retryNotice.title`、副標顯示 `retryNoticeLabel(retryNotice)`、不顯示進度條；`semantics.contentDescription` 為 `"${retryNotice.title}，${retryNoticeLabel(retryNotice)}"`。其餘狀態行為不變。

- [ ] **Step 5: 更新 `docs/acceptance.md` F 節**

  在 F 節第一項之後插入：

  ```markdown
  - [ ] 翻譯中關閉手機 Tailscale：動態島顯示「連不到翻譯主機」與「N 秒後重試（第 M 次）」，不出現錯誤卡片；10 秒內重新連線後翻譯自動繼續，不需再按「文/A」。
  - [ ] 重試等待期間捲動頁面不會立刻重送請求；切換頁面、分頁或按動態島「取消」會結束等待。
  - [ ] 連續重試 3 次仍失敗後，顯示含標題、一句提示、「重試」與關閉鈕的錯誤卡片，自動翻譯關閉；之後捲動不會讓卡片消失或重新送出請求。
  - [ ] Token 錯誤（HTTP 401）不重試，直接顯示卡片，主要按鈕為「開啟翻譯設定」並可開啟設定面板。
  - [ ] 卡片的「詳細資訊」可展開原始技術訊息並可選取複製。
  - [ ] 網頁載入失敗、書籤與下載等操作訊息以輕量提示顯示約 4 秒後自動消失，不影響進行中的翻譯；主頁面回傳 HTTP 4xx／5xx 時不顯示提示。
  ```

  並把 F 節既有「WebView 載入錯誤、HTTP error 或 renderer 結束時顯示可理解訊息」一項改為「WebView 載入錯誤或 renderer 結束時顯示可理解的提示，並可由分頁 URL 重新載入。」

- [ ] **Step 6: 執行整套測試與 debug 組建**

  Run: `.\gradlew.bat testDebugUnitTest assembleDebug --console=plain`
  Expected: `BUILD SUCCESSFUL`。

- [ ] **Step 7: Commit**

  ```bash
  git add android-app/app/src docs/acceptance.md
  git commit -m "feat(app): show failure card and page notices"
  ```
