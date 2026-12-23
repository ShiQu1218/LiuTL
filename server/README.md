# 本地小說翻譯伺服器

Python 3.11+ / FastAPI 服務，透過 LM Studio、Gemini／OpenAI／xAI／OpenRouter API 或本機 ChatGPT Web Browser Bridge 翻譯段落，並以 SQLite 持久化逐段快取。相同章節、provider、模型、來源語言、目標語言及原文再次送入時，不會重跑模型。

## 本機啟動

先在 LM Studio 載入 `qwen3.5-9b`，開啟 Local Server（預設 `http://127.0.0.1:1234/v1`）。

```powershell
cd server
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -e ".[test]"
Copy-Item .env.example .env
# 手機要連線時，設定 MagicDNS API_EXPOSURE_HOST、至少 32 字元的
# API_BEARER_TOKEN、TAILSCALE_SERVE_ENABLED=true；雲端 API 另需加密 key。
python -m app
```

macOS / Linux 僅需將啟用虛擬環境的指令換成：

```bash
source .venv/bin/activate
```

直接執行時 API 只監聽 `127.0.0.1:8787`。手機透過 Tailscale Serve 的 MagicDNS HTTPS 入口連線；server 仍要求至少 32 字元的 `API_BEARER_TOKEN`。使用雲端 API 時還需設定 `CREDENTIAL_ENCRYPTION_KEY`。容器映像內部使用 `8000`，由 Compose 映射為 host loopback `8787`。OpenAPI 文件位於 `/docs`。

Windows 可從專案根目錄執行 `backend-launcher.bat`。它與 `python -m app` 使用相同的 `server/.env`，並依有效設定輸出例如：

```text
Translation API bind: http://127.0.0.1:8787
Tailscale Serve target: http://127.0.0.1:8787
App API URL: https://<your-host>.ts.net/
```

輸出必須與 listener 及 App 設定一致。App 只填 MagicDNS HTTPS URL，不填 backend bind 位址。

若要同時管理 API、Tailscale Serve 與 ChatGPT Web Bridge，可雙擊專案根目錄的 `啟動後端控制台.bat`。控制台提供個別啟動／停止、全部啟動／停止、ChatGPT 登入、編輯 `.env` 與即時日誌；關閉控制台時會先停止由它管理的服務。指令列入口仍可使用。

控制台會監看翻譯 API 與 ChatGPT Web Bridge：服務異常結束時，依 2／5／15／30／60 秒退避自動重啟，連續 5 次失敗後停止並在日誌提示。每個服務的狀態下方有第二行健康狀態，包含 LM Studio 是否可用與 ChatGPT 是否已登入。可勾選「開啟控制台時自動啟動全部服務」。日誌同時保存於 `server/data/logs/backend-control.log`。修改 `.env` 後按「全部重新啟動」即可套用；僅 Tailscale Serve 相關設定需重新開啟控制台。

手機 HTTPS 入口由控制台管理 Tailscale Serve。將下列值放入 `server/.env`：

```env
APP_HOST=127.0.0.1
APP_PORT=8787
API_EXPOSURE_HOST=<your-host>.ts.net
API_BEARER_TOKEN=<AT_LEAST_32_RANDOM_CHARACTERS>
TAILSCALE_SERVE_ENABLED=true
TAILSCALE_EXECUTABLE=
```

控制台會先驗證目前節點在線、`API_EXPOSURE_HOST` 等於本機 MagicDNS，再持久執行 `tailscale serve --bg --yes http://127.0.0.1:8787`。若節點已有其他 Serve 設定，控制台會顯示衝突而保留原設定。停止時也只會重設由本專案辨識的 loopback API 路由。修改上述設定後，請重新開啟控制台。

tailnet 首次使用 Serve 時，Tailscale CLI 會提供 `login.tailscale.com/f/serve` 的一次性授權網址；控制台會自動開啟該頁。由 tailnet 管理員登入並啟用 HTTPS 後，再按一次「啟動」即可。

### ChatGPT Web Browser Bridge

Bridge 與後端需直接在同一台主機執行。它只監聽 `127.0.0.1:8765`，使用外部持久化 browser profile 保存登入狀態，並以 SSE 將累積回覆串流給 `ChatGPTWebProvider`。翻譯取消或逾時時，provider 會呼叫 cancel endpoint，worker 會停止目前 ChatGPT 回覆。Bridge 預設使用系統安裝的 Google Chrome channel；profile 與一般 Chrome 瀏覽資料分離。

```powershell
cd server
.\.venv\Scripts\Activate.ps1
python -m pip install -e ".[chatgpt-web]"
python -m playwright install chromium
python -m app.chatgpt_web_bridge login
# 另一個終端持續執行：
python -m app.chatgpt_web_bridge serve
```

