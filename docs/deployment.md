# Tailscale、Windows、macOS 與容器部署

## 目標拓撲

手機與翻譯主機都直接加入同一個 tailnet。Tailscale Serve 在翻譯主機提供
MagicDNS HTTPS，並只轉送到 loopback backend：

```text
Android App
  └─ https://<MAGICDNS_HOST>/
       └─ Tailscale Serve :443
            └─ http://127.0.0.1:8787
                 ├─ SQLite
                 ├─ LM Studio 127.0.0.1:1234
                 └─ ChatGPT Web Bridge 127.0.0.1:8765
```

目前部署 profile：

| 名稱 | 值／用途 |
| --- | --- |
| `<MAGICDNS_HOST>` | `<your-host>.ts.net` |
| App API URL | `https://<your-host>.ts.net/` |
| backend | `127.0.0.1:8787` |
| Tailscale Serve target | `http://127.0.0.1:8787` |
| LM Studio | `127.0.0.1:1234` |
| ChatGPT Web Bridge | `127.0.0.1:8765` |

這個 profile 採 split tunnel，不設定 exit node 或 subnet router。小說網站流量維持
手機原本的網際網路路徑，只有翻譯 API 流量進入 tailnet。家用路由器不需任何
inbound port forwarding。

## 1. Tailscale 節點與 Serve

1. 手機與翻譯主機安裝 Tailscale，登入同一個 tailnet。
2. 在翻譯主機確認節點在線及完整 MagicDNS 名稱：

   ```powershell
   & "$env:ProgramFiles\Tailscale\tailscale.exe" status
   & "$env:ProgramFiles\Tailscale\tailscale.exe" status --json
   ```

3. `server/.env` 設定：

   ```dotenv
   APP_HOST=127.0.0.1
   APP_PORT=8787
   API_EXPOSURE_HOST=<your-host>.ts.net
   API_BEARER_TOKEN=<AT_LEAST_32_RANDOM_CHARACTERS>
   TAILSCALE_SERVE_ENABLED=true
   TAILSCALE_EXECUTABLE=
   ```

4. 從 `啟動後端控制台.bat` 按「全部啟動」。控制台會驗證：
   - 本機 Tailscale 節點在線。
   - `API_EXPOSURE_HOST` 與節點 MagicDNS 完全相同。
   - 既有 Serve 設定未占用此節點。
   - Bearer Token 長度符合遠端入口要求。
   - Serve 實際指向 `http://127.0.0.1:8787`。

5. 也可用 CLI 建立同一份持久設定：

   ```powershell
   & "$env:ProgramFiles\Tailscale\tailscale.exe" serve --bg --yes http://127.0.0.1:8787
   & "$env:ProgramFiles\Tailscale\tailscale.exe" serve status --json
   ```

   第一次使用 Serve 時，CLI 可能顯示 `login.tailscale.com/f/serve` 的一次性授權網址；
   控制台會自動開啟該頁。由 tailnet 管理員登入並啟用 HTTPS 後，重新執行同一
   命令或再按一次「啟動」即可。

   `--bg` 讓設定由 Tailscale daemon 持有並在服務重啟後恢復。控制台的「停止」
   會執行 `tailscale serve reset`，且只在目前路由確實指向本專案 backend 時執行，
   避免覆寫其他用途的 Serve 設定。

若 tailnet policy 已改成限制模式，至少允許手機使用者或群組存取翻譯主機的
`tcp:443`。新規則使用 grants；翻譯主機可套用 `tag:translation-server`：

```json
{
  "tagOwners": {
    "tag:translation-server": ["<TAILNET_ADMIN>"]
  },
  "grants": [
    {
      "src": ["<TAILNET_USER>"],
      "dst": ["tag:translation-server"],
      "ip": ["tcp:443"]
    }
  ]
}
```

## 2. LM Studio

1. 載入 `qwen3.5-9b` 或實際要使用的模型。
2. API 直接在 host 執行時，LM Studio 保持 loopback：

   ```bash
   lms server start --port 1234
   ```

3. 在 host 驗證：

   ```powershell
   curl.exe http://127.0.0.1:1234/v1/models
   ```

4. 容器模式使用 `http://host.docker.internal:1234/v1`。此時 LM Studio 需要接受
   Docker Desktop VM／bridge 的連線，並應啟用 Require Authentication、設定
   `LM_STUDIO_API_KEY`，再由主機防火牆只允許實際 Docker 來源。

