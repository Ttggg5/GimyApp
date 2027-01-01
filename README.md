# Gimy TV

這是 [gimy.as](https://gimy.as/) 的 Android 外殼 App，讓 **Google TV / Android TV 遙控器** 和 **手機** 都更容易操作。

## 功能

| | Google TV（遙控器） | 手機 |
|---|---|---|
| 網頁瀏覽 | 方向鍵移動**黃色焦點框**，確認鍵點選 | 一般觸控；頂端下拉重新整理 |
| 播放影片 | 影片頁焦點自動停在「▶ 播放」，按確認用**原生播放器**全螢幕播放 | 點「▶ 播放」用原生播放器播放（自動橫向） |
| 原生播放器 | 左右快退快進（按住加速）、確認暫停、上鍵換線路／選集、長按確認開選單 | 觸控控制列、右上角選單 |
| 續播／換集 | 記住每集看到哪裡；播完自動下一集；線路壞掉自動換線（最多 3 次） | 同左 |
| 網頁播放 | 原生播放器關閉或改用網頁播放時：左右快退快進、確認暫停（網站的播放器） | 網站播放器原本的觸控操作 |
| 搜尋 | 原生輸入框 + **語音搜尋** | 原生輸入框 |
| 下一集 | 選單 → 下一集，或遙控器「下一首」鍵；全螢幕中換集會自動接著播 | 選單 → 下一集 |
| 功能選單 | 長按確認鍵、選單鍵，或在最左邊再按左鍵 | 右下角按鈕 |
| 游標模式 | 方向鍵移動滑鼠游標，用來點播放器內的小按鈕 / 驗證框 | — |
| 彈出選單 | 「換線路」「播放器」等選單打開時焦點自動移進去，返回鍵關閉 | 同左（返回鍵） |
| 真人驗證 | 搜尋時 Cloudflare 的「驗證您是人類」框會自動取得焦點，按確認鍵勾選 | 直接點 |
| 其他 | 擋彈出視窗與外部廣告網址、常見廣告網域、字體大小調整、記住上次的頁面、播放時螢幕不休眠 | 同左 |

## 安裝

到 GitHub 下載已簽署的 release APK：

- **Releases**：每個正式版都附有 `gimy-tv-x.y.z.apk`（發版方式見下方「App 內更新」）。
- **Actions → Build APK**：每次 push 都會產生 artifact（不發版時是 `gimy-tv-x.y.z-dev.<編號>`，測試用）。

每次 CI 建置都會用遞增的 `versionCode`（= Actions 執行編號），而且都用同一把金鑰簽署，所以新版可以直接覆蓋安裝舊版、資料會保留。

安裝到 Google TV：

1. 電視：設定 → 系統 → 關於 → 連按「Android TV 作業系統版本」7 次開啟開發人員選項，再開啟 **USB 偵錯 / 網路偵錯**。
2. 電腦：`adb connect <電視 IP>`，然後 `adb install -r gimy-tv-x.y.z.apk`。
   （也可以用 *Send Files to TV* 之類的 App 傳 APK 到電視上安裝。）

手機直接開啟 APK 安裝即可（需允許「安裝不明來源的應用程式」）。

## App 內更新

App 會從這個 repo 的 [GitHub Releases](https://github.com/Ttggg5/GimyApp/releases) 檢查新版本：

- 開啟 App 時自動檢查（最多每 6 小時一次），有新版會跳出對話框：**立即更新 / 稍後 / 略過此版本**。
- 選單 →「⬆ 檢查更新」可手動檢查，選項上會顯示目前版本。
- 更新時下載 APK、確認套件名稱與版本號較新後，交給系統安裝程式安裝。
  第一次更新時需要允許本 App「安裝不明應用程式」。
- 只有用同一把固定金鑰簽署的 APK 才能覆蓋安裝，所以請一律使用 CI 產出的版本。

發新版的方式：

**修改專案根目錄的 `VERSION` 檔（例如 `1.0.0` → `1.0.1`），commit 並 push 到預設分支。**
CI 發現這個版本還沒有 Release，就會自動建置、簽署、建立標籤 `v1.0.1` 和 Release。

其他方式（不常用）：

- Actions → Build APK → Run workflow，在「release_version」填版本號。
- 推送 `v*` 標籤，或在 Releases 頁面手動建立 Release：CI 會把簽署好的 APK 附加上去。

已安裝的 App 就會收到更新。版本號必須比上一版大。
其他建置（不發版的 push）版本名稱是 `<VERSION>-dev.<編號>`，App 只會對它提示比 `VERSION` 更新的正式版。

## 簽署金鑰（固定金鑰）

Release APK 由 CI 用固定金鑰簽署。金鑰**不在 repo 裡**，而是放在 GitHub Secrets
（Settings → Secrets and variables → Actions → New repository secret）：

| Secret | 內容 |
|---|---|
| `SIGNING_KEYSTORE_BASE64` | keystore 檔案的 base64（`base64 -w0 release.jks`） |
| `SIGNING_STORE_PASSWORD` | keystore 密碼 |
| `SIGNING_KEY_ALIAS` | 金鑰別名 |
| `SIGNING_KEY_PASSWORD` | 金鑰密碼 |

少了任何一個，CI 的 release 建置會直接失敗（不會偷偷改用 debug 金鑰）。
CI log 的「Verify signature」步驟會印出憑證的 SHA-256，可用來確認每次都是同一把金鑰。

> ⚠️ 請備份 keystore 和密碼。金鑰遺失後，新的 APK 就無法覆蓋安裝舊版（只能先解除安裝）。

自己產生新金鑰：

```bash
keytool -genkeypair -keystore release.jks -storetype PKCS12 -alias gimytv \
  -keyalg RSA -keysize 4096 -validity 10950 -dname "CN=Gimy TV"
```

本機建置 release：在專案根目錄建立 `keystore.properties`（已被 git 忽略）：

```properties
storeFile=/absolute/path/to/release.jks
storePassword=...
keyAlias=gimytv
keyPassword=...
```

然後執行 `./gradlew assembleRelease`。沒有設定金鑰時，本機的 release 會改用 debug 金鑰簽署（只供測試）。

## 原生介面（首頁、分類、搜尋）

App 開啟後是原生畫面（不是網頁），電視和手機共用：

| 分頁 | 內容 | 來源 |
|---|---|---|
| 首頁 | 「繼續觀看」＋網站首頁的各區塊（海報橫列，每列最後有「更多 ›」） | `/` |
| 電視劇／電影／動漫／綜藝 | 海報格狀列表，無限捲動；上方按鈕可篩選類型、地區、年份、排序 | `/show/<分類>-----------.html` |
| 排行 | 各分類前 25 名（左上角名次） | `/label/top.html` |
| 搜尋 | 輸入框＋語音搜尋，結果格狀列表 | `/search/…?wd=` |
| 紀錄 | 這台裝置上看過的影片 | 本機 |
| ⋯ | 網頁版、檢查更新、操作說明、改用網頁版介面 | |

點海報 → 原生介紹頁（簡介、演員、繼續播放、選集）→ 原生播放器。

- **搜尋與 Cloudflare**：搜尋頁一定要先通過 Cloudflare 驗證。App 第一次搜尋時會開一個「安全驗證中」的畫面，
  通常約 10 秒自動通過；若出現勾選框，按遙控器確認鍵（或點一下）即可。之後的搜尋會沿用驗證結果。
  網站限制 5 秒內只能搜尋一次，App 會自動等待。詳見 [`docs/browse-research.md`](docs/browse-research.md)。
- 不想用原生介面：⋯ →「改用網頁版介面」，App 就會一開啟就是網頁版；在網頁版選單把「🎬 原生介面」打開即可切回。
- 程式在 `app/src/main/java/app/gimy/tv/browse/`；解析邏輯用 `app/src/test/resources/gmtv/browse/` 的實際網頁存檔做單元測試。

## 搜尋的 Cloudflare 驗證

搜尋頁有 Cloudflare 驗證（其他頁沒有）。需要時，按下搜尋後開啟全螢幕的驗證頁（`VerifyActivity`），通過後顯示結果，
之後的搜尋沿用同一個 `cf_clearance`。

v1.9.2～v1.9.4 試過在使用者打字時提早在搜尋畫面裡跑驗證（先不顯示、後來顯示在搜尋欄下方）：在 Google TV 上
兩種都一直轉、不會通過，而全螢幕驗證頁會通過（原因未查明），所以在 v1.9.5 拿掉。

## 在其他裝置播放（手機 → 電視）

1. 手機和電視連同一個 Wi-Fi，電視上打開 Gimy TV（任何畫面都可以）。
2. 手機在影片介紹頁或播放器上方按「投放」圖示，選電視（自動搜尋；找不到時可輸入電視的 IP，
   電視：更多 → 在其他裝置播放 會顯示位址）。
3. 電視用原生播放器播放（廣告過濾、自動換線、續播照常），手機變成遙控器：
   進度條、播放／暫停、±10 秒、上／下一集、停止播放。

電視開著 App 時，會在區域網路的 8765 埠提供一個只接受區域網路連線的接收服務（DNS-SD `_gimytv._tcp`），
App 不在畫面上時自動關閉。程式在 `app/src/main/java/app/gimy/tv/cast/`。

**已下載的集數**（手機上已下載完成）改由手機直接串流給電視，不需要網路、和手機是同一個檔案（同樣去掉廣告）：
手機在區域網路上開一個只讀下載內容的小伺服器（隨機埠、隨機祕密路徑、只接受區域網路連線，`PhoneStream.kt`），
電視播放前先問手機有沒有這一集，有就播手機的，沒有（例如下一集沒下載）就照常從網站播。
串流期間手機有常駐通知（可按「停止」），遙控器按停止、或電視 30 分鐘沒有讀取時自動結束。
「下載」分頁的已下載集數也可以直接「在電視上播放」。

## 折疊機與大螢幕（手機版）

畫面不會因為折疊／展開而重建（列表、捲動位置、播放都保留），而是依目前的寬度即時調整（`ui/Adaptive.kt`）：
寬螢幕（展開、平板，≥600dp）切成平板版面：導覽改成左側導覽列；首頁海報每列 3 欄（折起）→ 4–7 欄（展開）；排行、紀錄、搜尋結果寬時變成 2 欄；
影片頁寬時按鈕回到介紹旁、海報放大；選單在寬螢幕置中、不會拉得很長；下載頁置中限制寬度。
大螢幕用的尺寸（`values-television/dimens.xml`）只給電視用，手機展開後不會套到電視的大邊距。

## 網站網址（gmtv.app → gimy.as）

網站 2026-12 搬到 https://gimy.as（調查見 `docs/site-migration.md`）。新站版型不同、影片代碼全部換新，解析器兩種版型都支援。
裝置上已存的最愛、觀看紀錄、播放進度、下載，在 App 開啟時自動轉到新網址（影片 id ＋集名，`SiteMigration.kt`）。
網站帳號的登入沒有放進 App：只能用 Google 登入，而 Google 不允許在 App 內嵌網頁登入。

## 手機和電視同步（最愛、觀看紀錄、播放進度）

手機：⋮ →「與電視同步」（或「我的」分頁右上的 ⇄ 按鈕）→ 選電視；電視跳出確認，按「允許」。
之後手機打開 App 就自動同步（電視上的 App 要開著、同一個 Wi-Fi）。雙向合併，同一部以最後的動作為準，刪除也會同步。
電視：更多 →「同步的手機」可取消配對。資料只在區域網路內傳（`sync/`，走投放用的 8765 埠 `POST /sync`，
配對過的手機用自己的隨機金鑰辨識；未加密的 HTTP，請只在自己的網路使用）。

## 我的最愛

影片介紹頁按愛心（手機：片名右側；電視：「加入最愛」按鈕）加入。手機「我的 → 最愛」、電視左側選單的「最愛」列出全部，
顯示看到哪一集；手機按 ✕、電視長按可移除。只存在這台裝置上（`browse/Favorites.kt`）。

## 音量增強

影片音量普遍偏小，可以在播放器的「音量」按鈕（電視：底部「音量」）或主選單「影片音量增強」調整：
滑桿 0（關）～ +15 dB，每格 1 dB，拖動時立即生效並記住設定（手機和電視各自設定）。
做法是在播放器的音訊處理加一個增益加限幅器（`VolumeBoost.kt`）：大聲的地方自動壓到不破音，只影響 App 內的原生播放器。

## 離線觀看（手機）

- 影片介紹頁的下載圖示：下載全部集數或單集；播放器上方的「下載」：下載正在看的這一集。
- 「我的 → 下載」分頁：依影片分組，顯示進度、暫停／繼續、失敗重試（自動換一條線路）、刪除，以及已用／可用空間。
- 預設只在 Wi‑Fi 下載（「下載」分頁可關）；在背景下載，通知列顯示進度，關掉 App 也會繼續。
- 已下載的集數直接離線播放（也會記住進度、接著播已下載的下一集）。
- 一集 1080p 約 0.7–1 GB，存在 App 內部空間（解除安裝時一併刪除）。
- 匯出成 MP4：「下載」分頁的集數（或整部）選「匯出成 MP4」，存到手機的「影片/GimyTV」，相簿和其他播放器都看得到，
  解除安裝 App 也會留著。把下載的 HLS 重新封裝成 MP4（影像和聲音原封不動搬過去、不重新壓縮；同樣沒有廣告。`Mp4Remuxer.kt`：
  中途換解析度照樣保留；聲音格式不同的短片段（多半是插播廣告）略過。原本用的 Media3 Transformer 遇到格式改變就失敗），一次一集，通知列顯示進度（`ExportService.kt`）。Android 9 以下會要求儲存空間權限。

做法：Media3 的 `DownloadManager` 把 HLS 播放清單和分段存進 App 內的快取，播放器讀同一個快取；
播放清單經過 `AdSkippingDataSource` 下載，所以存下來的清單已經去掉廣告，廣告分段也不會被下載。
選線路時優先直接的 m3u8 線路（解析線路的網址可能會過期）。程式在 `app/src/main/java/app/gimy/tv/download/`。

## 原生播放器

影片頁（`/watch/<代碼>`）上的播放器會被換成「▶ 播放」按鈕，按下後用 App 內建的 ExoPlayer（Media3）全螢幕播放：

1. 抓播放頁 HTML，讀 `#player-frame[data-pk]`、集數列表、下一集連結（Jsoup）。
2. 呼叫 `/api.php/pk/q?k=<pk>` 取得這一集所有線路的 m3u8；解析線路（`qsvip-…` 等）再呼叫 `v.attzy.com/ap/<mode>/api.php`。
3. 用 WebView 同一個 User-Agent 播放 m3u8（不需要 Referer 或 cookie）。

詳細的調查記錄在 [`docs/stream-research.md`](docs/stream-research.md)。程式在 `app/src/main/java/app/gimy/tv/player/`，
解析邏輯有用實際網頁存檔做的單元測試（`./gradlew testDebugUnitTest`）。

- 記住每集的播放位置、每部片選過的線路；播完自動下一集。
- 播放失敗會自動換下一條線路（最多 3 次），之後可手動換線或「用網頁播放」。
- 網頁版選單 →「🎬 原生介面」可關閉，改回網站自己的頁面與播放器。
- 網站播放器的 iframe 在原生模式下不會載入（省流量、不會兩邊同時播）。
- 過濾影片廣告（預設開，⋮／更多選單或播放器選項可關）：優先選沒有廣告的線路（jijiplay、ppqrrs、tyyszywvod、jimaoys），
  已知會插廣告的（dytt、yzzy、modujx）排最後；並在載入播放清單時移除插入的廣告片段（`AdFilter.kt`：modujx 依廣告路徑，
  dytt／yzzy 依片段長度，屬實驗性；若會移除超過 10% 的片長則不動）。

## 運作方式

- `MainActivity.kt`：WebView 外殼、遙控器按鍵處理、全螢幕/游標模式、選單與對話框。
- `assets/tv_nav.js`：注入到網頁的每個 frame（包含跨網域的播放器 iframe）：
  - 依元素位置計算「上下左右最近的可點元素」來做方向鍵導航；
  - 用 `postMessage` 一路傳到播放器 iframe 裡控制 `<video>`（播放/暫停/快轉），並把進度回報給 App；
  - 「全螢幕播放」是把播放器元素放大成 `position: fixed` 蓋滿畫面，不需要網站支援全螢幕 API。
- 點擊是由 App 送出真正的觸控事件到元素中心，所以網站會視為使用者操作（可播放影片、開全螢幕）。
- `AdBlocker.kt`：簡單的廣告網域封鎖清單（含少數站內廣告載入腳本的路徑）。

網址設定在 `MainActivity.kt` 的 `HOME_URL`、`SEARCH_FALLBACK_URL`、`ALLOWED_HOST_KEYWORDS`、`AUTH_HOSTS`。
如果網站換網域，修改這幾個值即可。

### gmtv.app 的網站結構（2026-12 實測）

| 頁面 | 網址 | 重點 |
|---|---|---|
| 首頁 | `/` | `article.card` 卡片，每張有海報、片名兩個連到同一頁的連結（導航只停一次） |
| 分類 | `/type/<id>.html`、篩選 `/show/<id>-<地區>-…-.html` | `.filter-row` 篩選列、`.pager` 分頁 |
| 介紹＋播放 | `/watch/<代碼>` | 介紹頁和播放頁是同一頁；每一集都有自己的 `/watch/<代碼>` |
| 搜尋 | `/search/-------------.html?wd=<關鍵字>` | 表單 `form.search[action="/search/-------------.html"]`、`input[name=wd]`；會先出現 Cloudflare 真人驗證 |
| 登入 | `/user/login.html` | 只有 Google 登入（`/user/google.html` → `accounts.google.com`） |

- 播放器：`#player-frame` 裡的 iframe `v.attzy.com/pe/`（外框）→ 再一層 iframe `v.attzy.com/ap/`（ArtPlayer + hls.js 的 `<video>`）。
  也可切換 DPlayer / Plyr / Media Chrome / 西瓜播放器。影片來源是各線路的 m3u8（例如 `jimaoys94.com`、`*.ffzy-online*.com`）。
- 集數：`.episodes-grid a`，目前這集是 `a.active`；「下一集」是 `.updown a[data-step=next]`。
  播放線路不是分頁，而是「換線路」按鈕打開的 `[role=dialog]` 選單（`.gpe-linechoice`），換線路不會換網址。
- 廣告：每個播放頁都載入 `ads.superad.cc`；手機 / 觸控裝置另外載入 `/template/gimytv/js/mt11.js`
  → `llvpn.com`（Monetag 點擊彈出廣告）→ `rtmark.net`、`luugy.com`。頁面上沒有看得到的廣告區塊。
  部分線路的影片開頭本身就有廣告畫面，這是影片內容，擋不掉。
- 影片網址：播放頁 `#player-frame[data-pk]` → `GET /api.php/pk/q?k=<pk>` 就能拿到各線路的 m3u8（純 HTTP，只需要 User-Agent）。
  詳見 [docs/stream-research.md](docs/stream-research.md)，驗證腳本是 `tools/extract_stream.py`。
- 首頁、分類、篩選、排行、搜尋的 HTML 結構與 Cloudflare 搜尋驗證：詳見 [docs/browse-research.md](docs/browse-research.md)，驗證腳本是 `tools/browse_extract.py`。
