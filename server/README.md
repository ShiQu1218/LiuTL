# 本地小說翻譯伺服器

Python 3.11+ / FastAPI 服務，透過 LM Studio 的 OpenAI-compatible API 翻譯段落，並以 SQLite 持久化逐段快取。相同章節、模型、來源語言、目標語言及原文再次送入時，不會重跑模型。

## 本機啟動

先在 LM Studio 載入 `qwen3.5-9b`，開啟 Local Server（預設 `http://127.0.0.1:1234/v1`）。

```powershell
cd server
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -e ".[test]"
Copy-Item .env.example .env
# 遠端手機要連線時，先設定 API_BEARER_TOKEN 與防火牆，再把 APP_HOST
# 改成翻譯主機的私有 LAN／WireGuard 位址。
python -m app
```

macOS / Linux 僅需將啟用虛擬環境的指令換成：

```bash
source .venv/bin/activate
```

直接執行時 API 預設只監聽 `127.0.0.1:8787`。遠端手機要連線時，先設定 `API_BEARER_TOKEN` 與主機防火牆，再把 `APP_HOST` 改成翻譯主機的私有 LAN／WireGuard 位址。啟動時會列出 bind 與應填入 App 的 URL；若設定的私有 IP 目前未指派給主機（例如 VPN 已斷線），程序會在啟動前顯示明確錯誤。Docker 映像內部使用 `8000`，由 Compose 對外映射為 `8787`。OpenAPI 文件位於 `/docs`。

Windows 也可從專案根目錄執行 `快速啟動伺服器.bat`。它與 `python -m app` 使用相同的 `server/.env`，並依有效設定輸出例如：

```text
Translation API bind: http://10.119.214.6:8787
App API URL: http://10.119.214.6:8787/
```

輸出必須與 listener 及 App 設定一致；它不是固定範例。若 `APP_HOST` 是 wildcard，啟動訊息會要求以主機實際 WireGuard／LAN IP 取代後再填入 App。

## API

### 健康與就緒檢查

- `GET /health`：僅確認 API 程序運作，適合容器健康檢查；保持免 token，並回傳 configured default 的 `model` 與不透明 `cacheNamespace`。
- `GET /ready`：確認 SQLite 可讀取、LM Studio `/v1/models` 可連線，且設定的模型 ID 與 LM Studio 公告的 identifier 完全一致；異常時回傳結構化 `503`。此端點在 VPN 邊界內保持免 token，會顯示模型 ID 與 `cacheNamespace`。
- `GET /v1/models`：合併 configured default 與 LM Studio 公告模型、依 ID 去重，並為每個模型回傳獨立的 `cacheNamespace`。configured default 即使暫時未被 LM Studio 公告也會列出；實際可用性由 `/ready` 驗證。為了讓 App 在登入翻譯 API 前載入模型選單，此端點與健康檢查相同，在 VPN 邊界內保持免 token。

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

`cacheNamespace` 是由模型、`PROMPT_VERSION` 與快取 schema 版本雜湊而成，不包含提示詞原文。App 應將它納入本機快取 key；值改變時不要沿用舊譯文。

### 翻譯

`POST /v1/translate`

```json
{
  "chapterKey": "https://example.test/book/1/chapter/2",
  "sourceLanguage": "ja",
  "targetLanguage": "zh-Hant-TW",
  "model": "qwen3.5-9b",
  "items": [
    { "id": "p-001", "text": "原文第一段" },
    { "id": "p-002", "text": "原文第二段" }
  ]
}
```

`model` 可省略；省略時使用 `TRANSLATION_MODEL`。模型 ID 會去除前後空白，且必須為 1–256 個字元。選用不同模型會使用不同的伺服器與 App 快取 namespace。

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

## 設定

| 環境變數 | 預設值 | 說明 |
| --- | --- | --- |
| `APP_HOST` | `127.0.0.1` | API 監聽位址；VPN 手機需改為主機私有位址 |
| `APP_PORT` | `8787`（直接執行） | API 連接埠；Dockerfile 會覆寫為容器內 `8000` |
| `LOG_LEVEL` | `info` | Uvicorn log level |
| `LM_STUDIO_BASE_URL` | `http://127.0.0.1:1234/v1` | LM Studio API 根網址 |
| `TRANSLATION_MODEL` | `qwen3.5-9b` | 模型 ID；也是快取鍵的一部分 |
| `PROMPT_VERSION` | `1` | 提示詞版本；更新翻譯指令時遞增以避開舊快取 |
| `LM_STUDIO_API_KEY` | 空 | LM Studio 自身的選用 bearer token |
| `LM_STUDIO_TIMEOUT_SECONDS` | `120` | 翻譯逾時秒數 |
| `LM_STUDIO_READY_TIMEOUT_SECONDS` | `5` | 就緒檢查逾時秒數 |
| `LM_STUDIO_MAX_TOKENS` | `8192` | 每批最大輸出 token |
| `SQLITE_PATH` | `./data/translations.db` | SQLite 檔案位置 |
| `API_BEARER_TOKEN` | 空 | 本服務翻譯 API 的選用 bearer token |
| `MAX_BATCH_ITEMS` | `50` | 單次最多段落數 |
| `MAX_ITEM_CHARS` | `12000` | 單段最多字元數 |
| `MAX_BATCH_CHARS` | `30000` | 單次合計最多字元數 |
| `MAX_REQUEST_BYTES` | `512000` | JSON 解析前套用的完整 request body 位元組上限 |

## Docker

容器要連到宿主機 LM Studio 前，先開啟 **Serve on Local Network** 與 **Require Authentication**，並用主機防火牆將 `1234/TCP` 限制為 Docker Desktop 實際來源。以下兩個 `<...TOKEN>` 應使用不同的長隨機值：

```bash
docker build -t local-novel-translator ./server
docker run --rm -p <TRANSLATION_SERVER_PRIVATE_IP>:8787:8000 \
  -e LM_STUDIO_BASE_URL=http://host.docker.internal:1234/v1 \
  -e LM_STUDIO_API_KEY=<LM_STUDIO_TOKEN> \
  -e API_BEARER_TOKEN=<LONG_RANDOM_TOKEN> \
  -v novel-translation-data:/data \
  local-novel-translator
```

macOS 與 Windows 的 Docker Desktop 可用 `host.docker.internal` 連回宿主機；LM Studio token 同時填入其 Require Authentication 設定。Linux 可改用同一網路內可達的 LM Studio 位址，或在 `docker run` 加入 `--add-host=host.docker.internal:host-gateway`。SQLite volume 必須保留，否則移除容器後快取也會消失。完整防火牆與平台步驟以[部署指南](../docs/deployment.md)為準。

建議只透過 VPN 開放 host 的 `8787/tcp`；容器內 `8000/tcp` 不需另外對外開放。LM Studio 的 `1234/tcp` 保持在伺服器本機或容器網路內。

## 測試

測試使用 `httpx.MockTransport` 模擬 LM Studio，不需要實際模型：

```bash
python -m pytest
```