若 Google OAuth 顯示「這個瀏覽器或應用程式可能有安全疑慮」，改以一般 Chrome 直接開啟同一個 bridge profile 完成登入，關閉該視窗後再啟動 bridge：

```powershell
$profile = "$env:LOCALAPPDATA\NovelTranslator\chatgpt-web-profile"
& "$env:ProgramFiles\Google\Chrome\Application\chrome.exe" "--user-data-dir=$profile" --new-window "https://chatgpt.com/"
```

macOS／Linux 將虛擬環境執行檔路徑換成 `.venv/bin/python`。預設 profile 位於 Windows 的 `%LOCALAPPDATA%\NovelTranslator\chatgpt-web-profile`，其他平台位於 `$XDG_DATA_HOME/NovelTranslator/chatgpt-web-profile` 或 `~/.local/share/NovelTranslator/chatgpt-web-profile`。可用 `CHATGPT_WEB_PROFILE_DIR` 指定其他 repository 外路徑。使用者只在開啟的瀏覽器登入；bridge 不接收或另存密碼。若主機改用 Edge，可在啟動時加入 `--browser-channel msedge`；`--browser-channel chromium` 則使用 Playwright Chromium。完成登入後可於 `.env` 設定 `CHATGPT_WEB_HEADLESS=true`，重啟 Bridge 後 Chrome 不會顯示視窗，但 Bridge 與其背景 browser process 仍需保持執行才能接收翻譯請求。若回傳 `chatgpt_web_browser_verification_required`，請將此設定改回 `false`、重啟 Bridge，並在可見的瀏覽器完成互動式驗證。

此 provider 只能搭配 direct-host 後端（直接執行或後端控制台）。Docker 部署可使用本機 LLM 與 API Provider，但不支援 ChatGPT Web：Bridge 必須在主機桌面上操作已登入的瀏覽器，且刻意只監聽主機的 `127.0.0.1`，容器內的 `127.0.0.1` 指向容器本身，連不到它（請求會回 503 `chatgpt_web_bridge_unavailable`）。要用 ChatGPT Web 時，請改用直接執行或後端控制台啟動伺服器。ChatGPT UI 改版時，只需維護 `app/chatgpt_web_bridge/selectors.py` 與封裝的 browser automation。

## API

### 健康與就緒檢查

- `GET /health`：僅確認 API 程序運作，適合容器健康檢查；保持免 token，並回傳 configured default 的 `model` 與不透明 `cacheNamespace`。
- `GET /ready`：確認 SQLite 可讀取、LM Studio `/v1/models` 可連線，且設定的模型 ID 與 LM Studio 公告的 identifier 完全一致；異常時回傳結構化 `503`。此端點在 tailnet／Serve 邊界內保持免 token，會顯示模型 ID 與 `cacheNamespace`。
- `GET /v1/models`：未指定 provider 時，合併 configured default 與 LM Studio 公告模型、依 ID 去重，並為每個模型回傳獨立的 `cacheNamespace`。configured default 即使暫時未被 LM Studio 公告也會列出；實際可用性由 `/ready` 驗證。此本機模式清單與健康檢查相同，在 tailnet／Serve 邊界內保持免 token。
- `GET /v1/models?provider=gemini|openai|grok`：回傳該雲端服務的內建文字模型，並在伺服器已有加密憑證時合併帳號可用模型；需要 `API_BEARER_TOKEN`。
- `GET /v1/models?provider=openrouter`：只回傳 `openrouter/auto` 預設模型，不讀取 OpenRouter 龐大的遠端目錄；其他模型 ID 由 App 手動輸入後透過翻譯請求使用。
- `GET /v1/models?provider=chatgpt_web`：透過 localhost bridge 驗證登入狀態並回傳 `chatgpt-web`；需要 `API_BEARER_TOKEN`。

健康檢查格式：

```json
{
  "status": "ok",
  "version": "0.2.1",
  "model": "qwen3.5-9b",
  "cacheNamespace": "sha256:…"
}
```

模型清單格式：

```json
{
  "defaultModel": "qwen3.5-9b",
  "models": [
    {
      "id": "qwen3.5-9b",
      "cacheNamespace": "sha256:…"
    }
  ]
}
```

`cacheNamespace` 是由模型、`PROMPT_VERSION`、程式內的 `PROMPT_REVISION` 與快取 schema 版本雜湊而成，不包含提示詞原文。App 應將它納入本機快取 key；值改變時不要沿用舊譯文。

### 雲端 API 憑證

App 將服務商 API 金鑰傳給這兩個受 token 保護的端點；伺服器只回傳「是否已設定」，不會回傳金鑰：

