# 宇城翻譯 Android App

原生 Kotlin／Jetpack Compose 小說瀏覽器，內嵌受限 WebView，並透過 VPN 後方的本地翻譯 API 呼叫 LM Studio。畫面採一般手機瀏覽器配置：頂部分頁列與搜尋／網址列、網址列旁「文/A」翻譯鍵、原文／雙語／譯文切換，以及底部上一頁、下一頁、書籤與分頁操作列。

## 環境

- Android 8.0（API 26）以上
- JDK 17
- Android SDK 35
- Gradle Wrapper 8.9（已納入專案）

```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
.\gradlew.bat installDebug
```

Debug APK 位於 `app/build/outputs/apk/debug/app-debug.apk`。

## 使用方式

1. 先在 Android 系統完成 WireGuard 連線；PiVPN 端點是 `luis1218.duckdns.org:51820`。
2. 開啟「宇城翻譯」。在頂部欄位輸入完整網址、網域或搜尋文字，再按鍵盤的前往動作：
   - `https://...` 或 `http://...` 會直接開啟；
   - 看似網域的輸入會自動補上 `https://`；
   - 其他文字會送到 DuckDuckGo 搜尋。
3. 使用底部上一頁／下一頁瀏覽；網站 Cookie、DOM storage 與登入流程由 WebView 管理。使用者手勢開啟的 HTTP(S) 新視窗連結會導回目前 WebView，非 HTTP(S) 主頁導覽會被阻擋。
4. 使用頂部分頁列或底部分頁清單新增、切換、關閉分頁；使用底部書籤按鈕加入、開啟或刪除書籤。分頁 URL／標題、目前分頁與書籤會由 DataStore 持久保存。
5. 進入章節後點按網址列旁的「文/A」。App 會優先翻譯畫面內段落；捲動停止約 320 ms 後預取接下來的段落。
6. 使用頁面上方的「原文／雙語／譯文」切換顯示：
   - **原文**：隱藏已插入的譯文；
   - **雙語**：原文與譯文並列；
   - **譯文**：隱藏已有譯文的原文段落，尚未翻譯的內容仍保留，避免頁面在漸進翻譯時出現空白。
7. 長按「文/A」開啟翻譯設定，可選擇 LLM、來源語言、目標語言、是否顯示原文，以及 API Base URL／Token。儲存後設定會由 DataStore 保留；模型選單來自 `GET <baseUrl>/v1/models`。
8. 再次開啟相同內容時，App 會依原文雜湊套用 Room 本機快取；設定內可清除全部譯文快取。

HTTP API Base URL 預設為 `http://10.6.0.1:8787/`，僅接受 localhost、`.local`、私有／VPN／CGNAT IP 使用 HTTP；公開主機必須使用 HTTPS。WireGuard endpoint 不是 HTTP URL。App 設定、瀏覽工作階段與快取不納入 Android 系統備份。

切換分頁或旋轉螢幕時，最近 8 個分頁的 WebView 導覽 history 會保留在 retained ViewModel，不會放進 Activity Binder state；App process 被系統終止後則依 DataStore 的最後 URL 重新載入。網站 Cookie 由 WebView 的持久 Cookie 儲存區管理，不受這項分頁狀態上限影響。

## API 契約

### 模型清單

`GET <baseUrl>/v1/models` 不需 API token，回傳伺服器設定的預設模型與 LM Studio 公告模型的聯集，並為每個模型提供獨立快取命名空間。設定的預設模型即使暫時未被 LM Studio 公告，也會保留在清單中；可用性另由 `/ready` 驗證。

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
  "model": "qwen3.5-9b",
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

若伺服器設定 `API_BEARER_TOKEN`，App 只在 `POST /v1/translate` 的原生 HTTP request 加入 `Authorization: Bearer <token>`。Token 不會交給 WebView。

App 對預設模型可由免 Token 的 `GET <baseUrl>/health` 取得明確的 `model` 與 `cacheNamespace`；其他已選模型則由 `GET <baseUrl>/v1/models` 取得對應 namespace。有效的 Room 快取身分包含：正規化 Base URL 雜湊、模型對應 namespace、章節、原文雜湊，以及來源／目標語言組合。伺服器、模型、提示版本或任一語言改變時不會誤套舊譯文。服務暫時離線時，App 可使用該伺服器與模型最近一次成功保存的 namespace，讓已看過內容仍可顯示。

每批最多 8 段且 Kotlin 字元數不超過 28,000，低於伺服器 30,000 字元上限。

## 架構

- `browser/`：DataStore 瀏覽工作階段，保存分頁與書籤；資料修復會保證至少保留一個分頁並移除重複書籤。
- `web/`：WebView 安全設定、Cookie／登入、HTTP(S) 導覽與使用者手勢新視窗轉送、靜態段落擷取、Base64 JSON 譯文渲染、顯示模式，以及頁面 generation／URL 驗證。未向網頁暴露 `addJavascriptInterface`。
- `translation/`：畫面優先／後續預取、批次控制、模型 namespace 與語言快取隔離、流程編排。
- `network/`：OkHttp 模型清單與翻譯 API 契約、Bearer Token、錯誤及 response ID／model／namespace 驗證。
- `cache/`：Room 譯文快取，以章節與原文 SHA-256 重用；不依賴易變動的 DOM id。
- `settings/`：DataStore 持久化 API Base URL、選填 Token、模型、來源語言、目標語言與顯示原文偏好。
- `ui/`：Compose 瀏覽器畫面、分頁／書籤面板、翻譯設定與 actor/debounce 狀態管理；換頁或切換分頁會取消或忽略過期工作。

WebView 只允許 HTTP(S) 主頁導覽，停用檔案／content 存取與混合內容。使用者手勢觸發的新視窗由暫時 WebView 解析，首個 HTTP(S) URL 轉入目前分頁後立即銷毀，不提供額外原生橋接。所有譯文先序列化成 JSON 再 Base64 編碼，不把網站或 LLM 字串拼入 JavaScript 原始碼；每次套用前都比對目前 URL 與頁面 generation。

## 可攜性

App 只依賴標準 AndroidX、Room、DataStore 與 OkHttp；伺服器位於 Windows、macOS 或其他主機不影響 App，只需維持 API 契約並修改 Base URL。資料庫與網路邏輯不依賴 LM Studio 本身，預設 `qwen3.5-9b` 也可由伺服器公告的其他模型取代。
