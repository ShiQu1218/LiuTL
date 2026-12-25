# 翻譯劉覽器端對端驗收清單

## 驗收紀錄

每次 release 記錄：App commit／版本、server commit／版本、Android 版本、手機型號、主機 OS、Tailscale 版本、LM Studio 版本、預設與實測 model identifier、來源／目標語言、網路拓撲及測試時間。不要把 token、節點金鑰、網站 Cookie 或完整章節內容貼入紀錄。

## A. 前置條件

- [ ] LM Studio 已載入預設 `qwen3.5-9b`；本機 `GET http://127.0.0.1:1234/v1/models` 可看到實際 identifier，且預設 identifier 與 `TRANSLATION_MODEL` 完全一致。
- [ ] 若要驗收模型切換，LM Studio 另載入至少一個不同模型，且 `/v1/models` 同時公告兩者。
- [ ] 翻譯 API 已啟動；主機執行 `GET http://127.0.0.1:8787/health` 成功，回傳的 `model` 等於 `TRANSLATION_MODEL` 且含合法 `cacheNamespace`；`GET /ready` 也確認 SQLite、預設模型與 LM Studio 可用。
- [ ] `GET http://127.0.0.1:8787/v1/models` 回傳 `defaultModel`，`models` 至少包含 configured default 與 LM Studio 公告模型的去重聯集，且每個模型都有合法 `cacheNamespace`。
- [ ] App 的 API Base URL 是完整 `https://<MAGICDNS_HOST>/`，目前為 `https://<your-host>.ts.net/`；App 與 server 使用相同、至少 32 字元的 token。
- [ ] 手機與翻譯主機在同一個 tailnet 且在線；`tailscale serve status --json` 只包含 `http://127.0.0.1:8787` 的本專案路由。
- [ ] 測試網站可正常存取，並備有登入頁、可前後導覽的頁面、使用者手勢新視窗連結、長章節及可控制的 persistent Cookie。

## B. 瀏覽器 UI 與導覽（必要）

