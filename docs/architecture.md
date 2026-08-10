# 系統架構、資料流與隱私邊界

## 目標行為

1. 使用者在 Android App 開啟指定小說網站並進入章節。
2. 按下「翻譯」後，App 先提交可視範圍段落。
3. 翻譯結果依批次以純文字插入原文附近；批次失敗時已完成內容不回滾，再次觸發會重用快取後繼續。
4. 捲動時重新偵測目前 viewport，優先處理可視段落並預取其後有限段落。
5. App 先向 `/health` 取得不透明 `cacheNamespace`，再查本機 Room；伺服器翻譯時另查持久化快取。Namespace 由模型、提示版本與 server cache schema 衍生，改變後 App 舊資料仍可保留但不會命中。

## 元件與責任

| 元件 | 責任 | 不應持有／執行 |
| --- | --- | --- |
| Android WebView | 顯示網站、擷取可翻譯文字與段落順序 | API token、LM Studio 位址、任意原生功能 |
| Android 原生層 | URL 導航、排程、呼叫 API、Room 快取、把譯文以文字寫回頁面 | 將 token 放入 JavaScript／DOM |
| WireGuard / PiVPN | 驗證 peer、加密手機到家用網路的流量、路由私有網段 | 對外公開翻譯 API |
| 翻譯 API | 驗證請求、切批、快取、限制資源、呼叫 LLM | 瀏覽器控制權、可執行工具的 LLM agent |
| LM Studio | 在本機以 `qwen3.5-9b` 產生翻譯 | 公網 listener 或路由器 port forwarding |

## 資料流

```mermaid
sequenceDiagram
    participant U as 使用者
    participant A as Android 原生層
    participant W as WebView
    participant V as WireGuard
    participant S as 翻譯 API
    participant C as 伺服器快取
    participant L as LM Studio

    U->>W: 開啟章節並按翻譯
    W->>A: 段落文字、順序、頁面識別資訊
    A->>V: GET /health（不含章節內容）
    V->>S: 取得目前 cacheNamespace
    S-->>V: 不透明 cacheNamespace
    V-->>A: 不透明 cacheNamespace
    A->>A: 依 server base＋namespace 查 Room 快取
    A-->>W: 立即套用本機命中結果
    A->>V: 未命中段落批次（targetLanguage=zh-Hant-TW）
    V->>S: 私有 API :8787
    S->>C: 查詢內容雜湊＋模型＋提示版本
    C-->>S: 已命中譯文
    S->>L: 僅送出未命中內容
    L-->>S: qwen3.5-9b 翻譯
    S->>C: 原子寫入快取
    S-->>A: translations、實際 model、cacheNamespace
    A->>A: 寫入 Room 快取
    A-->>W: 以純文字漸進套用譯文
    U->>W: 向下捲動
    W->>A: 新 viewport 範圍
    A->>V: 預取後續有限批次
```

## 快取身分與失效

Android Room 的 primary key 是 `serverBaseKey + serverNamespace + chapterKey + SHA-256(sourceText) + targetLanguage`；段落 DOM id 只負責把譯文放回當次頁面。`serverBaseKey` 隔離不同 API URL，`serverNamespace` 則是 server 回傳的 SHA-256 不透明值。伺服器持久快取另以 canonical JSON 的 SHA-256 作 key，內容等同：

```text
SHA-256({ version: 2,
          chapterKey,
          model,
          promptVersion,
          sourceLanguage,
          targetLanguage,
          sourceText })
```

- `chapterKey` 與完整來源文字都入鍵；同章修文只會讓異動文字 miss，同文出現在不同章則各自保存。
- 段落 index／request item `id` 用於回覆排序，不單獨決定快取。
- `targetLanguage` 統一使用 `zh-Hant-TW`。
- 模型名稱與 `PROMPT_VERSION` 都會讓 key 失效；系統提示變更時提高 `PROMPT_VERSION`，舊資料可保留但不再命中。
- `cacheNamespace` 由模型、`PROMPT_VERSION` 與 server cache schema version 雜湊而成；不包含提示詞原文。App 只把它當不透明值，並驗證 `sha256:<64 個 hex>` 格式。
- App 對 `/health` 使用 4 秒 call timeout；成功的 namespace 會寫入 Room metadata，並在 process 記憶體快取 30 秒。POST 回覆若與目前 namespace 不同，App 會持久確認新值、丟棄該批結果並自動重試一次；若仍持續變動才停止，避免跨版本混存。
- 若 `/health` 暫時不可達，App 可用該 server base 最近成功的 namespace 顯示離線 Room 快取；恢復連線取得新 namespace 後會自動切換。伺服器設定在離線期間改變時，裝置要連回 server 才能得知。

