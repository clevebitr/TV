# 影視TV

Android TV、手機、平板都能用，支援本地檔案與網址播放。

[使用指南](https://fongmi.github.io/TV) · [討論群組](https://t.me/fongmi_official)

## 主要功能

- **瀏覽**：分類篩選、跨站搜尋、收藏、播放記錄與無痕模式。
- **播放**：倍速、字幕、彈幕、片段跳過、畫中畫與背景音訊。
- **直播**：分組選台、節目表、頻道收藏與線路切換。
- **操作**：電視遙控器、手機手勢、DLNA 投放與接收。
- **互通**：網頁遙控、檔案傳輸、記錄同步與 Android Auto。

爬蟲開發說明與 Java、Python、QuickJS 範例見 [CatVodSpider](https://github.com/FongMi/CatVodSpider)。

## Star History

<a href="https://www.star-history.com/?repos=FongMi%2FTV&amp;type=date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=FongMi/TV&amp;type=date&amp;theme=dark" />
    <img alt="FongMi/TV Star History" src="https://api.star-history.com/chart?repos=FongMi/TV&amp;type=date" />
  </picture>
</a>

## 一起看（Syncplay）

手機版播放器操作列有「一起看」入口，透過標準 [Syncplay](https://syncplay.pl/about/protocol/) 協定與房間同步播放：

- 伺服器可從 `syncplay.pl:8995~8999` 選擇，或輸入自訂 `host:port` 並勾選 STARTTLS。
- 開啟面板與切換伺服器時自動測試連線延遲，連線後顯示即時 RTT。
- 輸入暱稱與房間名稱即可「加入房間」或「建立房間」，面板可查看房間使用者、重新整理與退出。
- 播放／暫停／拖動進度會在房間內同步；加入、離開、暫停、開始與「您是房間中的唯一使用者」等事件以提示顯示。
- 進度輕微偏差時自動微調播放速度（0.95x／1.05x）追平，只有偏差超過 4 秒（落後 5 秒）才 seek，避免反覆拉回把緩衝清空；自動調速不會改動播放器倍速選項、UI 顯示與歷史記錄。
- 有人緩衝時房間暫停，播放器內顯示「正在等待 xxx 緩衝…」疊加層與載入指示器，緩衝完成自動繼續；房間聊天訊息顯示在播放器狀態疊層（非全螢幕時以提示顯示）。
- 換集時會透過 `Set.file` 同步劇集與播放源，另一端自動跟隨（支援跨線路與同劇不同源；找不到時提示）。
- 全屏播放疊層中加入一起看狀態：左上角劇集名後顯示雙人圖示與按延遲著色的膠囊，右上角顯示最近一則房間訊息與自動調速提示，右下角發彈幕輸入框改為輕量底線樣式；未加入房間時不顯示這些元素。

## 建置與發布

本分支同步官方 `release` 5.9.8，使用官方 AndroidX Media3 1.11.1，不再需要私有 media3 AAR。
推送 `v*` 標籤或手動觸發 `.github/workflows/release.yml` 會產生手機／電視 × 兩種 ABI 的 4 個 APK 並發布 Release；`debug-*` 標籤或手動觸發 `.github/workflows/debug.yml` 產生 debug 包。

CI 簽章金鑰可選，未設定時使用臨時金鑰：

| Secret | 內容 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 簽章 keystore 的 base64 |
| `ANDROID_KEYSTORE_PASSWORD` | keystore 密碼 |
| `ANDROID_KEY_ALIAS` | 金鑰別名（預設 `release`） |
| `ANDROID_KEY_PASSWORD` | 金鑰密碼（預設同 keystore 密碼） |

本機建置需準備 `local.properties`（`sdk.dir`、`storeFile`、`storePassword`、`keyAlias`、`keyPassword`）。

## 運行時模組

官方 release 分支把 Python、Node.js、QuickJS、Thunder、OCR、Silero、NewPipe、MPV、BD-J 等運行時拆成獨立 APK；本 fork 的 App 與 runtime 模組統一使用同一把 `release.jks` 簽名，避免上游 `Invalid runtime signer` 校驗失敗。

- 模組與 catalog 託管在 [clevebitr/TV-Release](https://github.com/clevebitr/TV-Release/releases/tag/module)，App 預設讀取該處的 `catalog.json`。
- 首批模組：QuickJS、Thunder、NewPipe 由原始碼建置；Python、Node.js 使用官方 runtime APK 以本 fork keystore 重簽名，payload 與 `assets/runtime.json` 保持不變。
- 可用 `.github/workflows/runtime.yml` 手動重建模組；若要把產物發佈到 `clevebitr/TV-Release`，需在 `clevebitr/TV` 設定 `RELEASE_TOKEN` secret（具備目標倉庫 Release 寫入權限）。`scripts/resign_runtime.py` 可在本機重簽官方模組，`scripts/runtime_catalog.py --partial` 可產生只含所需模組的 catalog。
