# 翻譯脈絡與術語詞表

伺服器的既有段落快取仍以 `chapterKey` 運作；本功能另外建立**翻譯脈絡**，避免把不同小說、文件或一次性網頁的詞彙混在一起。

## 脈絡解析與保存政策

每個 `POST /v1/translate` 可選擇附上：

```json
{
  "context": {
    "contentType": "auto",
    "sourceUrl": "https://example.test/books/skyline/chapter/2",
    "title": "Skyline — Chapter 2"
  }
}
```

`contentType` 可為 `auto`、`novel`、`technical`、`localization`、`formal_document` 或 `generic`。`auto` 僅在頁面標題具有可辨識的章節特徵、且來源可推得作品級識別時建立小說範圍；來源資訊不足時降為 session，避免只憑同名標題混用詞表。其餘內容預設為 `generic/session`，不會長期保存候選詞。

明確的 `technical`、`localization`、`formal_document` 預設為**文件級** scope：即使多頁同名，也會以來源文件路徑隔離，避免誤共用術語。來源文件識別不足時，需提供 `scopeId` 才會建立持久 scope。要讓多份文件刻意共用詞表，必須傳入相同且穩定的 `scopeId`；若只要本次請求使用脈絡而不保存候選，設定 `retention: "session"`。

例如，在地化專案可明確指定專案 scope：

```json
{
  "context": {
    "contentType": "localization",
    "scopeId": "my-product-v3",
    "retention": "scope",
    "sourceUrl": "https://docs.example/product-v3/strings/settings"
  }
}
```

小說 scope 以內容類型、來源 origin、去除章節尾碼後的標題、選用作者，以及作品級 URL 路徑／上游作品 ID 產生 identity；作品級識別只參與雜湊，SQLite 不保存完整 `sourceUrl`。因此同一作品不同章節可重用 scope，而同站同名的不同作品仍會隔離。

## 詞條生命週期

- `candidate`：模型從持久 scope 的翻譯中提出且附有原文、譯名、類型與信心值；原文與建議譯名都必須實際出現在同一批輸入／輸出，低價值候選不會進入一般網頁翻譯的長期資料。
- `confirmed`：人工確認，或相同高信心候選在不同翻譯批次重複出現後自動提升。
- `locked`：人工指定，翻譯提示會以最高優先序使用。
- `rejected`：保留拒絕決定，避免再次自動提出。

候選詞在未確認時會定期由後續寫入清理；正式詞表只保留彙總出現次數與章節雜湊，不複製全文。
為兼顧處理速度，候選分析在同一 scope、章節與目標語言下最多執行三個不同的段落批次；一般翻譯批次仍照常使用已確認詞表。

## 詞表 API

先解析或建立 scope：

```http
POST /v1/contexts/resolve
Content-Type: application/json

{
  "context": {
    "contentType": "novel",
    "sourceUrl": "https://example.test/books/skyline/chapter/2",
    "title": "Skyline — Chapter 2"
  }
}
```

回應包含 `scopeId`、實際 `contentType`、保存政策、辨識信心與 `glossaryVersion`。

建立或覆核一個詞條：

```http
PUT /v1/contexts/{scopeId}/glossary/terms
Content-Type: application/json

{
  "sourceTerm": "Aria",
  "targetTerm": "艾莉亞",
  "targetLanguage": "zh-Hant-TW",
  "termType": "person",
  "status": "locked"
}
```

查看詞條與候選池：

```http
GET /v1/contexts/{scopeId}/glossary?targetLanguage=zh-Hant-TW
```

設定 `API_BEARER_TOKEN` 時，這些端點與翻譯端點同樣需要 bearer token。

## 翻譯與快取

每次翻譯只檢索目前批次實際命中的 `confirmed`／`locked` 詞條，並限制注入數量與字元數。詞表版本與 scope 會納入伺服器 `cacheNamespace` 及段落快取鍵；修改已生效詞條後，舊譯文不會被誤當成使用新詞表產生的結果。

Android 端目前會隨 WebView 段落請求傳送正規化頁面 URL 與頁面標題。它不在 Room 複製詞表，所有跨章節判斷、候選保存與詞表版本都由伺服器處理。

傳送到伺服器的 URL 會移除帳密、query 與 fragment；超過 API 長度限制的選用標題、作者、scope ID 或 URL 會省略，不會使翻譯請求失敗。閱讀器預設使用 `auto`，所以非小說頁面維持 session 模式。供未來匯入文件或純文字翻譯入口使用的 `TranslationOptions` 可程式化指定 `contentType`、`scopeId`、`retention`、`author`；這些值不寫入全域 App 設定，避免不同網站意外共用詞表。
