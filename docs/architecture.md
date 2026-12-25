# 系統架構、資料流與隱私邊界

## 目標行為

1. 「翻譯劉覽器」冷啟動時顯示原生起始頁，而不是空白 WebView；使用者可在同一欄位搜尋或輸入 HTTP(S) 網址。
2. App 提供上一頁／下一頁、Cookie 登入、分頁與書籤。開放瀏覽的分頁 URL／標題、目前分頁與書籤會持久保存；上一頁／下一頁的 WebView 歷史只屬於當次執行狀態。
3. 分頁總覽底部左側是隱密瀏覽、右側是開放瀏覽。隱密分頁只存於記憶體，共用當次隱密工作階段的獨立 AndroidX WebKit Profile；它與預設 Profile 的 Cookie、DOM storage、快取及 Service Worker 分離，關閉最後一個隱密分頁或冷啟動後刪除。
4. 使用者進入章節後，點按網址列旁的「文/A」才開始翻譯；長按則開啟翻譯服務、伺服器連線、雲端 API 金鑰、模型、來源語言、目標語言及原文／雙語／譯文設定。雲端金鑰只在 App 畫面暫存到伺服器確認加密保存。隱密瀏覽停用書籤，但可用 `cacheMode=ephemeral` 翻譯；App 只使用當次隱密工作階段的記憶體快取，翻譯伺服器不讀寫 SQLite 譯文快取，並將術語脈絡限制於當次 session。伺服器模式的內容仍會傳送至所選翻譯服務；手機本地模式只在手機內推論。
5. 翻譯先提交可視範圍段落，結果依批次以純文字插入；捲動時重新偵測 viewport，優先處理可視段落並預取其後有限段落；可視段落翻完後，即使不捲動也會自動接續翻譯其後最近的未翻譯段落，直到有限的前方範圍（本機伺服器 14 段、手機本地與雲端 8 段）都有譯文為止。
6. 使用者可在長按「文/A」的翻譯設定中切換原文、雙語、譯文三種模式；選擇時立即預覽，儲存後精確持久化。主畫面不放常駐模式列。譯文模式只隱藏已取得譯文的原文段落，尚未翻譯的內容仍顯示。
7. 全新安裝預設使用手機本地模型，長按「文/A」可下載、切換或刪除 GGUF，切換實驗性 GPU 加速並查看讀取／生成速度；未安裝模型時會提示並開啟設定。本機伺服器模式依選定模型由 `/health` 或 `/v1/models` 取得不透明 `cacheNamespace`；Gemini、OpenAI、xAI、OpenRouter 與 ChatGPT Web 模式也由翻譯伺服器依 provider 與模型回傳 namespace。OpenRouter 僅接受手動模型 ID，不讀取完整遠端目錄。服務、模型、提示版本、來源語言或目標語言改變後，不會命中其他設定的譯文。

## 元件與責任

| 元件 | 責任 | 不應持有／執行 |
| --- | --- | --- |
| Compose 瀏覽器 UI | 起始頁、搜尋／網址列、文/A、分頁、書籤，以及翻譯設定內的顯示模式 | 網站 DOM、LM Studio 位址 |
| Android WebView | 顯示網站、Cookie／登入、頁面歷史、擷取可翻譯文字與段落順序；預設 Profile 與隱密 Profile 隔離 | API token／金鑰、任意原生功能 |
| Android 原生層 | 正規化網址／搜尋、導覽協調、翻譯排程、呼叫翻譯 API、把譯文以文字寫回頁面 | 將 token／金鑰放入 JavaScript／DOM |
| Android DataStore | GGUF 安裝／下載紀錄、使用中模型與 GPU 偏好、翻譯服務、伺服器 Token 與翻譯偏好、分頁目前 URL／標題、目前分頁、書籤 | 雲端 API 金鑰、完整章節譯文、WebView 歷史堆疊 |
| ModelRepository | Hugging Face 公開 repo 列檔、DownloadManager 下載、進度與取消、SHA-256 驗證、模型切換／刪除 | 私有或需授權的 repo、翻譯推論 |
| LocalTranslator / LlamaSession / JNI | 本地提示與輸出驗證、序列化 llama.cpp 推論、惰性載入、取消與速度統計、實驗性 OpenCL 與 CPU 回退 | 伺服器請求、同時載入多個模型、跨章術語擷取 |
| Android Room | 逐段譯文、模型 namespace metadata | 網站帳密、API token |
| Tailscale | 驗證裝置身分、建立加密 tailnet、提供 MagicDNS 與 access grants | 將翻譯 API 發布到公開網際網路 |
| Tailscale Serve | 在 tailnet 內終止 HTTPS 並反向代理至 backend loopback | 使用 Funnel 或接受公開流量 |
| 翻譯 API | 驗證請求、加密保存雲端金鑰、列出模型、切批、快取、限制資源、呼叫 LLM／服務商 API | 瀏覽器控制權、可執行工具的 LLM agent |
| LM Studio | 公告可用模型並產生翻譯，預設使用 `qwen3.5-9b` | 公網 listener 或路由器 port forwarding |
| Gemini／OpenAI／xAI／OpenRouter API | 由翻譯伺服器產生結構化翻譯；OpenRouter 只接受手動模型 ID，不抓取完整目錄 | 網站 Cookie、WebView 或其他服務的 API 金鑰 |
| ChatGPT Web Bridge | 在 `127.0.0.1` 序列化 browser worker、送出 prompt、觀察 DOM 並以 SSE 回傳累積文字；處理 cancel／timeout／UI 錯誤 | 對外 listener、Codex／MCP／tool calling |
| ChatGPT browser profile | 在 repository 外持久保存使用者自行完成的 ChatGPT 登入狀態 | 專案原始碼、App DataStore、伺服器 SQLite |