LM Studio 的 `1234/TCP` 不放入 Tailscale Serve，也不建立 LAN 或 WAN ingress。

## 3. Windows 啟動

### 直接執行（目前推薦）

直接執行可讓 backend、LM Studio 與 ChatGPT Web Bridge 全部保持 loopback：

```powershell
cd server
py -3.12 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -e ".[chatgpt-web]"
python -m playwright install chromium
if (!(Test-Path .env)) { Copy-Item .env.example .env }
python -m app
```

日常使用可直接雙擊根目錄的 `啟動後端控制台.bat`。控制台分別管理：

- 翻譯 API
- Tailscale Serve
- ChatGPT Web Bridge
- ChatGPT 登入視窗

控制台會監看翻譯 API 與 ChatGPT Web Bridge：服務異常結束時，依 2／5／15／30／60 秒退避自動重啟，連續 5 次失敗後停止並在日誌提示。每個服務的狀態下方有第二行健康狀態，包含 LM Studio 是否可用與 ChatGPT 是否已登入。可勾選「開啟控制台時自動啟動全部服務」。日誌同時保存於 `server/data/logs/backend-control.log`。修改 `.env` 後按「全部重新啟動」即可套用；僅 Tailscale Serve 相關設定需重新開啟控制台。

### 容器模式

Tailscale 安裝在 host，不放進翻譯 API 容器：

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
if (!(Test-Path server\.env)) { Copy-Item server\.env.example server\.env }
# 根目錄 .env：API_EXPOSURE_HOST=<your-host>.ts.net
# server/.env：TAILSCALE_SERVE_ENABLED=true，並設定長 Bearer Token
docker compose config --quiet
docker compose up -d --build
curl.exe http://127.0.0.1:8787/health
```

Compose 只把容器 `8000/TCP` 發布到 host `127.0.0.1:8787`；host 上的 Tailscale
Serve 再將私有 HTTPS 入口轉到這個 loopback port。

Docker 模式不支援 ChatGPT Web：Bridge 必須在主機桌面上操作已登入的瀏覽器，且刻意只監聽主機的 `127.0.0.1`，容器內的 `127.0.0.1` 指向容器本身，連不到它（請求會回 503 `chatgpt_web_bridge_unavailable`）。要用 ChatGPT Web 時，請改用直接執行或後端控制台啟動伺服器。

## 4. macOS 啟動與搬機

1. 在新主機安裝並登入同一個 tailnet。
2. 將主機名稱改成不含敏感資訊的固定名稱，再取得新的 MagicDNS FQDN。
3. 搬移 `server/.env` 與 `server/data/`；不搬 `.venv` 或容器層。
4. 同步更新：
   - `server/.env` 的 `API_EXPOSURE_HOST`
   - 根目錄 `.env`（容器模式）
   - 行動端 `DEFAULT_SERVER_BASE_URL` 或 App 內儲存的 URL
5. 啟動 backend，再執行：

   ```bash
   tailscale serve --bg --yes http://127.0.0.1:8787
   tailscale serve status --json
   ```

主機搬遷不需 DHCP reservation、公開 DNS 或路由器設定。

## 5. ChatGPT Web Browser Bridge

首次使用先登入：

```powershell
cd server
.\.venv\Scripts\python.exe -m app.chatgpt_web_bridge login
```

登入 profile 位於 repository 外，`CHATGPT_WEB_BRIDGE_URL` 維持
`http://127.0.0.1:8765`。控制台啟動 Bridge 後，翻譯 API 透過 loopback SSE 使用它。

Bridge 必須設定共用 secret 才會啟動（backend 與 Bridge 都從 `server/.env` 讀取）。
後端控制台啟動翻譯 API 或 Bridge 時，若 `server/.env` 與環境變數都沒有設定，會自動產生一組
隨機值寫入 `server/.env`，並在必要時重新啟動已執行的翻譯 API。手動執行 Bridge 時請自行設定：

```dotenv
CHATGPT_WEB_BRIDGE_SECRET=<python -c "import secrets; print(secrets.token_urlsafe(32))">
```

設定後 backend 會以 `X-Bridge-Secret` header 呼叫 Bridge，Bridge 用常數時間比對，
缺少或錯誤時 `/v1/*` 回 401（`/health` 不受影響，控制台健康檢查照常）。Host 檢查只擋得住
瀏覽器的 DNS rebinding，擋不住同一台主機上的其他程序，所以 secret 不再是選填。修改後按「全部重新啟動」。