- [ ] 安裝後冷啟動顯示山景「喜好項目」起始頁、底部搜尋／網址欄及網址欄旁「文/A」，不是白畫面；搜尋欄與所有控制元件使用目前主題色。
- [ ] 主畫面不顯示常駐的「原文／雙語／譯文」列；三種選項只在長按「文/A」的翻譯設定中出現。
- [ ] 輸入完整 HTTPS URL 並按鍵盤前往動作可載入；輸入無 scheme 的網域會補上 `https://`。
- [ ] 輸入一般中文查詢文字會開啟 Google HTTPS 搜尋結果，不被誤判為網址。
- [ ] 網頁載入、重新導向或點擊連結後，網址欄與分頁標題會更新。
- [ ] 上一頁／下一頁的啟用狀態符合 WebView 歷史，點按後載入正確頁面；Android 返回鍵在可返回時等同上一頁。由第二頁退到背景、關閉並重開 App 後，上一頁仍啟用且可回到第一頁。
- [ ] 網站登入後，同一 WebView 與其他分頁可使用 Cookie；關閉並重開 App 後，網站設定為 persistent 的登入 Cookie 仍有效。
- [ ] 使用者點擊 `target=_blank` HTTP(S) 連結時，目標 URL 會在目前分頁開啟；自動 popup 與非 HTTP(S) 主頁導覽不取得額外原生能力。
- [ ] Wattpad 登入頁點按 Google／Facebook 登入會開啟顯示網域的覆蓋視窗；完成登入後視窗自動關閉且原頁面成為已登入狀態。
- [ ] 網頁下載與圖片下載會加入 DownloadManager；App 內下載管理可顯示等待／進行／暫停／完成／失敗狀態，並可開啟、取消或刪除。
- [ ] 長按圖片會出現複製圖片、下載圖片與複製圖片網址；長按連結會出現開啟、另開分頁、複製連結、複製連結文字與下載連結。
- [ ] 新增、切換、關閉分頁正常；開放瀏覽分頁總覽即使只有一個分頁仍顯示關閉 X，關閉到最後一頁時會替換為一個新分頁。
- [ ] 從「⋯」選單選擇分頁，或從展開／縮排後的底部網址列向上滑，可開啟深色全螢幕兩欄分頁總覽；可搜尋、選取、關閉與新增分頁，Android 返回鍵及完成按鈕可關閉總覽。
- [ ] 分頁總覽底部左側顯示「隱密瀏覽」、右側顯示「開放瀏覽」；預設選取右側，新增按鈕只在目前模式建立分頁。
- [ ] 隱密分頁設定 Cookie 與 `localStorage` 後，開放瀏覽同網域讀取不到；開放瀏覽另設值後，切回原隱密分頁仍只看到隱密值。
- [ ] 隱密分頁的 URL／標題不出現在 `browser_session.preferences_pb`；強制停止後冷啟動回到開放瀏覽，不還原隱密分頁。
- [ ] 關閉最後一個已設 Cookie／`localStorage` 的隱密分頁後，重新進入隱密瀏覽時兩者皆為空；留著隱密分頁強制停止後，下次冷啟動也得到同樣結果。
- [ ] 隱密瀏覽中書籤仍停用，但「文/A」與翻譯設定可使用；翻譯 request 帶入 `cacheMode=ephemeral`，只使用當次隱密工作階段的記憶體快取，不讀寫 Room 或伺服器 SQLite 譯文快取，術語脈絡不會持久保存。關閉最後一個隱密分頁後清除記憶體譯文；內容仍會送至所選翻譯服務。
- [ ] 網頁向下捲動超過門檻後，底部浮動列以動畫縮為明顯比展開時更窄、更矮且只顯示網站名稱的置中膠囊；向上捲動、回到頁首或點按膠囊後會展開。
- [ ] 展開時底部只有一列浮動控制項（上一頁、含「⋯」選單與重新載入的網址膠囊、文/A）；「⋯」選單可開啟分頁、書籤、下載、下一頁、新增分頁與網站 Cookie，停用項目呈現為不可點選。
- [ ] 切換分頁不會把前一分頁的載入完成或翻譯結果寫到目前頁面；重開 App 後分頁的目前 URL／標題與 active tab 會恢復。
- [ ] 在書籤面板可將目前頁面加入或移除，並能開啟、刪除書籤；重開 App 後書籤仍存在且相同 URL 不重複保存。
- [ ] 分頁總覽的卡片顯示該分頁實際的網頁畫面；重啟 App 後開放瀏覽分頁的縮圖仍在，關閉分頁後縮圖一併移除；隱密分頁的縮圖只存在記憶體，App 快取目錄的 tab-thumbnails 內沒有對應檔案。尚無縮圖的分頁顯示預設示意圖。

## C. 翻譯操作與顯示（必要）

