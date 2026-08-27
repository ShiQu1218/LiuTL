# PiVPN、Windows 與 macOS 部署

## 位址與連接埠規劃

先替以下 placeholder 填入實際值；請勿把公開 DNS 名稱填入 API URL。

| 名稱 | 範例／用途 |
| --- | --- |
| `<WG_ENDPOINT>` | 固定為 `luis1218.duckdns.org:51820`，WireGuard UDP peer endpoint |
| `<WG_SUBNET>` | PiVPN 配發給 peers 的網段；目前環境為 `10.119.214.0/24` |
| `<HOME_LAN_CIDR>` | 翻譯主機所在私有 LAN，例如 `192.168.1.0/24` |
| `<TRANSLATION_SERVER_PRIVATE_IP>` | Windows／Mac 的固定 LAN IP，或其 WireGuard peer IP |
| `<PIVPN_SOURCE>` | API 主機實際看到的來源：`<WG_SUBNET>` 或啟用 NAT 後的 PiVPN LAN IP |
| `<DOCKER_DESKTOP_SOURCE>` | LM Studio 實際看到的 Docker Desktop bridge／VM 來源 IP 或網段 |
| `<API_PORT>` | App／host 預設 `8787/TCP`，Compose 轉送到容器內 `8000/TCP` |
| `<LM_STUDIO_PORT>` | 預設 `1234/TCP`，僅 host／容器內部可達 |

推薦拓撲是 PiVPN 作為 VPN gateway，Windows 或 Mac 翻譯主機使用固定的 LAN IP。App API URL 設成：

```text
http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/
```

目前固定環境的 App 預填已驗證的 Windows WireGuard 位址 `http://10.119.214.6:8787/`，舊版未標記的 `http://10.6.0.1:8787/` 會遷移到此位址。使用者由新版明確儲存合法 URL 後會留下設定標記，即使刻意改回 gateway 位址也不會再次遷移。遷移到其他 Windows／Mac 或更換 VPN 位址時，必須在 App 設定改填新的翻譯主機私有 IP。只有 API 確實部署在 PiVPN gateway 或該位址已有受限反向代理時，API URL 才會是 gateway 位址。

目前已驗證拓撲為：手機 `10.119.214.4` → Windows 翻譯主機 `10.119.214.6:8787`。DuckDNS `luis1218.duckdns.org:51820` 只負責 WireGuard UDP endpoint，不參與翻譯 API URL。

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
# 編輯 .env：API_PUBLISH_ADDRESS=<TRANSLATION_SERVER_PRIVATE_IP>
# 編輯 server\.env：設定長隨機 API_BEARER_TOKEN；使用 Gemini／OpenAI／xAI
# 時，另產生並設定 CREDENTIAL_ENCRYPTION_KEY
docker compose config --quiet
docker compose up -d --build
docker compose ps
curl.exe http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/health
curl.exe http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/ready
```

### 直接執行（方便 LM Studio 保持 loopback-only）

```powershell
cd server
py -3.12 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -e .
if (!(Test-Path .env)) { Copy-Item .env.example .env }
# 編輯 server/.env：LM_STUDIO_BASE_URL 保持 127.0.0.1、APP_HOST 設為
# <TRANSLATION_SERVER_PRIVATE_IP>、確認 APP_PORT=8787，並設定 token；使用
# 雲端 API 時另設定 CREDENTIAL_ENCRYPTION_KEY
python -m app
```

也可從專案根目錄直接執行 `快速啟動伺服器.bat`。啟動器與 `python -m app` 都會讀取 `server/.env`，列出 `Translation API bind` 與 `App API URL`；不再固定顯示 loopback。`APP_HOST` 是 loopback 時會警告 VPN 手機不可達，設定為目前主機未持有的 IP 時則在啟動 Uvicorn 前停止並提示重新連線 VPN 或更新 `.env`。

直接執行的安全預設是 `127.0.0.1:8787`；VPN 手機要連線時，必須明確把 `APP_HOST` 改為可被 PiVPN 路由到的私有介面，並先設定 token 與 Windows 防火牆來源限制。目前固定環境使用 `APP_HOST=10.119.214.6`、`APP_PORT=8787`；移植時應改成新主機實際持有的位址。若自行改 port，App URL 與防火牆規則也要同步修改。

Windows 防火牆範例（以系統管理員 PowerShell 執行，先替換 placeholder）：

```powershell
New-NetFirewallRule `
  -DisplayName "宇城翻譯 API from PiVPN" `
  -Direction Inbound -Action Allow -Protocol TCP `
  -LocalPort 8787 -RemoteAddress <PIVPN_SOURCE>

# 只有 Docker 模式需要；先從連線／log 確認實際 Docker Desktop source
New-NetFirewallRule `
  -DisplayName "LM Studio from Docker Desktop only" `
  -Direction Inbound -Action Allow -Protocol TCP `
  -LocalPort 1234 -RemoteAddress <DOCKER_DESKTOP_SOURCE>
