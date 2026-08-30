# PiVPN、Windows 與 macOS 部署

## 位址與連接埠規劃

先替以下 placeholder 填入實際值；App 僅使用 TLS 反向代理的 HTTPS URL。

| 名稱 | 範例／用途 |
| --- | --- |
| `<WG_ENDPOINT>` | 固定為 `luis1218.duckdns.org:51820`，WireGuard UDP peer endpoint |
| `<WG_SUBNET>` | PiVPN 配發給 peers 的網段；目前環境為 `10.119.214.0/24` |
| `<HOME_LAN_CIDR>` | 翻譯主機所在私有 LAN，例如 `192.168.1.0/24` |
| `<TRANSLATION_SERVER_PRIVATE_IP>` | Windows／Mac 的固定 LAN IP，或其 WireGuard peer IP |
| `<TRANSLATION_API_HOST>` | TLS 憑證涵蓋的翻譯 API hostname 或 IP |
| `<PIVPN_SOURCE>` | API 主機實際看到的來源：`<WG_SUBNET>` 或啟用 NAT 後的 PiVPN LAN IP |
| `<DOCKER_DESKTOP_SOURCE>` | LM Studio 實際看到的 Docker Desktop bridge／VM 來源 IP 或網段 |
| `<API_PORT>` | loopback backend 預設 `8787/TCP`，Compose 轉送到容器內 `8000/TCP` |
| `<LM_STUDIO_PORT>` | 預設 `1234/TCP`，僅 host／容器內部可達 |

推薦拓撲是 PiVPN 作為 VPN gateway，TLS 反向代理對手機提供 HTTPS，並只將流量轉送到 host loopback backend。App API URL 設成：

```text
https://<TRANSLATION_API_HOST>/
```

舊版的明文 VPN URL 會停止使用並回到 HTTPS 設定提示。遷移到其他 Windows／Mac 或更換 VPN 位址時，更新 TLS 憑證涵蓋的 API hostname 或 IP；不要把 WireGuard peer endpoint 當成 API URL。

WireGuard endpoint 只負責 UDP tunnel，不參與翻譯 API URL；後端 `8787/TCP` 保持 loopback-only，手機只連線到 TLS 反向代理。

## 1. PiVPN / WireGuard

先確認 `/etc/pivpn/wireguard/setupVars.conf` 的 endpoint 來源值；至少應對應：

```ini
pivpnHOST=luis1218.duckdns.org
pivpnPORT=51820
pivpnPROTO=udp
```

這些值影響之後產生的 profiles；既有手機 profile 仍需更新其中的 `Endpoint` 再重新匯入。若要讓後續 profiles 預設使用 split tunnel，也可依實際私有網段設定同檔案的 `ALLOWED_IPS`。

以 PiVPN 產生設定，不要自行複製其他手機的私鑰：

```bash
pivpn add
pivpn -qr
pivpn -c
```

產生的手機設定應包含以下語意；實際金鑰、IP 與 DNS 以 PiVPN 輸出為準：

```ini
[Interface]
PrivateKey = <PHONE_PRIVATE_KEY>
Address = <PHONE_WG_IP>/32
DNS = <VPN_DNS_IP>

[Peer]
PublicKey = <PIVPN_PUBLIC_KEY>
PresharedKey = <PRESHARED_KEY>
Endpoint = luis1218.duckdns.org:51820
AllowedIPs = <WG_SUBNET>, <HOME_LAN_CIDR>
PersistentKeepalive = 25
```

注意事項：

- `Endpoint` 不加 `dns:` 前綴；WireGuard 本身接受 hostname。
- split tunnel 只需包含 `<WG_SUBNET>` 與翻譯主機所在的 `<HOME_LAN_CIDR>`（也可只放主機 `/32`）。小說網站流量可維持原本連線。
- 若刻意使用 full tunnel，`AllowedIPs` 才設 `0.0.0.0/0, ::/0`，並另行驗證 PiVPN 的 IPv6 與 DNS leak 配置。
- 確認 PiVPN 已允許 IP forwarding，且 LAN routing／NAT 能讓 WireGuard client 到達 `<TRANSLATION_SERVER_PRIVATE_IP>`。
- 家用路由器只轉送 `51820/UDP` 至 PiVPN。不要建立 `8000/TCP`、`8787/TCP` 或 `1234/TCP` 的 WAN port forwarding。