- `GET /v1/providers`
- `PUT /v1/providers/{gemini|openai|grok|openrouter}/credential`

上傳範例：

```http
PUT /v1/providers/openai/credential
Authorization: Bearer <gateway-token>
Content-Type: application/json

{"apiKey":"<OPENAI_API_KEY>"}
```

伺服器以 `CREDENTIAL_ENCRYPTION_KEY` 的 Fernet key 加密後存入同一個 SQLite 檔。設定或輪替此值前請備份資料；變更為不同 key 後，舊憑證不再可解密，需在 App 重新輸入。雲端 provider 一律要求已設定 `API_BEARER_TOKEN`，避免未驗證的裝置上傳或使用服務商憑證。

### 翻譯

`POST /v1/translate`

```json
{
  "chapterKey": "https://example.test/book/1/chapter/2",
  "provider": "local_server",
  "sourceLanguage": "ja",
  "targetLanguage": "zh-Hant-TW",
  "model": "qwen3.5-9b",
  "cacheMode": "persistent",
  "items": [
    { "id": "p-001", "text": "原文第一段" },
    { "id": "p-002", "text": "原文第二段" }
  ]
}
```

`provider` 可為 `local_server`、`gemini`、`openai`、`grok`、`openrouter` 或 `chatgpt_web`；省略時為 `local_server`。`model` 可省略；本機模式使用 `TRANSLATION_MODEL`，API 模式使用各 provider 預設模型，ChatGPT Web 使用 `chatgpt-web`。Gemini、OpenAI、xAI 與 OpenRouter 的模型名稱都可手動指定；OpenRouter 使用 `provider/model` ID，例如 `anthropic/claude-sonnet-4.6`。`cacheMode` 預設為 `persistent`；設為 `ephemeral` 時略過伺服器譯文快取並強制術語脈絡為當次 session，不會寫入 SQLite 譯文或詞表。不同 provider 或模型會使用不同的伺服器與 App 快取 namespace。

回應順序與輸入一致：

```json
{
  "translations": [
    { "id": "p-001", "text": "翻譯第一段", "cached": false },
    { "id": "p-002", "text": "翻譯第二段", "cached": true }
  ],
  "model": "qwen3.5-9b",
  "cacheNamespace": "sha256:…"
}
```

設定 `API_BEARER_TOKEN` 後，翻譯請求需加上：

```http
Authorization: Bearer <token>
```

雲端 provider 需要此 token 且會由伺服器讀取已加密保存的服務商憑證，再透過官方 HTTPS API 請求翻譯。服務商金鑰不會出現在 App 翻譯 response、模型清單或 API log。

## 設定

| 環境變數 | 預設值 | 說明 |
| --- | --- | --- |
| `APP_HOST` | `127.0.0.1` | API backend 監聽位址；直接執行維持 loopback |
| `APP_PORT` | `8787`（直接執行） | API 連接埠；Dockerfile 會覆寫為容器內 `8000` |
| `API_EXPOSURE_HOST` | 空 | Tailscale Serve 的完整 `.ts.net` MagicDNS hostname；設定後強制要求長 token |
| `TAILSCALE_SERVE_ENABLED` | `false` | 控制台啟用／管理 private HTTPS Serve；啟用後驗證 MagicDNS 與 loopback boundary |
| `TAILSCALE_EXECUTABLE` | 空 | 選用的 Tailscale CLI 完整路徑；Windows 與常見 Unix 路徑會自動偵測 |
| `LOG_LEVEL` | `info` | Uvicorn log level |
| `LM_STUDIO_BASE_URL` | `http://127.0.0.1:1234/v1` | LM Studio API 根網址 |
| `TRANSLATION_MODEL` | `qwen3.5-9b` | 模型 ID；也是快取鍵的一部分 |
| `PROMPT_VERSION` | `1` | 手動讓舊譯文快取失效時遞增；程式內的提示詞更新由 `PROMPT_REVISION` 自動處理 |
| `LM_STUDIO_API_KEY` | 空 | LM Studio 自身的選用 bearer token |
| `LM_STUDIO_TIMEOUT_SECONDS` | `120` | 翻譯逾時秒數 |
| `LM_STUDIO_READY_TIMEOUT_SECONDS` | `5` | 就緒檢查逾時秒數 |
| `LM_STUDIO_MAX_TOKENS` | `8192` | 每批最大輸出 token |
| `SQLITE_PATH` | `./data/translations.db` | SQLite 檔案位置 |
| `CACHE_RETENTION_DAYS` | `180` | 啟動時刪除超過此天數未更新的翻譯快取 |
| `API_BEARER_TOKEN` | 空 | 雲端與非 loopback 部署必填；遠端至少 32 字元 |
| `CREDENTIAL_ENCRYPTION_KEY` | 空 | 雲端 provider 憑證的 Fernet 加密 key；啟用雲端 API 時必填 |
| `CLOUD_API_TIMEOUT_SECONDS` | `600` | 雲端翻譯請求逾時秒數；Android App 會保留額外緩衝以接收逾時回應 |
| `REQUEST_DEADLINE_SECONDS` | `540` | 單一翻譯請求所有 provider 呼叫（LM Studio、雲端、ChatGPT Web，含切分重試、排隊等待與連結修復）的總時限；上限 600 秒，須低於 App 的 660 秒讀取逾時（readTimeout）。逾時前已完成的段落照常回傳並寫入快取，未完成的段落以 `request_deadline_exceeded` 標為失敗；全部未完成時回傳 504。舊名稱 `CLOUD_REQUEST_DEADLINE_SECONDS` 仍可使用 |
| `CLOUD_MODELS_TIMEOUT_SECONDS` | `15` | 雲端模型清單請求逾時秒數 |
| `CHATGPT_WEB_BRIDGE_URL` | `http://127.0.0.1:8765` | ChatGPT Web bridge；只接受明確 IPv4 loopback URL |
| `CHATGPT_WEB_BRIDGE_SECRET` | 空（後端控制台自動產生） | backend 與 bridge 共用的 `X-Bridge-Secret`；bridge 未設定時拒絕啟動，並拒絕沒帶正確值的 `/v1/*` 呼叫 |
| `CHATGPT_WEB_TIMEOUT_SECONDS` | `180` | Browser translation 與 bridge stream 逾時秒數 |
| `CHATGPT_WEB_MODELS_TIMEOUT_SECONDS` | `15` | Bridge 登入／模型狀態檢查逾時秒數 |
| `MAX_BATCH_ITEMS` | `50` | 單次最多段落數 |
| `MAX_ITEM_CHARS` | `12000` | 單段最多字元數 |
| `MAX_BATCH_CHARS` | `30000` | 單次合計最多字元數 |
| `MAX_REQUEST_BYTES` | `512000` | JSON 解析前套用的完整 request body 位元組上限 |

