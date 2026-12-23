# 翻譯劉覽器 Android App

原生 Kotlin／Jetpack Compose 小說瀏覽器，內嵌受限 WebView，可透過 Tailscale Serve 使用本地翻譯伺服器；Gemini、OpenAI GPT、xAI Grok、OpenRouter 也由該伺服器代理。畫面採 Safari 風格的內容優先配置：山景起始頁、底部圓角網址列、網址列旁「文/A」翻譯鍵，以及上一頁、下一頁、書籤、下載管理與全螢幕分頁總覽。主畫面不放常駐顯示模式列；原文／雙語／譯文位於長按「文/A」開啟的翻譯設定。

## 環境

- Android 8.0（API 26）以上
- JDK 17
- Android SDK 35
- Gradle Wrapper 8.9（已納入專案）
- 支援 AndroidX WebKit Multi-Profile 的 Android System WebView；舊版 provider 會停用隱密瀏覽入口並提示更新

```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
.\gradlew.bat installDebug
```

Debug APK 位於 `app/build/outputs/apk/debug/app-debug.apk`。

修改 `WebScripts.kt` 後，另執行 `python web-tests/test_web_scripts.py`，用真的瀏覽器驗證頁面腳本（需要 `pip install playwright`，以及 Chrome 或 `playwright install chromium`）。

