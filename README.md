# 宇城翻譯

「宇城翻譯」是以原生 Kotlin／Jetpack Compose 製作的 Android 小說瀏覽器，翻譯可由 VPN 後方的本地 LLM，或由同一台翻譯伺服器代理 Gemini、OpenAI GPT、xAI Grok API 完成。App 採 Safari 風格的內容優先版面，提供底部網址列、上一頁／下一頁、WebView Cookie 登入、分頁、書籤，以及原文／雙語／譯文三種顯示模式。進入章節後點按網址列旁的「文/A」，會先翻譯目前 viewport，再預取下方有限段落；已翻譯內容會在手機與伺服器快取，之後開啟相同內容可直接重用。主畫面不放常駐顯示模式列。

本機模式預設模型是 `qwen3.5-9b`，預設來源語言為自動偵測、目標語言為台灣繁體中文；長按「文/A」可選擇本機伺服器、Gemini API、OpenAI GPT API 或 xAI Grok API，於 App 輸入服務金鑰後交由翻譯伺服器加密保存、選擇模型，並調整語言與原文／雙語／譯文顯示模式。

## 第一版功能

- 搜尋或輸入 HTTP(S) 網址；像網址的輸入會自動補上 `https://`，其他文字使用 Google 查詢。
- 上一頁、下一頁與一般 WebView 瀏覽；Cookie 由 Android WebView 管理，可支援網站登入流程。
- Safari 風格起始頁與全螢幕分頁總覽；網頁向下捲動時底部網址列會縮成浮動膠囊，向上捲動則展開，從網址列或工具列向上滑可直接開啟分頁總覽。
- 分頁總覽底部可在左側「隱密瀏覽」與右側「開放瀏覽」之間切換；隱密分頁僅存於記憶體，並使用獨立 WebView Profile 隔離 Cookie 與網站儲存，關閉最後一個隱密分頁或重啟 App 後清除。
- 分頁的新增、切換、關閉，以及書籤的新增、開啟、刪除；分頁清單、網址、標題與書籤會持久保存。
- 點按「文/A」翻譯目前頁面；長按開啟含翻譯方式、API 金鑰、模型與顯示模式的翻譯設定。
- 原文、雙語、譯文三種顯示模式會精確持久化；翻譯中仍可捲動，並會提前處理後續內容。
- Room 手機快取與 SQLite 伺服器快取；翻譯服務、模型、提示版本、來源語言及目標語言不同時，不會誤用其他設定的譯文。

## 安全邊界先看這裡

- WireGuard peer 的公開端點是 `luis1218.duckdns.org:51820`（UDP）。它**不是**翻譯 API URL。
- App 的 API URL 必須是 WireGuard 可路由的私有位址，例如 `http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/`。
- 路由器只需轉送 WireGuard 的 UDP `51820`；不要轉送翻譯 API 的 TCP `8000/8787`，也不要把 LM Studio 的 TCP `1234` 暴露到公網。
- App 以原生 HTTP client 呼叫翻譯伺服器；API token 不會注入小說頁面或 DOM。
- Gemini、OpenAI 與 xAI 金鑰由 App 一次傳給翻譯伺服器，使用伺服器的 `CREDENTIAL_ENCRYPTION_KEY` 加密後保存；App、WebView、小說頁面與 DOM 都不保存服務商金鑰。
- App 只允許私有／本機 API 位址使用 HTTP；公開 API hostname 必須使用 HTTPS。HTTP 小說頁仍可由 WebView 顯示。

## 架構

```mermaid
flowchart LR
    A["宇城翻譯 Android App<br/>瀏覽器 UI、WebView、DataStore、Room 快取"]
    W["WireGuard / PiVPN<br/>luis1218.duckdns.org:51820 UDP"]
    S["翻譯 API<br/>私有位址 :8787"]
    C[("持久化翻譯快取")]
    L["LM Studio<br/>localhost :1234<br/>預設 qwen3.5-9b"]
    P["Gemini / OpenAI / xAI<br/>官方 HTTPS API"]

    A -->|"加密通道內的 HTTP/JSON"| W
    W -->|"僅路由私有 API"| S
    S <--> C
    S -->|"OpenAI-compatible API"| L
    S -->|"服務商 API 金鑰與 HTTPS 代理"| P
```

本機模式透過 `GET /v1/models` 取得伺服器設定的預設模型、LM Studio 公告模型及各模型的 `cacheNamespace`；雲端模式由同一端點依 provider 回傳內建與帳號可用的文字模型。翻譯請求都會明確帶入選定的 provider、模型與語言。詳細資料流與隱私邊界見[系統架構](docs/architecture.md)。