## 瀏覽與翻譯資料流

```mermaid
sequenceDiagram
    participant U as 使用者
    participant A as Android 原生層
    participant W as WebView
    participant D as DataStore / Room
    participant O as 手機 llama.cpp / JNI
    participant HF as Hugging Face
    participant V as Tailscale
    participant P as Tailscale Serve
    participant S as 翻譯 API
    participant C as 伺服器 SQLite
    participant L as LM Studio

    U->>A: 輸入網址、網域或搜尋文字
    A->>A: 驗證 HTTP(S)、補 https 或建立搜尋 URL
    A->>W: 載入 URL
    W->>W: 套用網站 Cookie / 登入狀態
    W-->>A: URL、標題、上一頁 / 下一頁狀態
    A->>D: 保存目前分頁 URL / 標題

    U->>A: 長按文/A 開啟翻譯設定
    alt 手機本地模型
        A->>HF: HTTPS 列出公開 repo 的 GGUF 與大小
        A->>HF: DownloadManager 下載選定模型
        A->>A: 驗證 SHA-256，首次安裝自動啟用
        A->>D: 保存模型 metadata、使用中路徑與 GPU 偏好
    else 伺服器模式（以 LM Studio 為例）
        A->>V: HTTPS GET /v1/models
        V->>P: 加密 tailnet 路由
        P->>S: loopback HTTP
        S->>L: GET /v1/models
        L-->>S: LM Studio 公告的模型 ID
        S->>S: 加入 configured default 並去重
        S-->>A: defaultModel、models[id, cacheNamespace]
    end
    U->>A: 選擇原文 / 雙語 / 譯文並儲存
    A->>D: 保存精確 display_mode
    A-->>W: 套用所選顯示模式

    U->>A: 點按文/A 翻譯目前頁面
    W->>A: 段落文字、順序、viewport、頁面識別資訊
    alt 手機本地模型
        A->>A: 由模型 SHA-256 與本地提示版本建立 namespace
        A->>D: 查 Room，隱密瀏覽只查記憶體快取
        D-->>A: 已命中譯文
        A->>O: 惰性載入 GGUF，翻譯未命中段落
        O-->>A: grammar 約束 JSON、速度統計
        A->>A: 驗證段落 ID 與連結邊界，失敗重試一次
    else 伺服器模式（以 LM Studio 為例）
        A->>V: HTTPS GET /health 或 GET /v1/models
        V->>P: 加密 tailnet 路由
        P->>S: 取得所選模型 cacheNamespace
        S-->>A: 不透明 cacheNamespace
        A->>D: 依 server + model namespace + language 查 Room
        D-->>A: 已命中譯文
        A-->>W: 依目前顯示模式立即套用
        A->>V: HTTPS 未命中段落與所選 model / sourceLanguage / targetLanguage
        V->>P: 加密 tailnet 路由
        P->>S: loopback API :8787
        S->>C: 查詢內容雜湊、模型、語言與提示版本
        C-->>S: 已命中譯文
        S->>L: 僅送出未命中內容與選定模型
        L-->>S: 結構化翻譯
        S->>C: 原子寫入快取
        S-->>A: translations、實際 model、cacheNamespace
    end
    A->>D: 寫入 Room，隱密瀏覽只寫記憶體快取
    A-->>W: 以純文字漸進套用譯文
    U->>W: 向下捲動
    W->>A: 新 viewport 範圍
    A->>A: 依所選模式預取後續有限批次
```