```

目前固定環境可再縮限介面、來源與目的位址：

```powershell
New-NetFirewallRule `
  -DisplayName "宇城翻譯 API (WireGuard)" `
  -Direction Inbound -Action Allow -Protocol TCP `
  -InterfaceAlias "pivpn" -Profile Public `
  -LocalAddress 10.119.214.6 -LocalPort 8787 `
  -RemoteAddress 10.119.214.4
```

這些 allow rules 必須搭配 Windows 預設 inbound block；不要再建立 `1234` 的 broad allow。應一併檢查 Docker Desktop、Python 與 LM Studio 既有 rules。不要直接貼上未替換的 `<PIVPN_SOURCE>` 或 `<DOCKER_DESKTOP_SOURCE>`；若不確定 Docker source，改採 host 直接執行 API，讓 LM Studio 維持 loopback-only。

## 4. macOS 啟動／遷移

1. 安裝 LM Studio 與 Docker Desktop（或 Python runtime）。
2. 把 `server/.env` 與伺服器資料目錄從舊主機複製到加密儲存空間；不要搬 `.venv`、container layer 或 Windows 路徑。
3. 更新 `<TRANSLATION_SERVER_PRIVATE_IP>` 的 DHCP reservation，或在 App 內改 API URL。
4. 以相同 Compose 指令啟動：

   ```bash
   [ -f .env ] || cp .env.example .env
   [ -f server/.env ] || cp server/.env.example server/.env
   # 編輯 .env：API_PUBLISH_ADDRESS=<TRANSLATION_SERVER_PRIVATE_IP>
   # 編輯 server/.env：設定長隨機 API_BEARER_TOKEN；使用 Gemini／OpenAI／xAI
   # 時，另產生並設定 CREDENTIAL_ENCRYPTION_KEY
   docker compose config --quiet
   docker compose up -d --build
   docker compose ps
   curl http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/health
   curl http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/ready
   ```

   不使用 Docker 時可直接執行：

   ```bash
   cd server
   python3 -m venv .venv
   source .venv/bin/activate
   python -m pip install -e .
   [ -f .env ] || cp .env.example .env
   # 編輯 server/.env：LM_STUDIO_BASE_URL 保持 127.0.0.1、APP_HOST 設為
   # <TRANSLATION_SERVER_PRIVATE_IP>、確認 APP_PORT=8787，並設定 token；使用
   # 雲端 API 時另設定 CREDENTIAL_ENCRYPTION_KEY
   python -m app
   ```

5. 在「系統設定 → 網路 → 防火牆」只允許所需程式的 incoming connection。需要精確來源限制時，再用 `pf` 或上游 VLAN/firewall 僅允許 `<PIVPN_SOURCE>` 到 `8787/TCP`，並阻擋其他來源到 `8787/TCP` 與 `1234/TCP`。
6. 由 VPN 手機測試成功後，再由 VPN 外的行動網路確認 `8000/TCP`、`8787/TCP` 與 `1234/TCP` 均不可達。例如在外部 Windows 主機執行 `Test-NetConnection luis1218.duckdns.org -Port 8787` 與 `-Port 1234`，`TcpTestSucceeded` 必須為 `False`；`8000` 是容器內 port，仍一併確認未被額外發佈或轉送。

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

