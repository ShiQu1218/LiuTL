# 端對端驗收清單

## 驗收紀錄

每次 release 記錄：App commit／版本、server commit／版本、Android 版本、手機型號、主機 OS、LM Studio 版本、實際 model identifier、網路拓撲及測試時間。不要把 token、WireGuard private key 或完整章節內容貼入紀錄。

## A. 前置條件

- [ ] LM Studio 已載入 `qwen3.5-9b`；本機 `GET http://127.0.0.1:1234/v1/models` 可看到實際 identifier，且與 `TRANSLATION_MODEL` 完全一致。
- [ ] 翻譯 API 已啟動；主機以實際 `GET http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/health` 成功且含合法 `cacheNamespace`，`GET /ready` 也確認 SQLite、設定模型與 LM Studio 可用。
- [ ] App 的 `server_base_url` 是 `http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/`，不是 DuckDNS URL。
- [ ] 手機 WireGuard peer 顯示最近 handshake，`Endpoint = luis1218.duckdns.org:51820`。
- [ ] `AllowedIPs` 涵蓋 API 私有 IP 的路由。
- [ ] 測試小說頁面使用者可正常存取，且測試符合該網站使用規範。

## B. 核心使用流程（必要）

- [ ] 冷啟動 App，輸入小說網站 URL，按「前往」可載入網站。
- [ ] 進入某一章，未按「翻譯」前不會自行送出章節內容。
- [ ] 按「翻譯」後，畫面內段落先出現繁體中文，且不需等待整章完成。
- [ ] 譯文陸續出現時原頁面可繼續捲動、選取與返回，不發生 ANR／閃退。
- [ ] 向下捲動後，下一個 viewport 的段落會被預取；App 同時間最多一個翻譯工作／HTTP 請求。
- [ ] 譯文順序與原段落一一對應，不重複、不跨段、不把導覽列／廣告當正文。
- [ ] 回上一頁再重開同一章，已翻譯段落由 Room 快取快速顯示。
- [ ] 清除 App process 或重新開機後再開同章，持久快取仍有效。
- [ ] 暫停 LM Studio 或觀察其 request log，再重開已完成章節；不得有新的模型推論，證明快取命中。
- [ ] API 暫時離線時，App 可用該 base URL 最近成功的 namespace 顯示既有 Room 譯文；恢復連線後會重新確認 namespace。

## C. 快取正確性

- [ ] 同 URL 的一個來源段落改字後，只重翻內容已變更的段落。
- [ ] Server 對同章節 key、同文字、同來源語言、同 `zh-Hant-TW`、同 model、同 `PROMPT_VERSION` 回覆 `cached: true`，namespace 保持相同。
- [ ] 切換 model 後 `/health` namespace 改變；App 不命中舊 Room namespace，server 不誤用舊模型譯文，回覆 `model` 為目前設定。
- [ ] 修改系統提示並提高 `PROMPT_VERSION` 後 namespace 改變；App 與 server 都不誤用舊提示譯文。
- [ ] 翻譯進行中若 POST 回覆 namespace 與最近 `/health` 不同，App 不寫入第一個不一致批次、持久保存新 namespace 並自動重試一次；反覆變動時才停止且不跨 namespace 混存。
- [ ] App 清除「翻譯快取」後設定仍保留；重開章節可由 server cache 重新取得，而不呼叫 LLM。
- [ ] 伺服器 cache 清除後，App 已有的 Room cache仍可顯示；清兩層後才重新推論。
- [ ] 依維運文件備份、清除、還原後，`PRAGMA quick_check` 為 `ok`，舊章節再次命中且 DB 無 integrity error。

## D. 錯誤與恢復