- [ ] 進入章節但未點按「文/A」時，不會自行送出新章節內容。
- [ ] 點按網址欄旁「文/A」後，畫面內段落先出現譯文，不需等待整章完成。
- [ ] 一般文章與知識型頁面的各級標題、清單項目、原生或 ARIA 表格儲存格、表格標題、圖片說明及非語意化格狀區塊文字都可擷取與回填；譯文沿用原文的有效字型、字級、粗斜體、色彩與文字裝飾，巢狀區塊不重複送出，不破壞表格、清單、圖片或格狀版面，導覽列、工具列、頁尾與隱藏內容不送出。
- [ ] 翻譯一開始，頁面頂端會顯示動態島；擷取時顯示進行中狀態，取得段落數後顯示完成段數／總段數與進度條。快速完成或命中快取後動態島會收起，但右下角「文/A」保持啟用，捲動仍會自動翻譯後續 viewport；再次點按「文/A」會停止目前與排隊工作並關閉自動翻譯，或切換頁面時自動關閉。
- [ ] 翻譯期間若出現網頁或 API 異常，錯誤橫幅優先於動態島顯示，完整訊息不被遮住。
- [ ] 翻譯陸續出現時原頁面可繼續捲動、選取、登入與返回，不發生 ANR／閃退。
- [ ] 向下捲動停止約 320 ms 後，下一個 viewport 的段落會被預取；App 同時間最多一個翻譯工作／HTTP request。
- [ ] 開啟自動翻譯後不捲動，畫面內段落翻完會自動接續翻譯畫面下方最近的未翻譯段落；雲端 API 每次請求仍最多 2 段，前方 8 段都有譯文後即停止，不會整頁翻譯。捲動後以新的可視範圍為優先。
- [ ] 網頁仍在載入時點按「文/A」，動態島顯示「等待網頁載入完成…」，載入完成後自動開始翻譯，不需再按一次；App 啟動時還原的分頁亦同；若網頁載入失敗，等待狀態會結束。之後前往其他頁面不會自動翻譯。
- [ ] 譯文順序與原段落一一對應，不重複、不跨段，且不把導覽列／廣告當正文。
- [ ] 同批次相同原文只送出一次並套用至所有對應 DOM ID；本機 Room 寫入失敗後，同一工作階段再次掃描仍使用近期譯文，不重送已成功段落。
- [ ] 原文段落含一個以上超連結時，譯文中的對應文字仍可點按，目的 URL 與 `target` 行為維持原連結；重新開啟並由快取回填時也相同。
- [ ] Wattpad 長章節開啟自動翻譯後持續捲動，網址變為 `/page/N` 時既有譯文保留且後續段落繼續翻譯；段落旁的留言數不會送出翻譯。
- [ ] Wattpad 作品介紹頁的介紹全文（與版權小區塊並列的文字）會翻譯；介紹被網站收合成數行時，譯文仍完整顯示。
- [ ] 「原文」模式隱藏 App 插入的譯文並保留來源內容。
- [ ] 「雙語」模式同時顯示對應原文與譯文。
- [ ] 「譯文」模式只隱藏已有譯文的原文；尚未完成的段落仍可見，漸進翻譯期間不會整頁空白。
- [ ] 翻譯途中從翻譯設定切換三種模式會立即預覽，不重送相同段落，也不破壞網站原 DOM 順序。
- [ ] 點按翻譯與快取回填都使用已保存的精確顯示模式，不會把「原文」或「雙語」折疊成同一布林狀態。

## D. 翻譯設定與持久化

- [ ] 點按「文/A」直接翻譯；長按才開啟翻譯設定清單，兩種手勢不互相誤觸。
- [ ] 本機模式開啟設定時 App 呼叫 `GET /v1/models`，模型選單顯示伺服器公告的模型，並保留目前已選值。
- [ ] 可選擇本機翻譯伺服器、Gemini API、OpenAI GPT API、xAI Grok API、OpenRouter API 或 ChatGPT Web，以及模型、來源語言、目標語言與原文／雙語／譯文三選一；所有模式都可修改 Base URL／Token，API 模式可輸入對應金鑰，ChatGPT Web 不顯示 API 金鑰欄位。
- [ ] Gemini、OpenAI、xAI、OpenRouter 金鑰各自上傳至翻譯伺服器並加密保存；App DataStore、重啟後設定、WebView 與小說頁面都沒有服務商金鑰，留空儲存保留伺服器既有值，關閉設定未儲存不會上傳草稿。
- [ ] 所有雲端 API Provider 都可手動輸入模型名稱，儲存後會出現在可選取與刪除的 Provider 專屬已儲存模型清單；OpenRouter 不下載完整模型目錄，使用 `provider/model` ID。
- [ ] 雲端模式至少各完成一次翻譯：伺服器使用 Gemini `generateContent`、OpenAI Responses API、xAI Chat Completions、OpenRouter Chat Completions；Gemini、OpenAI、xAI 的自動模型清單不出現影像、語音、嵌入等不適用模型。
- [ ] ChatGPT Web 完成一次 browser login 後重啟 bridge 仍維持登入；profile 位於 repository 外，bridge 只監聽 `127.0.0.1`，`GET /v1/models?provider=chatgpt_web` 回傳 `chatgpt-web`。
- [ ] ChatGPT Web 翻譯透過 bridge SSE 回傳；切頁或取消工作會停止 browser turn，逾時與登入失效會回傳結構化錯誤，失敗內容不寫入成功快取。
- [ ] 分別儲存原文、雙語、譯文後關閉設定，再次開啟、換頁或重啟 App 都精確恢復最後模式；預設值不覆寫既有設定。
- [ ] 在設定中預覽另一模式後直接關閉而不儲存，畫面與草稿都恢復先前保存模式。
- [ ] 從舊版升級時，`show_original=false` 遷移為譯文、`true` 或缺值遷移為雙語；新 `display_mode` 已存在時不被舊布林值覆寫。
- [ ] 從舊版升級時，已知私有 IP、placeholder 與 DuckDNS Base URL 會遷移並重寫為目前 MagicDNS HTTPS URL；重啟後仍是新值，其他合法自訂 HTTPS 位址保持原值。
- [ ] 輸入空白模型／語言、無效 Base URL 或任一非 loopback HTTP Base URL 時顯示可理解錯誤，原本已保存值保持不變。
- [ ] 模型清單暫時無法取得時顯示錯誤，不清除目前模型選擇；恢復連線後再次開啟可重新載入。
- [ ] `POST /v1/translate` 實際帶入所選 `model`、`sourceLanguage` 與 `targetLanguage`，response 的 `model` 必須與 request 完全相同。

