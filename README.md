# 本地 LLM 小說翻譯器

Android App 內建小說閱讀 WebView；進入章節後按下「翻譯」，會先翻譯目前 viewport 內段落，再預取後續有限段落。手機與伺服器都會以章節／段落內容雜湊保存快取，已讀且內容未變的章節再次開啟時可直接套用繁體中文；模型或提示版本改變時，server 的不透明 `cacheNamespace` 會隔離 App 舊快取。

## 安全邊界先看這裡

- WireGuard peer 的公開端點是 `luis1218.duckdns.org:51820`（UDP）。它**不是**翻譯 API URL。
- App 的 API URL 必須是 WireGuard 可路由的私有位址，例如 `http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/`。
- 路由器只需轉送 WireGuard 的 UDP `51820`；不要轉送翻譯 API 的 TCP `8000/8787`，也不要把 LM Studio 的 TCP `1234` 暴露到公網。
- App 以原生 HTTP client 呼叫 API；API token 不會注入小說頁面或 DOM。
- App 只允許私有／本機 API 位址使用 HTTP；公開 API hostname 必須使用 HTTPS。HTTP 小說頁仍可由 WebView 顯示。

## 架構

```mermaid
flowchart LR
    A["Android App<br/>WebView、段落排程、Room 快取"]
    W["WireGuard / PiVPN<br/>luis1218.duckdns.org:51820 UDP"]
    S["翻譯 API<br/>私有位址 :8787"]
    C[("持久化翻譯快取")]
    L["LM Studio<br/>localhost :1234<br/>qwen3.5-9b"]

    A -->|"加密通道內的 HTTP/JSON"| W
    W -->|"僅路由私有 API"| S
    S <--> C
    S -->|"OpenAI-compatible API"| L
```

詳細資料流與隱私邊界見 [系統架構](docs/architecture.md)。

## 專案目錄

| 目錄 | 用途 |
| --- | --- |
| `android-app/` | Android App（minSdk 26，target/compileSdk 35） |
| `server/` | 可在 Windows 或 macOS 執行的本地翻譯 API |
| `docs/` | 網路、部署、維運及驗收文件 |
| `docker-compose.yml` | 跨平台容器啟動方式（若採 Docker） |

## 最短啟動流程

1. 在 LM Studio 載入 `qwen3.5-9b`，啟動 OpenAI-compatible local server。使用下方 Compose 時需開啟 **Serve on Local Network** 與 **Require Authentication**，並把 LM Studio token 填入 `server/.env` 的 `LM_STUDIO_API_KEY`；若直接在 host 執行 API，則讓 LM Studio 保持 loopback-only。
2. Windows 不使用 Docker 時，直接執行根目錄的 `快速啟動伺服器.bat`。首次會建立 `server/.venv`、安裝 runtime dependencies，並從範本建立 `server/.env`。預設只監聽 `127.0.0.1:8787`；要讓手機經 VPN 存取時，先在 `server/.env` 設定長隨機 `API_BEARER_TOKEN`，再將 `APP_HOST` 改為翻譯主機私有位址。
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

5. 手機連上 WireGuard；在 App 設定 API URL 為 `http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/`。只有當 API 確實部署在 VPN gateway 或其反向代理上，才使用預設值 `http://10.6.0.1:8787/`。
6. 輸入小說網址並前往章節，按「翻譯」。畫面內段落優先，向下捲動會預取，完成的結果會寫入快取。

> App 的目標語言固定為 `zh-Hant-TW`。LM Studio 與模型名稱、API 私有位址都可由設定調整，方便將伺服器由 Windows 搬到 macOS。

## 文件

- [系統架構、資料流與威脅模型](docs/architecture.md)
- [PiVPN、Windows、macOS 與 Docker 部署](docs/deployment.md)
- [快取備份、還原與清除](docs/operations.md)
- [端對端驗收清單](docs/acceptance.md)

## 開發驗證

各元件的精確命令以其目錄內設定為準；完整端對端步驟見 [驗收清單](docs/acceptance.md)。常用入口：

```powershell
# Android（Windows）
cd android-app
.\gradlew.bat testDebugUnitTest

# Server（先安裝 server 的 test dependencies）
cd server
python -m pytest
```

macOS 將 Gradle 命令改為 `./gradlew testDebugUnitTest`。