也可直接用 Android Studio（使用 JDK 17）開啟 `android-app/` 後執行。安裝完成後先匯入 PiVPN peer 並建立 WireGuard handshake，再設定翻譯 API 私有 URL 與 `API_BEARER_TOKEN`；雲端服務商金鑰從 App 翻譯設定上傳至伺服器，不要把 `LM_STUDIO_API_KEY` 或 `CREDENTIAL_ENCRYPTION_KEY` 填到 App。

## 6. Compose 設計重點

根目錄 `docker-compose.yml` 只容器化翻譯 API；LM Studio 保持 host native，以便 Windows／macOS 使用各自的 GPU runtime。設定原則：

- Compose 會把容器內的 `LM_STUDIO_BASE_URL` 覆寫成 `http://host.docker.internal:1234/v1`；`server/.env` 的 loopback 預設保留給 host 直接執行。
- 預設模型 `qwen3.5-9b`
- 更新翻譯提示時遞增 `PROMPT_VERSION`，避免舊提示的快取誤命中。
- API 預設只對 host loopback 發佈 `8787/TCP`，並轉送到容器內 `8000/TCP`。VPN 手機要連線時，必須在根目錄 `.env` 明確設定 `API_PUBLISH_ADDRESS=<TRANSLATION_SERVER_PRIVATE_IP>`；同時設定 API token、host firewall，且不得建立 WAN port forwarding。
- 快取掛載到 host 的 `server/data/`，SQLite 是 `server/data/translations.db`，容器重建不會遺失。
- `.env` 不進 Git；只提交不含 token、Fernet key 或服務商金鑰的 `.env.example`。

根目錄 `.env.example` 的安全預設是 `API_PUBLISH_ADDRESS=127.0.0.1`。完成 token 與防火牆設定後，再改成翻譯主機的特定私有位址；host port 可用 `API_PUBLISH_PORT` 調整。App URL、防火牆與驗收命令需同步採用相同 port。

以 `docker compose config --quiet` 驗證設定，避免把展開後的 token 印在終端輸出；問題回報也不要貼 `.env`。

## 7. 網路驗證矩陣

| 測試位置 | `51820/UDP` | `8000/8787 TCP` | `1234/TCP` |
| --- | --- | --- | --- |
| 公網、VPN 關閉 | 可送達 PiVPN | 阻擋／逾時 | 阻擋／逾時 |
| 手機、VPN 開啟 | tunnel 已建立 | 只可達實際使用的私有 API port | 不需且不應直達 |
| 翻譯主機本機 | 不適用 | 可達實際使用的 API port | 可達 |
| 其他 LAN 裝置 | 不適用 | 原則上阻擋 | 阻擋 |

`/health` 只表示 API process 存活；`/ready` 會檢查 SQLite 與 LM Studio model 列表。實際翻譯測試仍是最後的整合驗證。

## 8. 連線逾時診斷

若 App 顯示 `failed to connect to /<API_IP> (port 8787) ... after 15000ms`，代表 TCP 連線尚未抵達翻譯 API，與 LLM 推論時間無關。依序檢查：

1. 錯誤中的 `<API_IP>` 必須是 `<TRANSLATION_SERVER_PRIVATE_IP>`，不是 DuckDNS endpoint，也不應在未部署 API 的 PiVPN gateway 上。
2. 翻譯主機執行 `Get-NetTCPConnection -State Listen -LocalPort 8787`（macOS 使用 `lsof -nP -iTCP:8787 -sTCP:LISTEN`）；listener 不可只有 `127.0.0.1`。
3. 先在翻譯主機呼叫 `http://<TRANSLATION_SERVER_PRIVATE_IP>:8787/health`，再由 VPN 手機瀏覽器呼叫同一 URL。
4. 若主機成功、手機逾時，確認手機 peer 的 `AllowedIPs` 涵蓋 API 位址，並檢查 PiVPN forwarding 與主機防火牆的 VPN 來源範圍。
5. 若啟動器顯示 `APP_HOST ... is not assigned to this computer`，先恢復該 WireGuard／LAN 介面，或把 `server/.env` 更新成目前實際指派的私有 IP。