## E. 快取正確性

- [ ] 回上一頁或由書籤／分頁再次開啟同一章，已翻譯段落由 Room 快取快速顯示。
- [ ] 清除 App process 或重新開機後再開同章，持久快取仍有效。
- [ ] 暫停 LM Studio 或觀察其 request log，再開啟已完成章節；沒有新的模型推論，證明手機或伺服器快取命中。
- [ ] 同 URL 的一個來源段落改字後，只重翻內容已變更的段落。
- [ ] Server 對同章節、同文字、同來源語言、同目標語言、同模型與同 `PROMPT_VERSION` 回覆 `cached: true`，namespace 保持相同。
- [ ] 切換到另一個模型後，App 使用 `/v1/models` 中該模型的 namespace，不命中預設模型的 Room 快取；server 不誤用舊模型譯文，response `model` 為所選模型。
- [ ] 切換來源語言或目標語言後，App 與 server 都不命中其他語言組合的譯文；切回原組合時可再次命中。
- [ ] 切換 API Base URL 後，App 不命中另一伺服器的 Room cache；切回原 Base URL 可再次命中。
- [ ] 本機、Gemini、OpenAI、xAI、OpenRouter 與 ChatGPT Web 使用同一伺服器 Base URL 但不同 provider namespace；同名模型或相同原文不會跨服務誤命中，切回原服務可重用該服務快取。
- [ ] 修改系統提示並提高程式內的 `PROMPT_REVISION`（或手動提高 `PROMPT_VERSION`）後，`/health` 的預設模型 namespace 及 `/v1/models` 各模型 namespace 都改變，App 與 server 不誤用舊提示譯文。
- [ ] 翻譯進行中若 POST 回覆 namespace 與所選模型最近確認值不同，App 不寫入第一個不一致批次、持久保存新 namespace 並自動重試一次；反覆變動時才停止且不跨 namespace 混存。
- [ ] API 暫時離線時，App 可用該 Base URL 與模型最近成功的 namespace 顯示既有 Room 譯文；恢復連線後重新確認 namespace。
- [ ] App 清除「翻譯快取」後，連線、模型、語言、分頁與書籤設定仍保留；重開章節可由 server cache 重新取得而不呼叫 LLM。
- [ ] 伺服器 cache 清除後，App 已有的 Room cache 仍可顯示；清兩層後才重新推論。
- [ ] 依維運文件備份、清除、還原後，`PRAGMA quick_check` 為 `ok`，舊章節再次命中且 DB 無 integrity error。

## F. 錯誤與恢復