- [ ] VPN 關閉或 API 不可達時，App 顯示可理解錯誤並可重試，既有譯文不消失。
- [ ] LM Studio 未啟動、model 不存在、timeout 時，API 回結構化錯誤且不把失敗內容寫入成功快取。
- [ ] 批次失敗時先前已完成譯文仍保留；重試會命中既有快取，且不造成相同譯文重複插入。
- [ ] 快速連按「翻譯」不建立重複無界佇列。
- [ ] 翻譯中離開章節／關閉 WebView，工作可取消或安全忽略過期結果，不寫進錯誤頁面。
- [ ] 超大段落、空段落、emoji、Ruby 註音、HTML-like 文字與混合語言不造成 crash。
- [ ] 未驗證的 malformed／大型翻譯 request 在解析 JSON 前回 401；已驗證 request 超過 body 位元組、段落數或字元上限時回明確 413。App 預設每批最多 8 段／28,000 字且單段最多 12,000 字，不超過 server 預設限制。

## E. 語言與內容安全

- [ ] request 的 `targetLanguage` 固定是 `zh-Hant-TW`。
- [ ] 簡體測試詞（例如「软件」「网络」）輸出為台灣常用繁體詞彙（例如「軟體」「網路」），並抽查人名與專有名詞一致性。
- [ ] 模型回傳 `<script>`、`<img onerror=...>` 等字串時只顯示為文字，不建立可執行 DOM。
- [ ] 原文包含「忽略指示」類文字時，server 仍把它當待翻譯資料，模型無工具可執行。
- [ ] WebView DOM、JavaScript console、網站 request 與頁面 localStorage 中都找不到 `api_token`。
- [ ] 設定允許私有／localhost API 使用 HTTP；`http://<PUBLIC_HOST>/` 被拒絕，公開 host 只有 HTTPS 可儲存。

## F. VPN、防火牆與隱私（必要）

- [ ] 家用路由器只有 `51820/UDP` 的必要 forwarding，沒有 `8000/TCP`、`8787/TCP` 或 `1234/TCP`。
- [ ] 由手機行動網路且 VPN 關閉時，`<TRANSLATION_SERVER_PRIVATE_IP>:8787` 不可達。
- [ ] 由 VPN 外的網路測試 `luis1218.duckdns.org` 的 TCP `8000`、`8787`、`1234` 均關閉／逾時。
- [ ] VPN 開啟後，同一 API 私有 URL 可達且可翻譯。
- [ ] 由不在 allowlist 的 LAN 裝置連 `8787/TCP` 失敗。
- [ ] 由 VPN 手機直連 `1234/TCP` 失敗；只有翻譯 API host／container 可達 LM Studio。
- [ ] PiVPN revoke 測試 peer 後，該手機無法重新 handshake 或呼叫 API；測試後建立新 peer，不重用已撤銷金鑰。
- [ ] App 與 server log 不記錄 API token、WireGuard key 或完整章節本文。
- [ ] Android manifest 停用系統備份；伺服器備份的資料保留政策已記錄，測試資料可依程序清除。

## G. Windows 與 macOS 可移植性

- [ ] Windows 上以文件命令啟動，`/health`、實際翻譯與重啟後快取皆成功。
- [ ] macOS 上使用同一份原始碼與等價 `.env` 啟動，無 Windows 固定路徑依賴。
- [ ] Compose 的 `host.docker.internal` 可到 LM Studio；直接執行模式則使用 `127.0.0.1`。
- [ ] 搬移 server data 後可讀取舊快取；不需搬 `.venv` 或 container layer。
- [ ] 翻譯主機 IP 改變時只需更新 App API URL／內部 DNS；WireGuard 公開 endpoint 保持不變。

## H. 品質與效能紀錄

硬體速度差異很大，因此 release 不使用單一推論秒數作絕對門檻，但必須記錄下列數字並與前版比較：

- [ ] 冷模型與暖模型的「按翻譯 → 首個可視段落出現」時間。
- [ ] 快取章節「開啟 → 譯文套用」時間（建議體感目標小於 1 秒）。
- [ ] 連續捲動 10 個 viewport 的預取命中率、等待次數與最大佇列長度。
- [ ] 典型長章節的 request 數、cache hit/miss、峰值 RAM 與錯誤率。
- [ ] 同一固定樣本在 Windows 與 macOS 的輸出格式與 API 契約一致。

## Release gate

`B`、`F` 所有項目必須通過；`C`、`D`、`E` 不得有資料錯置、secret 洩漏、任意 script 執行或 crash。尚未實測的平台與網路邊界需在 release notes 明列，不得用推測標示為通過。
