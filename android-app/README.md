# 小說沉浸翻譯 Android App

原生 Kotlin / Jetpack Compose App，內嵌受限 WebView。使用者開啟小說章節後按「翻譯」，App 會優先翻譯畫面內段落並預取後續內容，以保留原文的雙語樣式插回頁面。

## 環境

- Android 8.0（API 26）以上
- JDK 17
- Android SDK 35
- Gradle Wrapper 8.9（已納入專案）

```powershell
./gradlew.bat testDebugUnitTest
./gradlew.bat assembleDebug
./gradlew.bat installDebug
```

Debug APK 位於 `app/build/outputs/apk/debug/app-debug.apk`。

## 使用方式

1. 先在 Android 系統完成 WireGuard 連線；PiVPN 端點是 `luis1218.duckdns.org:51820`。
2. 開啟 App，於「伺服器設定」確認 HTTP API Base URL。預設值為 `http://10.6.0.1:8787/`。WireGuard 端點不是 HTTP URL，請勿填入 Base URL。
3. 填入伺服器設定的 API Token；App 以 `Authorization: Bearer <token>` 傳送。只在 loopback 開發模式可留空，發布到 VPN／LAN 介面時應設定長隨機值。
4. 輸入小說章節 HTTP(S) 網址並按「前往」。
5. 進入章節後按「翻譯」。畫面內段落先翻譯，捲動停止約 320 ms 後預取接下來的段落。
6. 再次開啟同一章時，App 會依原文雜湊套用 Room 本機快取；設定內可清除全部譯文快取。

HTTP API Base URL 僅接受 localhost、`.local`、私有／VPN／CGNAT IP；公開主機必須使用 HTTPS。App 設定與快取不納入 Android 系統備份。

## API 契約

`POST <baseUrl>/v1/translate`

```json
{
  "chapterKey": "sha256:<canonical chapter URL hash>",
  "sourceLanguage": "auto",
  "targetLanguage": "zh-Hant-TW",
  "items": [{ "id": "nt-p-0123456789abcdef0123456789abcdef", "text": "..." }]
}
```

```json
{
  "translations": [{ "id": "nt-p-0123456789abcdef0123456789abcdef", "text": "...", "cached": false }],
  "model": "qwen3.5-9b",
  "cacheNamespace": "sha256:<model/prompt/cache schema hash>"
}
```

App 會以免 Token 的 `GET <baseUrl>/health` 取得 `cacheNamespace`。Room key 同時包含正規化 Base URL 雜湊、namespace、章節、原文雜湊與目標語言；模型、提示或伺服器改變後不會誤套舊譯文。健康檢查離線時，會使用該 Base URL 最近一次成功保存的 namespace，讓已看過章節仍可離線顯示。

每批最多 8 段且 Kotlin 字元數不超過 28,000，低於伺服器 30,000 字元上限。

## 架構

- `web/`：WebView 安全設定、靜態段落擷取腳本、Base64 JSON 譯文渲染與頁面 generation/URL 驗證。未向網頁暴露 `addJavascriptInterface`。
- `translation/`：畫面優先／後續預取、批次控制、namespace 協調與流程編排。
- `network/`：OkHttp API 契約、Bearer Token、錯誤與 response ID 驗證。
- `cache/`：Room 譯文快取，以章節與原文 SHA-256 重用；不依賴易變動的 DOM id。
- `settings/`：DataStore 持久化 Base URL 與選填 Token。
- `ui/`：Compose 畫面與 actor/debounce 狀態管理；換頁會取消進行中的請求。

WebView 只允許 HTTP(S) 主頁導覽，停用檔案／content 存取、混合內容與多視窗。所有回寫內容先序列化成 JSON 再 Base64 編碼，不把網站或 LLM 字串拼入 JavaScript 原始碼；每次套用前都比對目前 URL 與頁面 generation。

## 可攜性

App 只依賴標準 AndroidX、Room、DataStore 與 OkHttp；伺服器位於 Windows、macOS 或其他主機不影響 App，只需保持 API 契約並修改 Base URL。資料庫與網路邏輯均不依賴 LM Studio 本身。