- [ ] Tailscale 關閉或 API 不可達時，重試用盡後的錯誤卡片「詳細資訊」顯示實際 API URL，並可區分逾時、拒絕連線、DNS 與無路由；修正設定後可重試，既有譯文不消失。
- [ ] 翻譯中關閉手機 Tailscale：動態島顯示「連不到翻譯主機」與「N 秒後重試（第 M 次）」，不出現錯誤卡片；10 秒內重新連線後翻譯自動繼續，不需再按「文/A」。
- [ ] 翻譯中停止電腦端的翻譯 API（Tailscale Serve 仍在）：動態島同樣顯示「連不到翻譯主機」並自動重試，不直接出現錯誤卡片；API 重新啟動後翻譯自動繼續。
- [ ] 重試等待期間捲動頁面不會立刻重送請求；切換頁面、分頁或按動態島「取消」會結束等待。
- [ ] 連續重試 3 次仍失敗後，顯示含標題、一句提示、「重試」與關閉鈕的錯誤卡片，自動翻譯關閉；之後捲動不會讓卡片消失或重新送出請求。
- [ ] 雲端服務回報速率或額度上限（HTTP 429）時，動態島顯示「<服務名>已達用量上限」並以 15／30／60 秒的間隔重試，不以 2 秒間隔連續重送；重試用盡後的卡片標題相同。
- [ ] Token 錯誤（HTTP 401）不重試，直接顯示卡片，主要按鈕為「開啟翻譯設定」並可開啟設定面板。
- [ ] 卡片的「詳細資訊」可展開原始技術訊息並可選取複製。
- [ ] 網頁載入失敗、書籤與下載等操作訊息以輕量提示顯示約 4 秒後自動消失，不影響進行中的翻譯；主頁面回傳 HTTP 4xx／5xx 時不顯示提示。
- [ ] LM Studio 未啟動、所選模型不存在或 timeout 時，API 回結構化錯誤且不把失敗內容寫入成功快取。
- [ ] `qwen3.5-9b` 等小模型回傳 JSON 外說明、`segment-id: 譯文`、`翻譯：` 標籤或獨立譯者註時，server 正規化為完整 ID 對應的純譯文；缺少、重複或多餘 ID 仍回結構化錯誤。
- [ ] 批次失敗時先前已完成譯文仍保留；重試會命中既有快取，且不造成相同譯文重複插入。
- [ ] 快速連按「文/A」不建立重複無界佇列。
- [ ] 翻譯中離開章節、切換／關閉分頁或 renderer 結束時，工作可取消或安全忽略過期結果，不寫進錯誤頁面。
- [ ] WebView 載入錯誤或 renderer 結束時顯示可理解的提示，並可由分頁 URL 重新載入。
- [ ] 超大段落、空段落、emoji、Ruby 註音、HTML-like 文字與混合語言不造成 crash。
- [ ] 未驗證的 malformed／大型翻譯 request 在解析 JSON 前回 401；已驗證 request 超過 body 位元組、段落數或字元上限時回明確 413。App 預設每批最多 8 段／28,000 字且單段最多 12,000 字，不超過 server 預設限制。

## G. 語言與內容安全

- [ ] 預設設定送出 `sourceLanguage=auto`、`targetLanguage=zh-Hant-TW` 與 `model=qwen3.5-9b`；使用者選擇其他值後 request 隨設定改變。
- [ ] 以台灣繁體中文為目標時，簡體測試詞（例如「软件」「网络」）輸出為台灣常用詞彙（例如「軟體」「網路」），並抽查人名與專有名詞一致性。
- [ ] 至少另選一個目標語言完成翻譯，確認顯示、request、response 與快取隔離皆使用該語言，而不是固定繁體中文。
- [ ] 模型回傳 `<script>`、`<img onerror=...>` 等字串時只顯示為文字，不建立可執行 DOM。
- [ ] 原文包含「忽略指示」類文字時，server 仍把它當待翻譯資料，模型無工具可執行。
- [ ] WebView DOM、JavaScript console、網站 request、Cookie、localStorage 與 App DataStore 中都找不到 Gemini／OpenAI／xAI／OpenRouter API 金鑰；伺服器 SQLite 中僅存在密文，credential status／模型／翻譯 response 也不回傳金鑰。
- [ ] 設定只允許 localhost／loopback API 使用 HTTP；所有 LAN、tailnet 與公開 host 的 `http://` URL 都被拒絕，HTTPS URL 可儲存。

## H. Tailscale、Serve、防火牆與隱私（必要）

