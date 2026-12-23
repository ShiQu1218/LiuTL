# 翻譯劉覽器

「翻譯劉覽器」是以原生 Kotlin／Jetpack Compose 製作的 Android 小說瀏覽器，翻譯可直接由手機上的 GGUF 模型離線完成，也可使用 Tailscale tailnet 後方的本地 LLM、同一台翻譯伺服器代理的 Gemini／OpenAI GPT／xAI Grok／OpenRouter API，或本機已登入的 ChatGPT Web Browser Bridge 完成。App 採 Safari 風格的內容優先版面，提供底部網址列、上一頁／下一頁、WebView Cookie 登入、分頁、書籤，以及原文／雙語／譯文三種顯示模式。進入章節後點按網址列旁的「文/A」，會先翻譯目前 viewport，再預取下方有限段落；已翻譯內容會在手機快取，伺服器模式另有伺服器快取，之後開啟相同內容可直接重用。主畫面不放常駐顯示模式列。

全新安裝預設使用「手機本地模型」，建議下載 LFM3 1.7B Q4_K_M；本機伺服器模式預設模型仍是 `qwen3.5-9b`。預設來源語言為自動偵測、目標語言為台灣繁體中文；長按「文/A」可選擇手機本地模型、本機伺服器、Gemini API、OpenAI GPT API、xAI Grok API、OpenRouter API、ChatGPT Web 或「OpenAI 相容 API（直連）」，並調整模型、語言與原文／雙語／譯文顯示模式。所有雲端 API 都可直接輸入模型名稱，輸入並儲存後會加入可管理的 Provider 專屬清單；OpenRouter 僅使用手動模型 ID，不下載完整模型目錄。Gemini／OpenAI／xAI／OpenRouter 的金鑰交由翻譯伺服器加密保存；「OpenAI 相容 API（直連）」則由手機直接呼叫你指定的 API，其 Base URL 存在手機 DataStore、金鑰以 Android Keystore 金鑰加密後存放，與翻譯伺服器的 URL／Token 分開保存，切換 Provider 時不會互相送出；ChatGPT Web 則使用伺服器主機外部的持久化 browser profile。

## 第一版功能

- 手機本地 GGUF 翻譯：從 Hugging Face 列出與下載模型、查看進度與取消下載、切換或刪除已安裝模型；提供實驗性 GPU 加速與讀取／生成速度。翻譯不需伺服器、Tailscale 或 API 金鑰。
- 搜尋或輸入 HTTP(S) 網址；像網址的輸入會自動補上 `https://`，其他文字使用 Google 查詢。
- 上一頁、下一頁與一般 WebView 瀏覽；開放分頁的 WebView 導覽歷史會在 App 關閉後還原，Cookie 由 Android WebView 管理，可支援網站登入流程。
- Safari 風格起始頁與全螢幕分頁總覽；底部為單列浮動控制項（上一頁、含「⋯」選單與重新載入的網址膠囊、翻譯按鈕），書籤、下載、下一頁、新增分頁、分頁總覽與網站 Cookie 皆在「⋯」選單中；網頁向下捲動時會縮成浮動膠囊，向上捲動則展開，從網址列向上滑可直接開啟分頁總覽。
- 分頁總覽底部可在左側「隱密瀏覽」與右側「開放瀏覽」之間切換；隱密分頁僅存於記憶體，並使用獨立 WebView Profile 隔離 Cookie 與網站儲存，關閉最後一個隱密分頁或重啟 App 後清除。
- 分頁的新增、切換、關閉，以及書籤的新增、開啟、刪除；分頁清單、網址、標題與書籤會持久保存。
- WebView 下載會交由 Android DownloadManager 執行，App 內可查看進度、開啟、取消或刪除；長按圖片可複製圖片／網址或下載，長按連結可開啟、另開分頁、複製網址／文字或下載。
- 點按「文/A」翻譯目前頁面並開啟自動翻譯；正文段落、各級標題、清單、表格儲存格、圖片說明與自訂格狀區塊文字都會依畫面位置納入，譯文會沿用原文字級、粗斜體、色彩與文字裝飾。再次點按會關閉自動翻譯與目前工作。長按開啟含翻譯方式、API 金鑰、模型與顯示模式的翻譯設定。
- 翻譯進行中，頁面頂端以動態島顯示擷取／段落進度與取消按鈕；完成後動態島收起，但右下角「文/A」仍維持啟用狀態，捲動時會繼續翻譯。異常訊息會優先顯示而不被動態島遮住。
- 原文、雙語、譯文三種顯示模式會精確持久化；翻譯中仍可捲動，並會提前處理後續內容。
- Room 手機快取與 SQLite 伺服器快取；翻譯服務、模型、提示版本、來源語言及目標語言不同時，不會誤用其他設定的譯文。
- 相同原文雜湊在同批與近期工作階段只送出一次；伺服器可正規化小模型多出的 JSON 外框、翻譯標籤與獨立譯者註，並保留完整段落 ID 驗證。

## 離線本地模型