PiVPN 目前的 client、QR code、split tunnel 與 endpoint 更新命令可交叉查閱[官方 WireGuard 文件](https://docs.pivpn.io/wireguard/)；遇到 routing 問題先執行 `pivpn debug`，分享輸出前再次遮蔽所有 key 與位址。

若 API 主機收不到請求，先在主機記錄來源 IP。PiVPN routed 配置通常看到 `<WG_SUBNET>`；masquerade 配置可能只看到 PiVPN 的 LAN IP。用觀察到的值填入 `<PIVPN_SOURCE>`，再設防火牆，不要直接開放整個 LAN。

## 2. LM Studio

1. 下載並載入 `qwen3.5-9b`（LM Studio 中的實際 model identifier 可能含 publisher／量化後綴，應填入伺服器設定）。
2. API 直接在同一 host 執行時，讓 LM Studio 保持預設 loopback bind，使用 `http://127.0.0.1:1234/v1`：

   ```bash
   lms server start --port 1234
   ```

3. API 在 Docker Desktop 容器內時，使用 `http://host.docker.internal:1234/v1`。容器無法連到 host 的 loopback listener，因此需在 LM Studio 開啟 **Serve on Local Network**，或執行：

   ```bash
   lms server start --port 1234 --bind 0.0.0.0
   ```

   非 loopback bind 會擴大可達範圍；同時啟用 LM Studio **Require Authentication**，把同一 token 填入 `server/.env` 的 `LM_STUDIO_API_KEY`，並用主機防火牆只允許 Docker Desktop 來源。App 不持有這個 token。

4. 不需要 CORS 或 LM Studio 的 MCP／tool 功能，維持關閉。
5. 在主機驗證 OpenAI-compatible 模型列表（啟用驗證時加 bearer header）：

   ```bash
   curl http://127.0.0.1:1234/v1/models
   ```

請不要把 `1234` 發佈到路由器，也不要把它設成 App 的 URL。LM Studio 的預設 port、network bind 與驗證設定可交叉查閱[官方 API quickstart](https://lmstudio.ai/docs/developer/rest/quickstart)及[官方 Serve on Local Network 文件](https://lmstudio.ai/docs/developer/core/server/serve-on-network)。

## 3. Windows 啟動

### Docker Desktop（建議一致性較高）

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
if (!(Test-Path server\.env)) { Copy-Item server\.env.example server\.env }
# 編輯 .env：API_EXPOSURE_HOST=<TRANSLATION_API_HOST>
# 編輯 server\.env：設定至少 32 字元的 API_BEARER_TOKEN；使用 Gemini／OpenAI／xAI
# 時，另產生並設定 CREDENTIAL_ENCRYPTION_KEY
docker compose config --quiet
docker compose up -d --build
docker compose ps
curl.exe http://127.0.0.1:8787/health
curl.exe http://127.0.0.1:8787/ready
```

### 直接執行（方便 LM Studio 保持 loopback-only）

```powershell
cd server
py -3.12 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -e .
if (!(Test-Path .env)) { Copy-Item .env.example .env }
# 編輯 server/.env：LM_STUDIO_BASE_URL 與 APP_HOST 保持 127.0.0.1、
# 設定至少 32 字元的 token；使用
# 雲端 API 時另設定 CREDENTIAL_ENCRYPTION_KEY
python -m app
```

要使用 ChatGPT Web Provider，direct-host 模式另安裝 browser bridge 並先完成一次登入：

```powershell
python -m pip install -e ".[chatgpt-web]"
python -m playwright install chromium
python -m app.chatgpt_web_bridge login
# 保持此程序運作；它固定監聽 127.0.0.1
python -m app.chatgpt_web_bridge serve
```

登入 profile 預設在 `%LOCALAPPDATA%\NovelTranslator\chatgpt-web-profile`，位於 repository 外。不要將 profile、cookie 或登入資料複製到專案。後端 `server/.env` 的 `CHATGPT_WEB_BRIDGE_URL` 保持 `http://127.0.0.1:8765`。

若 Google OAuth 顯示不受支援瀏覽器訊息，先以一般 Chrome 開啟相同 profile 完成登入，關閉 Chrome 視窗後再執行 `serve`：

```powershell
$profile = "$env:LOCALAPPDATA\NovelTranslator\chatgpt-web-profile"
& "$env:ProgramFiles\Google\Chrome\Application\chrome.exe" "--user-data-dir=$profile" --new-window "https://chatgpt.com/"
```

也可從專案根目錄直接執行 `快速啟動伺服器.bat`。啟動器與 `python -m app` 都會讀取 `server/.env`，列出 backend bind 與 TLS 部署提醒；設定為非 loopback 時，缺少至少 32 字元的 token 會在 Uvicorn 啟動前停止。

直接執行的安全預設是 `127.0.0.1:8787`；VPN 手機要連線時，維持此 backend bind，並以 TLS 反向代理提供 HTTPS。反向代理必須驗證 API 憑證名稱、僅將流量轉送至 loopback，且外部存取一律設定至少 32 字元的 bearer token。

Windows 防火牆應只允許 TLS 反向代理 listener 的 VPN 來源；不要為 backend `8787` 建立 inbound allow rule。範例（以系統管理員 PowerShell 執行，先替換 placeholder）：

```powershell
New-NetFirewallRule `
  -DisplayName "翻譯劉覽器 TLS proxy from PiVPN" `
  -Direction Inbound -Action Allow -Protocol TCP `
  -LocalPort 443 -RemoteAddress <PIVPN_SOURCE>

# 只有 Docker 模式需要；先從連線／log 確認實際 Docker Desktop source
New-NetFirewallRule `
  -DisplayName "LM Studio from Docker Desktop only" `
  -Direction Inbound -Action Allow -Protocol TCP `
  -LocalPort 1234 -RemoteAddress <DOCKER_DESKTOP_SOURCE>
```

這些 allow rules 必須搭配 Windows 預設 inbound block；不要再建立 `8787` 或 `1234` 的 broad allow。應一併檢查 Docker Desktop、Python、TLS proxy 與 LM Studio 既有 rules。不要直接貼上未替換的 `<PIVPN_SOURCE>` 或 `<DOCKER_DESKTOP_SOURCE>`。

## 4. macOS 啟動／遷移

1. 安裝 LM Studio 與 Docker Desktop（或 Python runtime）。
2. 把 `server/.env` 與伺服器資料目錄從舊主機複製到加密儲存空間；不要搬 `.venv`、container layer 或 Windows 路徑。
3. 更新 TLS 憑證涵蓋的 `<TRANSLATION_API_HOST>`，並在 App 內改 HTTPS API URL。
4. 以相同 Compose 指令啟動：

   ```bash
   [ -f .env ] || cp .env.example .env
   [ -f server/.env ] || cp server/.env.example server/.env
   # 編輯 .env：API_EXPOSURE_HOST=<TRANSLATION_API_HOST>
   # 編輯 server/.env：設定至少 32 字元的 API_BEARER_TOKEN；使用 Gemini／OpenAI／xAI
   # 時，另產生並設定 CREDENTIAL_ENCRYPTION_KEY
   docker compose config --quiet
   docker compose up -d --build
   docker compose ps
   curl http://127.0.0.1:8787/health
   curl http://127.0.0.1:8787/ready
   ```

   不使用 Docker 時可直接執行：

   ```bash
   cd server
   python3 -m venv .venv
   source .venv/bin/activate
   python -m pip install -e .
   [ -f .env ] || cp .env.example .env
   # 編輯 server/.env：LM_STUDIO_BASE_URL 與 APP_HOST 保持 127.0.0.1、
   # 設定至少 32 字元的 token；使用
   # 雲端 API 時另設定 CREDENTIAL_ENCRYPTION_KEY
   python -m app
   ```

5. 在「系統設定 → 網路 → 防火牆」只允許 TLS proxy 所需的 incoming connection。需要精確來源限制時，再用 `pf` 或上游 VLAN/firewall 僅允許 `<PIVPN_SOURCE>` 到 `443/TCP`，並阻擋其他來源到 `8787/TCP` 與 `1234/TCP`。
6. 由 VPN 手機測試成功後，再由 VPN 外的行動網路確認 `8000/TCP`、`8787/TCP` 與 `1234/TCP` 均不可達；外部只應可到達有有效憑證的 HTTPS proxy listener。

## 5. Android App 建置與安裝

需求：JDK 17、Android SDK 35，執行裝置為 Android 8.0（API 26）以上。Windows：

```powershell
cd android-app
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

macOS：

```bash
cd android-app
./gradlew testDebugUnitTest
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

也可直接用 Android Studio（使用 JDK 17）開啟 `android-app/` 後執行。安裝完成後先匯入 PiVPN peer 並建立 WireGuard handshake，再設定翻譯 API 的 HTTPS URL 與 `API_BEARER_TOKEN`；雲端服務商金鑰從 App 翻譯設定上傳至伺服器，不要把 `LM_STUDIO_API_KEY` 或 `CREDENTIAL_ENCRYPTION_KEY` 填到 App。

## 6. Compose 設計重點

根目錄 `docker-compose.yml` 只容器化翻譯 API；LM Studio 保持 host native，以便 Windows／macOS 使用各自的 GPU runtime。設定原則：

- Compose 會把容器內的 `LM_STUDIO_BASE_URL` 覆寫成 `http://host.docker.internal:1234/v1`；`server/.env` 的 loopback 預設保留給 host 直接執行。
- 預設模型 `qwen3.5-9b`
- 更新翻譯提示時遞增 `PROMPT_VERSION`，避免舊提示的快取誤命中。
- API 一律只對 host loopback 發佈 `8787/TCP`，並轉送到容器內 `8000/TCP`。VPN 手機要連線時，使用 TLS 反向代理的 HTTPS listener；在根目錄 `.env` 將 `API_EXPOSURE_HOST` 設為該 proxy host，使 server 強制要求 bearer token，且不得建立 backend WAN port forwarding。
- 快取掛載到 host 的 `server/data/`，SQLite 是 `server/data/translations.db`，容器重建不會遺失。
- `.env` 不進 Git；只提交不含 token、Fernet key 或服務商金鑰的 `.env.example`。

根目錄 `.env.example` 的安全預設是 `API_EXPOSURE_HOST=127.0.0.1`。啟用 TLS proxy 時改成其 hostname 或 IP；host backend port 可用 `API_PUBLISH_PORT` 調整。App URL 使用 proxy 的 HTTPS port，不使用 backend port。

以 `docker compose config --quiet` 驗證設定，避免把展開後的 token 印在終端輸出；問題回報也不要貼 `.env`。

## 7. 網路驗證矩陣

| 測試位置 | `51820/UDP` | `8000/8787 TCP` | `1234/TCP` |
| --- | --- | --- | --- |
| 公網、VPN 關閉 | 可送達 PiVPN | 阻擋／逾時 | 阻擋／逾時 |
| 手機、VPN 開啟 | tunnel 已建立 | 只可達 TLS proxy HTTPS port；backend 不直達 | 不需且不應直達 |
| 翻譯主機本機 | 不適用 | 可達實際使用的 API port | 可達 |
| 其他 LAN 裝置 | 不適用 | 原則上阻擋 | 阻擋 |

`/health` 只表示 API process 存活；`/ready` 會檢查 SQLite 與 LM Studio model 列表。實際翻譯測試仍是最後的整合驗證。

## 8. 連線逾時診斷

若 App 顯示連線逾時，代表 HTTPS 連線尚未抵達 TLS proxy，與 LLM 推論時間無關。依序檢查：

1. App URL 必須是 `https://<TRANSLATION_API_HOST>/`，不是 WireGuard peer endpoint，也不是 backend `:8787`。
2. 翻譯主機執行 `Get-NetTCPConnection -State Listen -LocalPort 8787`（macOS 使用 `lsof -nP -iTCP:8787 -sTCP:LISTEN`）；backend 應只監聽 `127.0.0.1`。另確認 TLS proxy listener 正在提供有效憑證。
3. 先在翻譯主機呼叫 `http://127.0.0.1:8787/health`，再由 VPN 手機呼叫 `https://<TRANSLATION_API_HOST>/health`。
4. 若 backend 成功、手機逾時，確認手機 peer 的 `AllowedIPs` 涵蓋 proxy 位址，並檢查 PiVPN forwarding、TLS proxy 與主機防火牆的 VPN 來源範圍。
5. 若啟動器顯示 `APP_HOST ... is not assigned to this computer`，將 backend 恢復為 loopback，並修正 TLS proxy 的上游設定。