手機本地路徑完全跳過 `/health`、`/v1/models` 與翻譯 HTTP API，不要求伺服器 URL 或 Token。設定區塊可見且 App 在前景、有待處理下載時，才每秒從 coroutine 查詢下載進度；錯誤在區塊內顯示。切換或刪除使用中模型前會先卸載；`Application.onTrimMemory(level >= TRIM_MEMORY_BACKGROUND)` 會從 App scope 卸載模型。GPU 載入失敗時改用 CPU，並透過既有通知介面顯示一次。

伺服器模式的 `GET /v1/models` 與健康檢查相同，在 tailnet／Serve 邊界內免 API token；非本機 provider 的 `GET /v1/models?provider=...` 與翻譯一律使用 Bearer token，雲端 API 的 credential endpoints 亦同。任何非 loopback exposure 都在啟動時強制要求至少 32 字元 token。App 不把此 token 傳給 WebView。

雲端 API 模式經過 Tailscale Serve HTTPS 到翻譯 API。App 只將所選服務金鑰上傳一次至受 token 保護的 credential endpoint；伺服器以 `CREDENTIAL_ENCRYPTION_KEY` 加密保存，並經官方 HTTPS 呼叫 Gemini `generateContent`、OpenAI Responses API、xAI Chat Completions 或 OpenRouter OpenAI-compatible Chat Completions。Gemini、OpenAI 與 xAI 模型清單由伺服器合併內建文字模型與帳號模型 API 的過濾結果；OpenRouter 只接受 App 手動輸入並保存的模型 ID。翻譯回應必須符合結構化 schema 並通過段落 ID／非空白文字驗證才會寫入 Room 與伺服器 SQLite。

ChatGPT Web 模式沿用同一個 `/v1/translate`、context、cache namespace 與 App 批次進度。後端 `ChatGPTWebProvider` 將 provider-neutral prompt 送到 `http://127.0.0.1:8765`；bridge 使用外部持久化 profile 開啟獨立 Temporary Chat、以集中 selector 擷取累積回覆並串流回後端。Client disconnect、切頁或 timeout 會取消 provider task、呼叫 bridge cancel endpoint 並觸發 ChatGPT stop action；只有完整且可解析的翻譯 JSON 會進入原 pipeline。

## 瀏覽工作階段與 WebView

- 搜尋／網址欄接受完整 HTTP(S) URL、網域或一般查詢文字；一般查詢會建立 Google HTTPS 搜尋 URL。
- WebView 接受第一方與第三方 Cookie，並在頁面完成或 WebView 釋放時要求 CookieManager 寫入；Cookie 實際期限仍由網站設定。
- 分頁持久資料是每頁的 ID、標題與目前 URL。App 重開可恢復頁面位置資訊，但不把完整 WebView back/forward 歷史序列化到 DataStore。
- 書籤以 ID、標題與 URL 保存；載入時會修復空白 ID、移除重複 URL，且至少保留一個分頁。
- WebView 支援網站以使用者手勢要求新視窗；新分頁類（`target=_blank`）由 App 用暫時 WebView 取得第一個 HTTP(S) URL，轉入目前分頁後銷毀暫時實例。彈出視窗類（`window.open` 帶尺寸，如 Google／Facebook 登入）則以覆蓋視窗顯示並保留 `window.opener`，標題列固定顯示目前網域，網站呼叫 `window.close()`、按返回或「關閉視窗」時銷毀。自動彈窗與非 HTTP(S) 主頁導覽不會取得額外原生能力。
- 隱密工作階段以隨機名稱建立獨立 WebView Profile，所有當次隱密分頁共用它；popup 也指定相同 Profile。關閉最後一個隱密分頁時，先銷毀 WebView，再清除網站資料並刪除 Profile。當次 process 異常終止留下的 Profile 會在下次冷啟動時刪除。
- 網站以 `history.replaceState` 改寫網址（如 Wattpad 捲動時的 `/page/2`）視為同一份文件：只更新網址列，翻譯與章節 key 保持不變；`pushState` 與一般導覽仍視為換頁。
- 切換頁面、分頁、WebView generation 或 renderer 時，進行中的翻譯工作會取消或因 URL／generation 驗證而不再回寫。