1. 長按「文/A」開啟翻譯設定，選擇「手機本地模型」。
2. 在「本地模型」保留預填的 `AtomicChat/LFM3-1.7B-Uncensored-GGUF`，按「列出檔案」，下載標示「建議」的 `LFM3-1.7B-Uncensored-AD-Q4_K_M.gguf`（約 1.13 GB）；也可選擇 Q6_K 或其他公開 repo 的 GGUF。下載前需額外保留 500 MB 空間，完成後會驗證 SHA-256。
3. 第一個通過驗證的模型會自動成為「使用中」；已安裝模型可按「使用」切換，或確認後刪除。下載進度可在此查看，也可取消或移除失敗紀錄後重試。模型與 GPU 設定立即保存，其餘翻譯偏好按「儲存設定」。
4. 回到已載入的頁面，點按「文/A」翻譯。翻譯文字留在手機，不需翻譯伺服器、Tailscale 或 API 金鑰；載入新網站仍需要網路。

「GPU 加速（實驗）」預設關閉，實際支援與效能依裝置 OpenCL 驅動而定；GPU 載入失敗時會通知並改用 CPU。設定頁會顯示最近一次的讀取與生成 tok/s。模型於首次翻譯時載入，記憶體壓力通知達背景等級時卸載，之後需要時再載入。

本地推論目前僅建置 `arm64-v8a`，且 CPU 需支援 i8mm 指令集；不支援的手機會顯示提示，請改用其他翻譯方式。首次建置需網路下載 llama.cpp submodule 與 OpenCL headers；在 repository 根目錄先執行：

```powershell
git submodule update --init --recursive
```

## 安全邊界先看這裡

- 使用伺服器模式時，手機與翻譯主機都加入同一個 Tailscale tailnet；不使用 exit node 或 subnet router。
- App 的 API URL 是你自己翻譯主機的 Tailscale Serve MagicDNS HTTPS 位址，例如 `https://<your-host>.ts.net/`；全新安裝不預設任何伺服器。
- backend 維持 `127.0.0.1:8787`，Serve 只在 tailnet 內提供 `443/TCP`；路由器不建立任何 inbound port forwarding。
- LM Studio 的 `1234/TCP` 與 ChatGPT Web Bridge 的 `8765/TCP` 都維持 loopback-only。
- App 以原生 HTTPS client 呼叫翻譯伺服器；API token 不會注入小說頁面或 DOM。
- Gemini、OpenAI、xAI 與 OpenRouter 金鑰由 App 一次傳給翻譯伺服器，使用伺服器的 `CREDENTIAL_ENCRYPTION_KEY` 加密後保存；App、WebView、小說頁面與 DOM 都不保存這些服務商金鑰。
- 「OpenAI 相容 API（直連）」是唯一把金鑰留在手機的模式：金鑰以 `Authorization: Bearer` 直接送往你填的 API Base URL，並以 Android Keystore（AES-256-GCM，金鑰不可匯出）加密後存在 App 私有 DataStore（不納入系統備份）。它有獨立的 URL／金鑰欄位，翻譯伺服器 Token 永遠不會送往直連 API，直連金鑰也不會送往翻譯伺服器。
- ChatGPT Web 登入資料只保存在伺服器主機的外部 browser profile；bridge 固定監聽 `127.0.0.1`，repository 不保存密碼、token、cookie 或 profile。
- App 的遠端翻譯 API 一律使用 HTTPS；HTTP 僅限 loopback 開發用途。HTTP 小說頁仍可由 WebView 顯示。

## 架構

```mermaid
flowchart LR
    A["翻譯劉覽器 Android App<br/>瀏覽器 UI、WebView、DataStore、Room 快取"]
    O["手機本地 llama.cpp / JNI<br/>GGUF、CPU / 實驗性 OpenCL"]
    HF["Hugging Face<br/>模型清單與下載"]
    W["Tailscale tailnet<br/>裝置身分與加密路由"]
    R["Tailscale Serve<br/>MagicDNS HTTPS :443"]
    S["翻譯 API<br/>loopback :8787"]
    C[("持久化翻譯快取")]
    L["LM Studio<br/>localhost :1234<br/>預設 qwen3.5-9b"]
    P["Gemini / OpenAI / xAI / OpenRouter<br/>官方 HTTPS API"]
    B["ChatGPT Web Bridge<br/>127.0.0.1:8765"]
    G["持久化 Browser Profile<br/>ChatGPT Web"]

    A -->|"離線翻譯"| O
    A -->|"僅列檔與下載時 HTTPS"| HF
    A -->|"伺服器模式 HTTPS/JSON"| W
    W -->|"tailnet-only"| R
    R -->|"loopback HTTP"| S
    S <--> C
    S -->|"OpenAI-compatible API"| L
    S -->|"服務商 API 金鑰與 HTTPS 代理"| P
    S -->|"SSE / cancel"| B
    B -->|"Browser automation"| G
```

