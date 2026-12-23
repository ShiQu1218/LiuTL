# 快取、備份與維運

## 快取層級

| 層級 | 用途 | 清除後影響 |
| --- | --- | --- |
| Android Room | 章節重開時立即套用，離線仍可顯示已翻譯內容 | 下一次需詢問伺服器；App 設定應保留 |
| 伺服器持久化快取 | 跨手機與 App 重裝重用 LLM 結果 | 下一次 cache miss 會重新呼叫 LLM |

Android 系統備份已停用，避免章節快取與 API token 進入一般 cloud backup；本機 Room 不提供匯出／還原。跨手機重裝後由 server cache 重新取得即可。

Compose 的伺服器資料目錄是 `server/data/`，DB 為 `server/data/translations.db`。直接執行時則以 `server/.env` 的 `SQLITE_PATH` 為準；若改過路徑，以下命令也要同步修改。

## 備份伺服器快取

為避免複製到 SQLite 寫入中的不一致狀態，先停止 API；LM Studio 可保持啟動。

### Docker / Windows PowerShell

```powershell
docker compose stop translator-server
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
Compress-Archive -Path server\data -DestinationPath "translator-cache-$stamp.zip"
docker compose start translator-server
curl.exe http://127.0.0.1:8787/health
curl.exe http://127.0.0.1:8787/ready
curl.exe https://<MAGICDNS_HOST>/health
```

### Docker / macOS

```bash
docker compose stop translator-server
stamp="$(date +%Y%m%d-%H%M%S)"
tar -C server -czf "translator-cache-$stamp.tar.gz" data
docker compose start translator-server
curl http://127.0.0.1:8787/health
curl http://127.0.0.1:8787/ready
curl https://<MAGICDNS_HOST>/health
```

備份檔可能含來源文字、譯文與閱讀紀錄。建議：

- 存在 FileVault／BitLocker 等加密磁碟。
- 僅讓翻譯服務帳號與備份帳號讀取。
- 設定保留週期並安全刪除過期備份。
- 不要把 `.env`、token 或 Tailscale node state 放進同一個一般備份檔。

## 還原伺服器快取

1. `docker compose stop translator-server`（直接執行者則停止 API process）。
2. 把現有 `server/data/` 先更名保留，不直接覆寫。
3. 解壓備份至原資料目錄，確認擁有者／權限可讓服務讀寫。
4. 服務保持停止，先執行完整性檢查；結果必須只有 `ok` 才繼續：

   ```bash
   docker compose run --rm --no-deps translator-server python -c "import os,sqlite3,sys; p=os.environ['SQLITE_PATH']; c=sqlite3.connect(f'file:{p}?mode=ro',uri=True); r=c.execute('PRAGMA quick_check').fetchall(); print(r); sys.exit(0 if r == [('ok',)] else 1)"
   ```

   直接執行模式把 `p` 換成實際 `SQLITE_PATH`，在同一虛擬環境執行。若檢查失敗，保持服務停止並換回已知正常的備份。
5. 啟動 API，先以 `127.0.0.1:8787` 檢查 `/health`、`/ready` 與伺服器 log，再由 tailnet 裝置以 `https://<MAGICDNS_HOST>/health` 驗證 Serve。
6. 對一個已翻譯段落重送相同 API request，確認回覆的 `translations[].cached` 為 `true`，且 LM Studio 沒有收到新推論。
7. 確認完成後再依資料保留政策刪除舊目錄。

## 清除伺服器快取

保守做法是停止服務並先備份，再只移除實際快取 DB，不刪 `.env` 或整個專案：

```powershell
docker compose stop translator-server
Remove-Item -LiteralPath server\data\translations.db -ErrorAction SilentlyContinue
Remove-Item -LiteralPath server\data\translations.db-wal -ErrorAction SilentlyContinue
Remove-Item -LiteralPath server\data\translations.db-shm -ErrorAction SilentlyContinue
docker compose start translator-server
```

macOS：

```bash
docker compose stop translator-server
rm -f -- server/data/translations.db \
  server/data/translations.db-wal \
  server/data/translations.db-shm
docker compose start translator-server
```

這三個明確路徑涵蓋 SQLite WAL；不要改用遞迴 wildcard。若曾自訂 `SQLITE_PATH`，先確認 resolved absolute path 位於預期資料目錄再刪除。重新啟動後執行 `/health` 與 `/ready`，再送一次翻譯確認 DB 可重建。

## 清除 Android 快取

使用 App「伺服器設定」內的「清除譯文快取」，確認對話框後只刪 Room 翻譯資料，保留 `server_base_url` 與 `api_token`。驗收時要關閉再重開 App，確認舊譯文未回來且伺服器設定仍存在。

若 App 資料庫損壞或 App 內清除失敗，可用 Android 系統「設定 → 應用程式 → 小說沉浸翻譯 → 儲存空間與快取 → 清除儲存空間」。此方式也會清掉伺服器 URL、API token 及其他 App 設定，使用前先記錄非敏感位址；token 應重新簽發，不要以明文截圖備份。

## 模型或提示升級

1. 保留既有快取，不需先刪除。
2. 更新模型設定；程式內的翻譯提示更新時會自動換用新快取，不需修改 `server/.env`；想手動讓舊譯文失效時才遞增 `PROMPT_VERSION`。
3. 重啟 API，確認 `/health` 的 `cacheNamespace` 已改變，且 `/ready` 成功。
4. 讓 App 保持 Tailscale 連線後重開固定樣本章節；App 會以新 namespace 隔離 Room 舊譯文，同一段落應重新翻譯。
5. 確認 server 回覆新 namespace／model，舊 server key 不會誤命中。
6. 舊 App／server 快取可保留供 rollback；觀察一段時間後，再依容量需求清理。

## 遷移 Windows → macOS

- 停止舊 API 後備份資料，避免兩台主機同時寫同一 DB。
- 在 macOS 安裝模型並確認 LM Studio 回報的 model identifier；必要時更新設定。
- 還原資料目錄、啟動 API、通過 `/health`、`/ready` 與一個實際翻譯。
- 新主機加入同一個 tailnet 後，更新 `API_EXPOSURE_HOST`、App API URL 並重新建立 Tailscale Serve；不需 DHCP reservation、公開 DNS 或路由器 port forwarding。
- 驗證新主機防火牆後關閉舊 API，避免留下 LAN 上的未維護 listener。