首次啟用雲端 provider 時，在伺服器主機產生並保存一組 Fernet key：

```powershell
python -c "from cryptography.fernet import Fernet; print(Fernet.generate_key().decode())"
```

將輸出填入 `CREDENTIAL_ENCRYPTION_KEY`；不要把此值、`API_BEARER_TOKEN` 或服務商 API 金鑰提交到 Git。

## Docker

> Docker 模式不支援 ChatGPT Web：Bridge 必須在主機桌面上操作已登入的瀏覽器，且刻意只監聽主機的 `127.0.0.1`，容器內的 `127.0.0.1` 指向容器本身，連不到它（請求會回 503 `chatgpt_web_bridge_unavailable`）。要用 ChatGPT Web 時，請改用直接執行或後端控制台啟動伺服器。

容器要連到宿主機 LM Studio 前，先開啟 **Serve on Local Network** 與 **Require Authentication**，並用主機防火牆將 `1234/TCP` 限制為 Docker Desktop 實際來源。以下三個 `<...TOKEN>`／key 應使用不同的長隨機值：

```bash
docker build -t local-novel-translator ./server
docker run --rm -p 127.0.0.1:8787:8000 \
  -e LM_STUDIO_BASE_URL=http://host.docker.internal:1234/v1 \
  -e LM_STUDIO_API_KEY=<LM_STUDIO_TOKEN> \
  -e API_EXPOSURE_HOST=<MAGICDNS_HOST> \
  -e TAILSCALE_SERVE_ENABLED=true \
  -e API_BEARER_TOKEN=<LONG_RANDOM_TOKEN> \
  -e CREDENTIAL_ENCRYPTION_KEY=<FERNET_KEY> \
  -v novel-translation-data:/data \
  local-novel-translator
```

macOS 與 Windows 的 Docker Desktop 可用 `host.docker.internal` 連回宿主機；LM Studio token 同時填入其 Require Authentication 設定。Linux 可改用同一網路內可達的 LM Studio 位址，或在 `docker run` 加入 `--add-host=host.docker.internal:host-gateway`。SQLite volume 必須保留，否則移除容器後快取也會消失。完整防火牆與平台步驟以[部署指南](../docs/deployment.md)為準。

host 的 `8787/tcp` 與容器內 `8000/tcp` 都不對 tailnet 直接開放；只有 host Tailscale Serve 提供 private `443/tcp`。LM Studio 的 `1234/tcp` 保持在伺服器本機或容器網路內。

## 測試

測試使用 `httpx.MockTransport` 模擬 LM Studio，不需要實際模型：

```bash
python -m pytest
```