手機本地模式直接經 `LocalTranslator`／`LlamaSession` 呼叫 llama.cpp，沿用手機 Room 快取，namespace 由模型 SHA-256 與本地提示版本決定。本機伺服器模式透過 `GET /v1/models` 取得伺服器設定的預設模型、LM Studio 公告模型及各模型的 `cacheNamespace`；Gemini、OpenAI、xAI API 可由同一端點取得可用文字模型，OpenRouter 僅接受手動模型 ID。翻譯請求都會明確帶入選定的 provider、模型與語言。詳細資料流與隱私邊界見[系統架構](docs/architecture.md)。

## 專案目錄

| 目錄 | 用途 |
| --- | --- |
| `android-app/` | 翻譯劉覽器 Android App（minSdk 26，target/compileSdk 35） |
| `server/` | 可在 Windows 或 macOS 執行的本地翻譯 API |
| `docs/` | 網路、部署、維運及驗收文件 |
| `docker-compose.yml` | 跨平台容器啟動方式（選用 Docker 時） |

## 最短啟動流程

手機本地模式請依上方「離線本地模型」安裝模型即可。以下為伺服器模式的啟動流程；雲端 API 也需要下列翻譯伺服器與 Tailscale Serve HTTPS 連線：App 只把服務商金鑰送至翻譯伺服器加密保存，之後由伺服器代理服務商 HTTPS API。只有本機伺服器 LLM 模式需要 LM Studio。

1. 在 LM Studio 載入 `qwen3.5-9b` 或其他要使用的模型，啟動 OpenAI-compatible local server。使用 Compose 時需開啟 **Serve on Local Network** 與 **Require Authentication**，並把 LM Studio token 填入 `server/.env` 的 `LM_STUDIO_API_KEY`；直接在 host 執行 API 時，讓 LM Studio 保持 loopback-only。
2. Windows 不使用 Docker 時，可雙擊根目錄的 `啟動後端控制台.bat`，從 GUI 分別開關 Tailscale Serve、翻譯 API、ChatGPT Web Bridge、開啟登入視窗及查看即時日誌。首次會建立 `server/.venv`、安裝 runtime dependencies，並從範本建立 `server/.env`。後端維持 `127.0.0.1:8787`；設定至少 32 字元的 `API_BEARER_TOKEN`、`API_EXPOSURE_HOST=<MAGICDNS_HOST>` 與 `TAILSCALE_SERVE_ENABLED=true`。要使用 Gemini／OpenAI／xAI／OpenRouter，另設定一次 `CREDENTIAL_ENCRYPTION_KEY`。
3. 使用 Docker 時，建立 server 設定並啟動翻譯 API：

   ```powershell
   if (!(Test-Path .env)) { Copy-Item .env.example .env }
   if (!(Test-Path server\.env)) { Copy-Item server\.env.example server\.env }
   # 在 .env 設定 API_EXPOSURE_HOST=<MAGICDNS_HOST>
   # 在 server\.env 設定至少 32 字元的 API_BEARER_TOKEN，並在 App 填入同一 token
   docker compose config --quiet
   docker compose up -d --build
   curl.exe http://127.0.0.1:8787/ready
   ```

   macOS 的設定命令改成 `[ -f .env ] || cp .env.example .env` 與 `[ -f server/.env ] || cp server/.env.example server/.env`，`curl.exe` 改成 `curl`。Compose 的 HTTP backend 固定發布在 host loopback；Tailscale Serve 仍執行於 host。Docker 模式不支援 ChatGPT Web Provider（Bridge 只在主機 loopback 執行），需要時改用後端控制台。其他啟動方式見 [Tailscale、Windows、macOS 與容器部署指南](docs/deployment.md)。
4. 手機與翻譯主機登入同一個 tailnet；翻譯主機執行 `tailscale serve --bg --yes http://127.0.0.1:8787`，或從後端控制台按「全部啟動」。
5. 手機連上 Tailscale；長按「文/A」選擇伺服器 Provider。App 不預設伺服器 URL：長按「文/A」填入你的 `https://<your-host>.ts.net/` 與伺服器相同的 API token。
6. 從下方網址列搜尋或輸入小說網址，進入章節後點按「文/A」。畫面內段落優先，翻完會自動接續翻譯下方有限段落（不會整頁翻譯），向下捲動會依新位置預取，完成結果會寫入快取；要切換原文、雙語或譯文時，長按「文/A」進入翻譯設定。

> Docker 不是必要條件。伺服器可直接在 Windows 或 macOS 執行；只要 API 契約與 HTTPS Base URL 不變，App 不依賴伺服器作業系統。

## 文件

- [Android App 使用與 API 契約](android-app/README.md)
- [系統架構、資料流與威脅模型](docs/architecture.md)
- [Tailscale、Windows、macOS 與容器部署](docs/deployment.md)
- [快取備份、還原與清除](docs/operations.md)
- [端對端驗收清單](docs/acceptance.md)

## 開發驗證

各元件的精確命令以其目錄內設定為準；完整端對端步驟見[驗收清單](docs/acceptance.md)。常用入口：

```powershell
# Android（Windows）
cd android-app
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug

# Server（先安裝 server 的 test dependencies）
cd server
python -m pytest
```

macOS 將 Gradle 命令改為 `./gradlew :app:testDebugUnitTest :app:assembleDebug`。