## 6. Host header 檢查（防 DNS rebinding）

backend 與 Bridge 都只接受預期的 `Host`，其他一律回 `400 Invalid host header`，
避免惡意網頁把自己的網域解析到 `127.0.0.1` 後冒充同源呼叫 loopback 服務。

| 服務／部署 | 接受的 Host |
| --- | --- |
| Bridge | `127.0.0.1`、`localhost` |
| backend，`APP_HOST` 為 loopback（直接執行） | `127.0.0.1`、`localhost`、`[::1]`、`APP_HOST`、`API_EXPOSURE_HOST` |
| backend，Tailscale Serve 或容器（有 `API_EXPOSURE_HOST`） | `127.0.0.1`、`localhost`、`[::1]`、`API_EXPOSURE_HOST` |
| backend，非 loopback 直接綁定且未設 `API_EXPOSURE_HOST` | 不檢查（此模式強制 32 字元以上 Bearer Token） |

連接埠不影響比對。Tailscale Serve 不論轉送 `<MAGICDNS_HOST>` 或 `127.0.0.1` 都在
清單內；容器模式 host 端 `curl http://127.0.0.1:8787/health` 也照常可用。若改用
其他名稱（例如 LAN 名稱或 `100.x` IP）連線，請把它設成 `API_EXPOSURE_HOST`。

升級注意：手動執行 `tailscale serve`、但 `server/.env`（或容器模式根目錄 `.env`）沒有設定
`API_EXPOSURE_HOST` 的部署，升級後 App 會收到 400；補上 MagicDNS 名稱即可。
`API_EXPOSURE_HOST` 只填主機名稱，不要加 port、`*` 或結尾的 `.`。

## 7. Android App 建置與安裝

需求：JDK 17、Android SDK 35，Android 8.0（API 26）以上。

```powershell
cd android-app
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Debug APK 只用於開發：它是 `debuggable`，且由每台開發機各自產生的 debug key 簽章，
換電腦後建出的 APK 無法覆蓋安裝。日常使用請安裝下方的 release APK。

### Release APK 與 GitHub Release

`.github/workflows/release.yml` 在推送 `vMAJOR.MINOR.PATCH` tag 時執行。tag 必須等於
`android-app/app/build.gradle.kts` 的 `appVersionName`（`versionCode` 由它推導為
`MMmmpp`），否則 workflow 失敗。

1. 修改 `appVersionName`，合併到 `main`。
2. `git tag v0.2.6 && git push origin v0.2.6`。
3. 有簽章 secrets 時，workflow 建置、以 `apksigner` 驗證、確認不是 debuggable，然後建立
   GitHub Release（附 APK 與 `.sha256`，release notes 由合併的 PR 自動產生）。
   缺少任何一個 secret 時，workflow 會顯示「Release signing skipped」警告，只上傳未簽章
   APK 作為 workflow artifact，不建立 GitHub Release。

Repository secrets（Settings → Secrets and variables → Actions），由 owner 自行建立；
**不要提交 keystore 或密碼**：

| Secret | 內容 |
| --- | --- |
| `ANDROID_RELEASE_KEYSTORE_BASE64` | release keystore 檔案的 base64 |
| `ANDROID_RELEASE_KEYSTORE_PASSWORD` | keystore 密碼 |
| `ANDROID_RELEASE_KEY_ALIAS` | key alias |
| `ANDROID_RELEASE_KEY_PASSWORD` | key 密碼 |

建立 keystore（只做一次，檔案與密碼放在密碼管理器並離線備份；遺失後所有已安裝的 App
都無法再升級）：

```powershell
keytool -genkeypair -v -keystore liutl-release.jks -alias liutl -keyalg RSA -keysize 4096 -validity 10000
[Convert]::ToBase64String([IO.File]::ReadAllBytes("liutl-release.jks")) | Set-Clipboard
# 或 macOS/Linux：base64 -i liutl-release.jks | pbcopy
gh secret set ANDROID_RELEASE_KEYSTORE_BASE64   # 貼上 base64
gh secret set ANDROID_RELEASE_KEYSTORE_PASSWORD
gh secret set ANDROID_RELEASE_KEY_ALIAS         # 例如 liutl
gh secret set ANDROID_RELEASE_KEY_PASSWORD
```

從 debug APK 換到 release APK 時簽章不同，必須先解除安裝一次（會清除 App 內的快取、
書籤與已下載模型）。若要避免這一次，可改用目前手機上那個 debug APK 所用的
`~/.android/debug.keystore` 當作 release keystore（密碼與 key 密碼都是 `android`，alias
`androiddebugkey`），但它是公開已知的預設密碼，安全性較低。

本機建置已簽章 APK：設定 `LIUTL_RELEASE_KEYSTORE_FILE`、`LIUTL_RELEASE_KEYSTORE_PASSWORD`、
`LIUTL_RELEASE_KEY_ALIAS`、`LIUTL_RELEASE_KEY_PASSWORD` 環境變數後執行
`.\gradlew.bat assembleRelease`；未設定時輸出 `app-release-unsigned.apk`。

伺服器 Token 與直連 API 金鑰都以 Android Keystore 的 AES-GCM 金鑰加密後才寫入 DataStore；
舊版的明文 `api_token`／`direct_api_key` 會在第一次讀取設定時自動加密並刪除。若 App 資料被
還原到另一台裝置，金鑰不在，這兩個值會讀成空白，需要重新輸入。

App 沒有預設伺服器 URL。首次使用：

1. 開啟手機 Tailscale 並確認翻譯主機在線。
2. 長按「文/A」，填入 `https://<your-host>.ts.net/` 與伺服器相同的 `API_BEARER_TOKEN`。
3. 重新整理模型清單，再執行一段實際翻譯。