## 顯示模式

翻譯結果以文字節點插在對應來源段落之後。來源段落中的超連結會以固定邊界標記隨文字送入翻譯；伺服器會驗證模型是否完整保留所有邊界，缺漏時改將連結內外文字分段翻譯，再以原順序與精確標記重組。回寫時只從原 DOM 複製連結的 `href`、`target`、`rel`、`title` 與 class 建立 `<a>`，模型回傳內容不會當成 HTML 解析。快取 namespace 版本會隔離舊版 Android 快取，伺服器也會略過缺少完整標記的既有快取。頁面根節點記錄目前模式：

- **原文**：顯示來源內容，隱藏 App 插入的譯文。
- **雙語**：同時顯示來源與譯文。
- **譯文**：隱藏已有譯文的來源段落並顯示譯文；未完成翻譯的來源內容繼續顯示。

三段式控制只出現在長按「文/A」開啟的翻譯設定，主畫面沒有第二條常駐控制列。選擇時會立即套用到目前頁面；儲存後 DataStore 以 `display_mode=ORIGINAL|BILINGUAL|TRANSLATION` 保留精確值，重新開啟設定、換頁與重啟 App 都使用該值。關閉設定但未儲存時，畫面與草稿會還原成已保存模式。舊版只有 `show_original` 布林值時，`false` 遷移為譯文，`true` 或缺值遷移為雙語。

## API 位址與設定遷移

- 翻譯主機 MagicDNS 例如 `<your-host>.ts.net`，App Base URL 填 `https://<your-host>.ts.net/`；全新安裝不預設任何伺服器。
- 升級時，原作者部署的舊私有 IP、placeholder 與 DuckDNS Base URL 會遷移並持久重寫為該部署目前的 MagicDNS URL；其他使用者明確設定的 HTTPS server 保持原值。
- 伺服器 `APP_HOST` 維持 `127.0.0.1`；`API_EXPOSURE_HOST` 是完整 `.ts.net` MagicDNS hostname。啟動驗證要求兩者分工正確並強制長 Bearer Token。
- 搬到其他主機時，只替換 App Base URL 與 `API_EXPOSURE_HOST`，重新建立 Serve；HTTP API 契約與資料庫保持不變。

## 快取身分與失效

Android Room 的有效 key 是：

```text
serverBaseKey
+ serverNamespace
+ chapterKey
+ SHA-256(sourceText)
+ languageCacheKey(sourceLanguage, targetLanguage)
```

手機本地模式的 `serverBaseKey` 固定為 `on-device`，`serverNamespace` 為 `on-device:<模型 SHA-256 前 16 碼>:<LOCAL_PROMPT_VERSION>`，不連線查詢伺服器；更換模型不會重用另一模型的譯文。伺服器模式的 `serverBaseKey` 是正規化 API Base URL 的雜湊；雲端模式會再將 provider 編入 namespace metadata key。本機伺服器與雲端 `serverNamespace` 都由伺服器回傳，伺服器 cache identity 也以 provider 前綴隔離。為相容舊資料，來源語言為 `auto` 時 `languageCacheKey` 只保存目標語言；明確指定來源語言時則同時編入來源與目標語言，因此兩者任一改變都會隔離快取。

伺服器持久快取另以 canonical JSON 的 SHA-256 作 key，內容等同：

```text
SHA-256({ version: 2,
          chapterKey,
          model,
          promptVersion,
          promptRevision,
          sourceLanguage,
          targetLanguage,
          sourceText })
```