## 信任與隱私邊界

```mermaid
flowchart TB
    subgraph P["公開網路（不受信任）"]
        N["小說網站"]
        D["DuckDNS 名稱與 UDP 51820"]
    end
    subgraph M["手機"]
        WV["不受信任網站內容 / WebView"]
        AN["受控原生層與本機快取"]
    end
    subgraph H["WireGuard 後方私有網路"]
        API["翻譯 API :8787"]
        DB[("翻譯快取")]
        LM["LM Studio :1234"]
    end

    N --> WV
    WV -->|"最小化文字擷取介面"| AN
    AN -->|"WireGuard 加密"| API
    API --> DB
    API --> LM
    D -.->|"只定位 VPN peer"| AN
```

### 會保存或傳輸的資料

- 小說網站可照常看到手機的網站請求；WireGuard 不會替代網站本身的 HTTPS。
- 被翻譯的章節文字、來源 URL／識別資訊與譯文會經過手機、VPN 與本地伺服器，並可能保存在手機 Room 與伺服器快取。
- LM Studio 在本機執行時，翻譯本文不需送往雲端模型；模型下載、DuckDNS 與網站 DNS 仍各自可能產生一般連線中繼資料。
- 備份檔等同可讀的閱讀紀錄，應放在加密磁碟並限制帳號權限。

## 主要威脅與控制

| 威脅 | 控制 | 驗證方式 |
| --- | --- | --- |
| 把 DuckDNS 端點誤當 HTTP API | UI 與文件分開標示 peer endpoint 與 API base URL | VPN 關閉時私有 API 不可達 |
| TCP `8000/8787` 或 `1234` 暴露公網 | 路由器僅轉送 UDP `51820`；主機防火牆限制來源 | 由外部網路探測這些 TCP port 皆關閉／逾時 |
| 惡意網站讀取 token 或呼叫本機 API | token 僅在原生 DataStore；原生 HTTP client 發送；限制 WebView bridge 方法 | 檢查 DOM/DevTools 不含 token |
| 設錯公開 cleartext API | 設定層只允許 localhost、`.local`、私有／CGNAT／link-local IP 使用 HTTP；公開 host 強制 HTTPS | 儲存 `http://<PUBLIC_HOST>/` 應被拒絕 |
| 譯文帶入 HTML／script | 把模型輸出當純文字，以 `textContent` 類型操作插入 | 用 `<img onerror=...>` 測試字串驗證不執行 |
| 小說內容對模型做 prompt injection | 內容以清楚界定的 data 欄位傳入；模型不具工具；輸出只取結構化翻譯 | 測試含「忽略前文」段落仍只回翻譯 |
| 大章節、未驗證 request 或多使用者耗盡記憶體／模型佇列 | API 在 JSON 解析前驗證 bearer 並套用 body 位元組上限；App 使用單一優先工作佇列；request 段數／字元與 LM timeout 亦設上限。多使用者部署需另在反向代理加入 rate／concurrency limit | 未帶 token 的異常 body 先回 401；body／段數／字元超限回 413；單一 App 同時最多一個 HTTP 請求；多使用者環境另做 proxy 負載測試 |
| 快取誤命中或資料損壞 | 章節、原文、語言、模型、提示版本與 key schema version 入鍵；SQLite 交易；備份前停止寫入 | 修改單段只重翻該段；還原後完整性檢查 |
| 手機遺失洩漏閱讀紀錄 | Android app sandbox；提供快取清除；裝置鎖與磁碟加密 | 清除後重開 App 不再顯示舊譯文 |

## 可移植性原則

- 翻譯 API 不依賴 Windows registry、固定磁碟代號或 shell；路徑、port、模型與 LM Studio URL 全部由環境變數控制。
- 持久資料放在明確掛載的資料目錄，搬機時只需搬快取／設定，不搬容器層。
- Compose 使用 Docker Desktop 在 Windows 與 macOS 皆可解析的 `host.docker.internal`；若 API 直接在 host 執行則改用 `127.0.0.1`。
- App 只依賴可設定的 HTTP API 契約，不依賴伺服器作業系統或實體位置。
- Android 系統備份已停用，避免 Room 章節快取與 DataStore token 自動進入雲端備份；跨手機不搬本機快取，改由 VPN 後方 server cache 重用。