雲端 Provider 金鑰仍由 App 一次上傳給翻譯伺服器加密保存；App 不持有
`LM_STUDIO_API_KEY` 或 `CREDENTIAL_ENCRYPTION_KEY`。

## 8. 驗證矩陣

| 測試位置 | MagicDNS HTTPS `443` | backend `8787` | LM Studio `1234` |
| --- | --- | --- | --- |
| 手機、Tailscale 開啟 | 可達 | 不直達 | 不直達 |
| 手機、Tailscale 關閉 | 不可達 | 不可達 | 不可達 |
| 翻譯主機本機 | 可達 | `127.0.0.1` 可達 | `127.0.0.1` 可達 |
| 其他 LAN 裝置 | 不可達 | 不可達 | 原則上不可達 |
| 公開網際網路 | 不可達 | 不可達 | 不可達 |

主機檢查：

```powershell
curl.exe http://127.0.0.1:8787/health
curl.exe https://<your-host>.ts.net/health
& "$env:ProgramFiles\Tailscale\tailscale.exe" serve status --json
Get-NetTCPConnection -State Listen | Where-Object LocalPort -in 8787,1234,8765
```

手機端確認 `/v1/models`、實際翻譯、取消、快取與錯誤恢復。

## 9. 連線診斷

App 顯示逾時或找不到主機時，依序檢查：

1. 手機 Tailscale 顯示 Connected，且可看到翻譯主機。
2. App URL 是完整 `https://<MAGICDNS_HOST>/`，不是 `100.x` IP 或 `:8787`。
3. 翻譯主機執行 `tailscale status --json`，`BackendState` 為 `Running`、
   `Self.Online` 為 `true`。
4. `tailscale serve status --json` 內含 `http://127.0.0.1:8787`。
5. `curl http://127.0.0.1:8787/health` 成功後，再測 MagicDNS HTTPS URL。
6. policy grant 允許來源使用者到翻譯主機 `tcp:443`。
7. App 收到 `400 Invalid host header`：App URL 的主機名稱必須等於 `API_EXPOSURE_HOST`（見第 6 節）。

## 10. 舊 VPN 退役

完成手機行動網路端到端驗收後：

1. 移除手機舊 VPN profile。
2. 關閉路由器原有的 UDP port forwarding。
3. 停止並移除舊 gateway 服務。
4. 移除舊 DDNS 憑證代理及相關環境變數。
5. 從外部網路重新確認 `8787/TCP`、`1234/TCP` 均未公開。

退役後的回復路徑是暫停 Tailscale Serve、以 loopback 驗證上一版 backend 與資料庫，
再修復 tailnet／MagicDNS／grant 後恢復遠端入口；不重新開放路由器 inbound port。
伺服器資料庫與 API 契約在遷移中沒有改變。