- `chapterKey` 與完整來源文字都入鍵；同章修文只會讓異動文字 miss，同文出現在不同章則各自保存。
- 段落 index／request item `id` 只用於回覆排序與回寫當次頁面，不單獨決定快取。
- `model`、`sourceLanguage`、`targetLanguage`、`PROMPT_VERSION`、程式內的 `PROMPT_REVISION` 或 schema version 改變都會隔離舊資料。
- 伺服器的 `cacheNamespace` 由模型、`PROMPT_VERSION`、`PROMPT_REVISION` 與 server cache schema version 雜湊而成，不包含提示詞原文。App 只把它當不透明值，並驗證 `sha256:<64 個 hex>` 格式。
- `/health` 回傳伺服器設定的預設 `model` 與其 namespace；其他選定模型由 `/v1/models` 找出對應 namespace。模型清單是 configured default 與 LM Studio 公告模型的去重聯集，因此預設模型即使暫時未公告仍會列出；實際可用性由 `/ready` 或翻譯 request 驗證。成功的 namespace 會依伺服器與模型保存於 Room metadata，並在 process 記憶體快取 30 秒。
- POST 回覆的 `model` 必須與 request 相同。回覆 namespace 若與本批預期不同，App 會持久確認新值、丟棄該批結果並自動重試一次；若仍持續變動才停止，避免跨版本混存。
- namespace endpoint 暫時不可達時，App 可用該伺服器與模型最近成功保存的 namespace 顯示離線 Room 快取；恢復連線後重新確認。

## 信任與隱私邊界

```mermaid
flowchart TB
    subgraph P["公開網路（不受信任）"]
        N["小說網站 / 搜尋引擎"]
        CP["Gemini / OpenAI / xAI / OpenRouter API"]
        CW["ChatGPT Web"]
        HF["Hugging Face 模型檔"]
    end
    subgraph M["手機"]
        WV["不受信任網站內容 / WebView / Cookie"]
        AN["受控原生層、DataStore 與 Room"]
        OD["LocalTranslator / LlamaSession<br/>llama.cpp / GGUF"]
    end
    subgraph H["Tailscale tailnet 與翻譯主機"]
        TS["Tailscale Serve<br/>MagicDNS HTTPS :443"]
        API["翻譯 API<br/>127.0.0.1:8787"]
        DB[("翻譯快取")]
        LM["LM Studio :1234"]
        BR["ChatGPT Bridge :8765<br/>外部 browser profile"]
    end

    N --> WV
    WV -->|"最小化文字擷取介面"| AN
    AN -->|"手機內推論"| OD
    AN -->|"僅列檔與下載時 HTTPS"| HF
    AN -->|"伺服器模式 Tailscale 加密"| TS
    TS -->|"loopback HTTP"| API
    API -->|"服務商 HTTPS API"| CP
    API -->|"loopback SSE"| BR
    BR -->|"已登入 browser session"| CW
    API --> DB
    API --> LM
```

### 會保存或傳輸的資料

- 小說網站與搜尋引擎可照常看到 WebView 發出的網站請求；此部署未使用 exit node，Tailscale 不承載一般瀏覽流量。
- WebView Cookie 可能包含網站登入狀態；分頁 URL、標題與書籤也構成瀏覽紀錄。
- 手機本地模式下，段落與譯文只在手機處理，開放瀏覽寫入 Room，隱密瀏覽只存記憶體。Hugging Face 僅在列檔與下載時收到 repo／檔名及一般連線資訊，不接收翻譯本文。
- 本機伺服器模式下，被翻譯的章節文字、來源 URL／識別資訊、模型與語言選擇及譯文會經過手機、tailnet 與本地伺服器，並可能保存在手機 Room 與伺服器 SQLite。
- 雲端 API 模式下，送出的段落文字、語言設定與模型先經翻譯伺服器，再交給所選 Gemini、OpenAI、xAI 或 OpenRouter 服務處理；譯文與快取 metadata 會保存在手機 Room 與伺服器 SQLite，服務商 API 金鑰只以加密形式保存於伺服器 SQLite。
- ChatGPT Web 模式下，相同翻譯 payload 會經本機 bridge 送到 ChatGPT；登入 cookie 只存在 repository 外 browser profile，段落與譯文仍使用既有 Room／SQLite 快取。
- LM Studio 在本機執行時，翻譯本文不需送往雲端模型；模型下載、Tailscale control plane 與網站 DNS 仍各自可能產生一般連線中繼資料。
- 開放瀏覽分頁的縮圖（可見網頁畫面的小型 JPEG）存放在 App 快取目錄，關閉分頁時一併刪除；隱密瀏覽的縮圖只存在記憶體，不寫入磁碟。
- 備份檔等同可讀的閱讀紀錄，應放在加密磁碟並限制帳號權限。

## 主要威脅與控制