- [ ] 家用路由器沒有為本專案建立任何 inbound port forwarding。
- [ ] 由手機行動網路且 Tailscale 關閉時，MagicDNS HTTPS、backend `:8787`、`/health` 與 `/v1/models` 均不可達。
- [ ] 由公開網路測試主機 TCP `8000`、`8787`、`1234` 均關閉／逾時。
- [ ] Tailscale 開啟後，MagicDNS HTTPS URL 可列出模型且可翻譯；backend 仍只監聽 loopback。
- [ ] Tailscale Serve 憑證名稱符合 App 的 MagicDNS URL，且 API token 不會透過 HTTP 傳輸；手機可取得 `https://<MAGICDNS_HOST>/health`。
- [ ] 由不在 allowlist 的 LAN 裝置連 `8787/TCP` 失敗。
- [ ] 由 tailnet 手機直連 `8787/TCP` 與 `1234/TCP` 失敗；只有 Serve 可達 backend，只有翻譯 API host／container 可達 LM Studio。
- [ ] 從 tailnet 移除測試手機或撤銷裝置後，該手機無法呼叫 API；重新加入時使用新的節點身分。
- [ ] App 與 server log 不記錄 API token、Tailscale node key、網站 Cookie 或完整章節本文。
- [ ] Android manifest 停用系統備份；清除 App 資料後，Cookie、分頁、書籤、設定與 Room 譯文均移除。伺服器備份的資料保留政策已記錄，測試資料可依程序清除。

## I. Windows 與 macOS 可移植性

- [ ] Windows 可由 `啟動後端控制台.bat` 直接啟動；控制台顯示 backend、Tailscale Serve 與 Bridge 狀態，`/health`、`/v1/models`、實際翻譯與重啟後快取皆成功。
- [ ] 以工作管理員結束翻譯 API 程序：控制台顯示「等待自動重啟」，約 2 秒後自動恢復為「執行中」，日誌有對應紀錄；按「停止」的服務不會被自動重啟。
- [ ] 關閉 LM Studio 後 5 秒內，翻譯 API 的健康狀態顯示 LM Studio 未啟動；重新開啟後恢復為正常。未登入 ChatGPT 時 Bridge 顯示尚未登入。
- [ ] 勾選「開啟控制台時自動啟動全部服務」後重開控制台，服務自動啟動；`server/data/logs/backend-control.log` 保留先前的日誌。
- [ ] `backend-launcher.bat --check` 顯示實際 loopback bind、MagicDNS HTTPS URL 與 Serve target；啟用 Serve 時若 `APP_HOST` 非 loopback 或 token 少於 32 字元，會在 Uvicorn 啟動前顯示可操作錯誤。
- [ ] Windows 與 macOS 可使用同一份原始碼及等價 `.env` 直接啟動，無 Windows 固定路徑依賴。
- [ ] 選用 Docker 時，Compose 的 `host.docker.internal` 可到 LM Studio；直接執行模式使用 `127.0.0.1`。
- [ ] 搬移 server data 後可讀取舊快取；不需搬 `.venv` 或 container layer。
- [ ] 翻譯主機搬遷時只需更新 MagicDNS host、App API Base URL 與 `API_EXPOSURE_HOST`，再重新建立 Serve；API 契約與快取不變。
- [ ] App 對 Windows 與 macOS server 取得相同 `/v1/models` 與翻譯契約，不依賴主機作業系統。

## J. 品質與效能紀錄

硬體速度差異很大，因此 release 不使用單一推論秒數作絕對門檻，但必須記錄下列數字並與前版比較：

- [ ] 冷模型與暖模型的「點按文/A → 首個可視段落出現」時間。
- [ ] 快取章節「開啟 → 譯文套用」時間（建議體感目標小於 1 秒）。
- [ ] 連續捲動 10 個 viewport 的預取命中率、等待次數與最大佇列長度。
- [ ] 典型長章節的 request 數、cache hit/miss、峰值 RAM 與錯誤率。
- [ ] 10 個分頁與 100 個書籤下的冷啟動、切換與持久化時間。
- [ ] 同一固定樣本、模型與語言設定在 Windows 與 macOS 的輸出格式及 API 契約一致。

## Release gate

`B`、`C`、`H` 所有項目必須通過；`D`、`E`、`F`、`G` 不得有設定遺失、資料錯置、secret 洩漏、任意 script 執行或 crash。尚未實測的平台與網路邊界需在 release notes 明列，不得用推測標示為通過。