## 專案目錄

| 目錄 | 用途 |
| --- | --- |
| `android-app/` | 宇城翻譯 Android App（minSdk 26，target/compileSdk 35） |
| `server/` | 可在 Windows 或 macOS 執行的本地翻譯 API |
| `docs/` | 網路、部署、維運及驗收文件 |
| `docker-compose.yml` | 跨平台容器啟動方式（選用 Docker 時） |

## 最短啟動流程

雲端 API 也需要下列翻譯伺服器與 WireGuard／HTTPS 連線：App 只把服務商金鑰送至翻譯伺服器加密保存，之後由伺服器代理服務商 HTTPS API。只有本機 LLM 模式需要 LM Studio。

1. 在 LM Studio 載入 `qwen3.5-9b` 或其他要使用的模型，啟動 OpenAI-compatible local server。使用 Compose 時需開啟 **Serve on Local Network** 與 **Require Authentication**，並把 LM Studio token 填入 `server/.env` 的 `LM_STUDIO_API_KEY`；直接在 host 執行 API 時，讓 LM Studio 保持 loopback-only。
2. Windows 不使用 Docker 時，執行根目錄的 `快速啟動伺服器.bat`。首次會建立 `server/.venv`、安裝 runtime dependencies，並從範本建立 `server/.env`。啟動器會顯示實際 bind 與應填入 App 的 URL；預設只監聽 `127.0.0.1:8787`，要讓手機經 VPN 存取時，先在 `server/.env` 設定長隨機 `API_BEARER_TOKEN`，再將 `APP_HOST` 改為翻譯主機私有位址。要使用 Gemini／OpenAI／xAI，另設定一次 `CREDENTIAL_ENCRYPTION_KEY`。
3. 使用 Docker 時，建立 server 設定並啟動翻譯 API：

   ```powershell
   if (!(Test-Path .env)) { Copy-Item .env.example .env }
   if (!(Test-Path server\.env)) { Copy-Item server\.env.example server\.env }
   # 在 .env 設定 API_PUBLISH_ADDRESS=<TRANSLATION_SERVER_PRIVATE_IP>
   # 在 server\.env 設定長隨機 API_BEARER_TOKEN，並在 App 填入同一 token
   docker compose config --quiet
   docker compose up -d --build
   curl.exe http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/ready
   ```

   macOS 的設定命令改成 `[ -f .env ] || cp .env.example .env` 與 `[ -f server/.env ] || cp server/.env.example server/.env`，`curl.exe` 改成 `curl`。Compose 預設只發布在 loopback；必須明確填入翻譯主機私有位址，手機才可經 VPN 存取。其他啟動方式見 [Windows／macOS 部署指南](docs/deployment.md)。
4. 由 PiVPN 產生手機 peer，確認設定內有：

   ```ini
   Endpoint = luis1218.duckdns.org:51820
   ```

5. 手機連上 WireGuard；本環境 App 預設 API URL 是已驗證的 Windows WireGuard 位址 `http://10.119.214.6:8787/`。舊版未標記的 `http://10.6.0.1:8787/` 會升級到此位址；長按「文/A」可修改位址並填入相同 API token。遷移到 Mac 或更換 VPN 位址時，改填新主機的 `http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/`。
6. 從下方網址列搜尋或輸入小說網址，進入章節後點按「文/A」。畫面內段落優先，向下捲動會預取，完成結果會寫入快取；要切換原文、雙語或譯文時，長按「文/A」進入翻譯設定。

> Docker 不是必要條件。伺服器可直接在 Windows 或 macOS 執行；只要 API 契約與私有 Base URL 不變，App 不依賴伺服器作業系統。

## 文件

- [Android App 使用與 API 契約](android-app/README.md)
- [系統架構、資料流與威脅模型](docs/architecture.md)
- [PiVPN、Windows、macOS 與 Docker 部署](docs/deployment.md)
- [快取備份、還原與清除](docs/operations.md)
- [端對端驗收清單](docs/acceptance.md)

## 開發驗證

各元件的精確命令以其目錄內設定為準；完整端對端步驟見[驗收清單](docs/acceptance.md)。常用入口：

```powershell
# Android（Windows）
cd android-app
.\gradlew.bat testDebugUnitTest

# Server（先安裝 server 的 test dependencies）
cd server
python -m pytest
```

macOS 將 Gradle 命令改為 `./gradlew testDebugUnitTest`。