Debug APK 是 debuggable，只用於開發。已簽章的 release APK 由推送 `v*` tag 觸發的 GitHub Actions 產生，簽章 secrets 與 keystore 建立方式見 [`docs/deployment.md`](../docs/deployment.md#release-apk-與-github-release)。

## 使用方式

1. 使用任何翻譯方式前，先開啟 Android Tailscale，確認手機與翻譯主機在同一個 tailnet 且主機在線。
2. 開啟「翻譯劉覽器」。在底部網址列輸入完整網址、網域或搜尋文字，再按鍵盤的前往動作：
   - `https://...` 或 `http://...` 會直接開啟；
   - 看似網域的輸入會自動補上 `https://`；
   - 其他文字會送到 Google 搜尋。
3. 使用底部上一頁／下一頁瀏覽；開放分頁的 WebView 導覽歷史會在 App 關閉後還原。網站 Cookie、DOM storage 與登入流程由 WebView 管理。使用者手勢開啟的 HTTP(S) 新視窗連結會導回目前 WebView，非 HTTP(S) 主頁導覽會被阻擋。
4. 點按分頁按鈕，或直接從底部網址列／工具列向上滑，開啟全螢幕分頁總覽以新增、切換、搜尋或關閉分頁。底部左側是「隱密瀏覽」，右側是「開放瀏覽」，新增按鈕會在目前模式建立分頁；長按分頁按鈕可直接新增分頁，左右滑動網址列可切換相鄰分頁。
   - **開放瀏覽**：可使用書籤與翻譯；分頁 URL／標題、目前分頁與書籤由 DataStore 持久保存。
   - **隱密瀏覽**：分頁只存於當次 process 記憶體，使用專屬 WebView Profile 隔離 Cookie、DOM storage、網路快取與 Service Worker，並停用第三方 Cookie、表單儲存、自動填入與書籤。翻譯可用，但只使用當次隱密工作階段的記憶體快取，略過 App 與翻譯伺服器的持久化譯文快取，且不建立術語記憶。翻譯內容仍會傳送至所選翻譯服務。關閉最後一個隱密分頁後會清除該 Profile；App 冷啟動時也會刪除上次留下的隱密 Profile，且不還原隱密分頁。
5. 網頁向下捲動時，網址列與工具列會縮成置中的浮動膠囊；向上捲動或點按膠囊會重新展開。
   - 點按工具列下載按鈕可查看 DownloadManager 項目、進度、開啟、取消或刪除。長按圖片可複製圖片／網址或下載；長按連結可開啟、另開分頁、複製網址／文字或下載。
6. 進入章節後點按網址列旁的「文/A」。App 會依 DOM 語意與可見文字區塊擷取畫面內的正文段落、各級標題、清單、表格儲存格、圖片說明與自訂格狀區塊文字；回填譯文時會沿用原文的有效字型、字級、粗斜體、色彩與文字裝飾。翻譯完成後仍維持自動翻譯，捲動停止約 320 ms 後會預取接下來的內容。再次點按「文/A」會關閉自動翻譯與目前工作；頁面頂端動態島只在翻譯進行中顯示。
7. 長按「文/A」開啟翻譯設定，在「顯示模式」選擇：
   - **原文**：隱藏已插入的譯文；
   - **雙語**：原文與譯文並列；
   - **譯文**：隱藏已有譯文的原文段落，尚未翻譯的內容仍保留，避免頁面在漸進翻譯時出現空白。
8. 同一設定頁可選擇翻譯方式、模型、來源語言與目標語言：
   - **本機翻譯伺服器**：輸入 Base URL／Token，模型選單來自 `GET <baseUrl>/v1/models`；
   - **Gemini API**、**OpenAI GPT API**、**xAI Grok API**、**OpenRouter API**：輸入翻譯伺服器 URL／Token 與服務商 API 金鑰。App 會把金鑰送至伺服器的 credential endpoint；伺服器加密保存後，提供內建及帳號可用的文字模型。
   - **OpenAI 相容 API（直連）**：不經翻譯伺服器，手機直接呼叫任一 OpenAI 相容 endpoint。它使用獨立的「API Base URL／API 金鑰」欄位（DataStore `direct_api_base_url`／`direct_api_key_encrypted`；金鑰以 Android Keystore 加密，不納入備份），與翻譯伺服器 URL／Token 分開保存；切換 Provider 時各自顯示自己的欄位，伺服器 Token 不會送給第三方 API。
   所有雲端 API Provider 都可直接輸入模型名稱；手動輸入後按「儲存」會自動加入該 Provider 的「已儲存模型」清單，可點選重用或刪除。OpenRouter 不下載龐大的遠端模型目錄，僅以手動模型 ID（例如 `anthropic/claude-sonnet-4.6`）與已儲存清單操作。
   選擇顯示模式時會先套用到目前頁面；按「儲存」後，翻譯服務、伺服器連線、模型與顯示模式會持久保存並在重啟後恢復，關閉設定但未儲存則還原先前值。Gemini／OpenAI／xAI／OpenRouter 金鑰只在畫面暫存到伺服器確認，不寫入 App DataStore；直連模式的金鑰則保存在 DataStore。
9. 再次開啟相同內容時，App 會依原文雜湊套用 Room 本機快取；設定內可清除全部譯文快取。

翻譯伺服器 URL 沒有預設值；選擇伺服器 Provider 而尚未設定時，設定頁會展開連線欄位並提示先架設伺服器，填入例如 `https://<your-host>.ts.net/`。原作者部署的舊私有 IP、placeholder 與 DuckDNS 設定仍會自動遷移到該部署目前的 Tailscale Serve URL；舊版把直連 API 的 URL／金鑰存在伺服器欄位，升級後首次讀取會搬到直連欄位並清空伺服器欄位；其他使用者自訂 HTTPS URL 保持原值。只有 localhost 與 loopback 位址可使用 HTTP；所有 LAN、tailnet 與公開主機都必須使用 HTTPS。App 設定、瀏覽工作階段與快取不納入 Android 系統備份。

連線失敗時，錯誤訊息會列出 App 實際使用的 API URL，並區分逾時、拒絕連線、DNS 與無路由。逾時依序檢查手機 Tailscale 狀態、MagicDNS URL、翻譯主機在線狀態，以及 Serve 是否正確轉送至 `127.0.0.1:8787`。

切換分頁或旋轉螢幕時，最近 8 個分頁的 WebView 導覽 history 會保留在 retained ViewModel，不會放進 Activity Binder state；開放瀏覽另將 WebView back/forward state 寫入 App 私有、不可備份的檔案，App process 終止後可還原上一頁／下一頁。隱密分頁不寫入此儲存。開放瀏覽的網站 Cookie 由預設 WebView Profile 持久管理；隱密瀏覽改用獨立且可刪除的 Profile。

## API 契約

### 雲端 API Gateway

Gemini、OpenAI、xAI 與 OpenRouter 請求一律先到翻譯伺服器。App 以 bearer token 對伺服器上傳一次服務商金鑰；伺服器使用 `CREDENTIAL_ENCRYPTION_KEY` 加密保存，並代為呼叫 Gemini `generateContent`、OpenAI Responses API、xAI Chat Completions 或 OpenRouter OpenAI-compatible Chat Completions。App 以結構化 JSON schema 要求每個段落 ID 恰好回傳一次，並在寫入 Room 快取前驗證 ID、模型與非空白譯文；這些 API 金鑰不會交給 WebView、小說頁面、DOM 或 DataStore（直連模式除外，見上方說明）。

模型清單由伺服器合併內建文字模型與帳號可用模型，並過濾語音、影像、嵌入與其他不適用於文字翻譯的模型。Room 快取以伺服器 Base URL、provider、模型 namespace、章節、原文雜湊及語言組合隔離。

### 模型清單

`GET <baseUrl>/v1/models` 預設回傳伺服器設定的本機模型與 LM Studio 公告模型。雲端模式使用 `GET <baseUrl>/v1/models?provider=gemini|openai|grok`，必須帶 bearer token，並回傳伺服器保存之帳號可用的文字模型與各自獨立快取命名空間。OpenRouter 使用 `provider=openrouter` 時只回傳 `openrouter/auto` 預設值；App 不請求其完整目錄，改由使用者手動輸入模型 ID。

```json
{
  "defaultModel": "qwen3.5-9b",
  "models": [
    {
      "id": "qwen3.5-9b",
      "cacheNamespace": "sha256:<model/prompt/cache schema hash>"
    }
  ]
}
```

### 翻譯

`POST <baseUrl>/v1/translate`

```json
{
  "chapterKey": "sha256:<canonical chapter URL hash>",
  "sourceLanguage": "auto",
  "targetLanguage": "zh-Hant-TW",
  "provider": "local_server",
  "model": "qwen3.5-9b",
  "cacheMode": "persistent",
  "items": [
    { "id": "nt-p-0123456789abcdef0123456789abcdef", "text": "..." }
  ]
}
```

```json
{
  "translations": [
    { "id": "nt-p-0123456789abcdef0123456789abcdef", "text": "...", "cached": false }
  ],
  "model": "qwen3.5-9b",
  "cacheNamespace": "sha256:<model/prompt/cache schema hash>"
}
```

本機翻譯在伺服器設定 `API_BEARER_TOKEN` 時帶入 `Authorization: Bearer <token>`；非 loopback 部署一律需要至少 32 字元 token，Gemini／OpenAI／xAI／OpenRouter 與 ChatGPT Web Provider 也需要此 token。Token 只在 App 與翻譯伺服器間的原生 HTTPS request 使用，不會交給 WebView。ChatGPT Web 不要求服務商 API 金鑰，登入狀態由伺服器主機的 browser bridge profile 管理。

App 對預設模型可由免 Token 的 `GET <baseUrl>/health` 取得明確的 `model` 與 `cacheNamespace`；其他已選模型則由 `GET <baseUrl>/v1/models` 取得對應 namespace。有效的 Room 快取身分包含：正規化 Base URL 雜湊、模型對應 namespace、章節、原文雜湊，以及來源／目標語言組合。伺服器、模型、提示版本或任一語言改變時不會誤套舊譯文。服務暫時離線時，App 可使用該伺服器與模型最近一次成功保存的 namespace，讓已看過內容仍可顯示。

每批最多 8 段且 Kotlin 字元數不超過 28,000，低於伺服器 30,000 字元上限。

## 架構

- `browser/`：DataStore 瀏覽工作階段，保存分頁與書籤；資料修復會保證至少保留一個分頁並移除重複書籤。
- `web/`：WebView 安全設定、Cookie／登入、HTTP(S) 導覽與使用者手勢新視窗轉送、靜態段落擷取、Base64 JSON 譯文渲染、顯示模式，以及頁面 generation／URL 驗證。未向網頁暴露 `addJavascriptInterface`。
- `translation/`：畫面優先／後續預取、批次控制、模型 namespace 與語言快取隔離、流程編排。
- `network/`：OkHttp 翻譯伺服器契約、模型清單、雲端憑證上傳、錯誤及 response ID／model／namespace 驗證。
- `cache/`：Room 譯文快取，以章節與原文 SHA-256 重用；不依賴易變動的 DOM id。
- `settings/`：DataStore 持久化翻譯方式、翻譯伺服器 URL／Token、直連 API 的 Base URL／金鑰（分開保存）、模型、各 API Provider 的手動模型名稱、來源語言、目標語言與原文／雙語／譯文精確模式；舊版 App 內的雲端金鑰會刪除，`show_original` 會遷移成對應模式。
- `ui/`：Compose 瀏覽器畫面、分頁／書籤面板、含顯示模式的翻譯設定與 actor/debounce 狀態管理；換頁或切換分頁會取消或忽略過期工作。

WebView 只允許 HTTP(S) 主頁導覽，停用檔案／content 存取與混合內容。使用者手勢觸發的新視窗由暫時 WebView 解析，首個 HTTP(S) URL 轉入目前分頁後立即銷毀，不提供額外原生橋接。所有譯文先序列化成 JSON 再 Base64 編碼，不把網站或 LLM 字串拼入 JavaScript 原始碼；每次套用前都比對目前 URL 與頁面 generation。

## 可攜性

App 只依賴標準 AndroidX、Room、DataStore 與 OkHttp；伺服器可代理 Gemini、OpenAI、xAI 或 OpenRouter，也可位於 Windows、macOS 或其他主機，只需維持 API 契約並修改 Base URL。本機預設 `qwen3.5-9b` 仍可由伺服器公告的其他模型取代。