| 威脅 | 控制 | 驗證方式 |
| --- | --- | --- |
| MagicDNS URL、backend port 混淆 | App 預設只使用完整 `.ts.net` HTTPS URL；backend 固定 loopback | `:8787` 從手機與 LAN 均不可達 |
| TCP `8000/8787` 或 `1234` 暴露公網 | host 只發布 loopback；Serve 僅在 tailnet 提供 `443` | 公開網路探測這些 port 皆關閉／逾時 |
| 免 token 的模型清單洩露模型 ID | `/v1/models` 只配置在 tailnet／Serve 邊界 | Tailscale 關閉時無法取得模型清單 |
| 惡意網站讀取 token 或呼叫本機 API | token 僅在原生 DataStore；原生 HTTPS client 發送；不提供 JavaScript bridge | 檢查 DOM、DevTools、網站 request 不含 token |
| 惡意網站讀取雲端 API 金鑰或跨服務誤送 | 金鑰只在 App 畫面暫存，受 server bearer 保護後以 Fernet 加密保存；只有伺服器加入固定服務商 HTTPS endpoint；不提供 JavaScript bridge | 檢查小說 request／DOM／DataStore 不含金鑰，API 測試驗證 SQLite 為密文與 provider header |
| ChatGPT profile 洩漏或 bridge 被遠端呼叫 | profile 強制位於 repository 外；bridge 固定 bind `127.0.0.1`，後端只接受明確 loopback URL；App 仍需 server bearer | 檢查 listener、Git status、profile 路徑與未帶 token request |
| 惡意網站濫用視窗或非 Web URL | 只接受使用者手勢的新視窗；新分頁僅把首個 HTTP(S) URL 導回目前 WebView，彈出視窗同時最多一個並固定顯示網域；其他 scheme 主頁導覽被阻擋 | 測試自動 popup、`file:`、`intent:` 與 `javascript:` 連結 |
| 設錯 cleartext API | 伺服器模式設定層只允許 loopback 使用 HTTP；任何遠端 hostname、LAN 或 tailnet IP 都強制 HTTPS | 儲存 `http://<PRIVATE_OR_PUBLIC_HOST>/` 應被拒絕 |
| 譯文帶入 HTML／script | 模型輸出只以純文字節點插入 | 用 `<img onerror=...>` 測試字串驗證不執行 |
| 小說內容對模型做 prompt injection | 內容以清楚界定的 data 欄位傳入；模型不具工具；輸出只取結構化翻譯 | 測試含「忽略前文」段落仍只回翻譯 |
| 大章節、未驗證 request 或多使用者耗盡資源 | API 在 JSON 解析前驗證 bearer 並套用 body 位元組上限；App 使用單一優先工作佇列；request 段數／字元與 LM timeout 亦設上限；多使用者另在反向代理限制 rate／concurrency | 未帶 token 的異常 body 先回 401；超限回 413；單一 App 同時最多一個翻譯 HTTP request |
| 快取誤命中或資料損壞 | 伺服器、模型 namespace、章節、原文與語言入鍵；SQLite 交易；備份前停止寫入 | 切換伺服器／模型／語言或修改單段時只命中相符資料 |
| 手機遺失洩漏登入或閱讀紀錄 | Android app sandbox、裝置鎖／磁碟加密、快取清除、停用系統備份 | 清除資料後重開 App 不再顯示登入、分頁或舊譯文 |

## 可移植性原則

- 翻譯 API 不依賴 Windows registry、固定磁碟代號或 shell；路徑、port、預設模型與 LM Studio URL 全部由環境變數控制。
- 持久資料放在明確掛載的資料目錄，搬機時只需搬快取／設定，不搬容器層。
- Compose 使用 Docker Desktop 在 Windows 與 macOS 皆可解析的 `host.docker.internal`；若 API 直接在 host 執行則改用 `127.0.0.1`。Docker 是選用部署方式。
- 手機本地模式使用 NDK／CMake 建置的 arm64-v8a llama.cpp，CPU 為預設，OpenCL 為選用且不強制裝置提供 `libOpenCL.so`；首次建置需網路取得 submodule 與 OpenCL headers，先執行 `git submodule update --init --recursive`。
- 伺服器模式的 App 依賴單一翻譯 HTTPS API 契約與 `/v1/models` 公告；伺服器可代理 Gemini、OpenAI、xAI、OpenRouter 或同機 ChatGPT Web bridge，不依賴固定模型。
- Android 系統備份已停用，避免 DataStore token、網站／瀏覽狀態與 Room 章節快取自動進入雲端備份；跨手機不搬本機快取時，仍可由 tailnet 後方的伺服器快取重用譯文。
