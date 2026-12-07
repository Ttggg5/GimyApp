# gmtv.app 影片串流取得方式調查

實測日期：2026-12-07（UTC 13:00–13:50）。目的：讓 App 從「播放頁網址 `/watch/<代碼>`」拿到可以交給 Media3 ExoPlayer 播放的 m3u8 和必要標頭。

## 結論

**最可靠的方法：純 HTTP 兩步，不需要執行網站的 JS、不需要 cookie、不需要 Referer。**

```
1. GET https://gmtv.app/watch/<代碼>
     → #player-frame[data-pk]（32 位十六進位金鑰）、[data-ep]（<vod>-<sid>-<nid>）
     → .episodes-grid a（所有集數／版本，a.active = 這一集）、.updown a[data-step=next]（下一集）
2. GET https://gmtv.app/api.php/pk/q?k=<data-pk>
     → {"c":200,"k":"932037-1-1","l":[{"s":6,"n":1,"u":"https://…/smart.m3u8"}, …]}
     → l[] 依網站預設順序排列，l[0] 就是網站預設播放的線路
3. 大部分線路的 u 已經是 m3u8；只有 qsvip-* 這類「解析線路」要多打一次
   GET https://v.attzy.com/ap/qs/api.php?url=<u>  → {"code":200,"url":"https://…m3u8?verify=…","type":"hls"}
4. ExoPlayer 帶一個非空的 User-Agent 播放（建議用 WebView 同一個 UA）。
```

- **標頭**：只要有 `User-Agent` 就行，內容不限（`curl/8`、`Dalvik/2.1.0`、`ExoPlayerLib/1.5.0`、Chrome 都可以）。**完全不帶 UA** 時，部分 m3u8 主機和 `v.attzy.com` 會擋。Referer、Origin、cookie 都不需要。
- **純 HTTP 可行**：`tools/extract_stream.py` 只用 Python 標準函式庫，對 4 個播放頁共 43 條線路實測，播放清單和第一個分段全部抓得到（FFmpeg 也能解析出 h264 + aac）。
- **不需要解密**：沒有 `player_xxx`、沒有 base64/AES；`data-pk` 是不透明的金鑰，伺服器用它查線路。

---

## 調查方法

| 項目 | 內容 |
|---|---|
| 影片 | 劇集《兩京十五日》`/watch/RPfNj5LuiNO`（第 1 集，12 條線路）與第 26 集 `/watch/LlLKxiczV8c`；電影《泥麵人》`/watch/tTFTpSv9Cfr`（HD中字，7 條線路；另有「英语」「TC」版本）；動漫《擇日飛昇》`/watch/0EJkQ57We9w`（第 1 集，12 條線路） |
| 瀏覽器 | Playwright 1.57 + Chrome（headless），`context.on('request'/'response')` 記錄所有 frame 的請求，並注入 `message` 監聽記錄 postMessage；在不點擊的情況下等 15 秒，之後用「換線路」切換 2 次 |
| 純 HTTP | curl、Python `requests`／`urllib`（桌面 Chrome UA，不帶 cookie） |
| 原始碼 | 直接閱讀 `player-engine.js?v=53`、`/pe/app.js?v=20261123tc`、`/ap/shared/gimy-ap.js?v=20261123tc`（都沒有混淆，可讀） |

**限制**：`v.attzy.com` 會把 UA 含 `HeadlessChrome` 的請求導到一個偽裝成「Aw, Snap!」的 404 頁，所以 headless Playwright 只錄到 `/pe/` 這一層就被擋了。我沒有為了繞過這個偵測而偽造 UA，`/pe/`、`/ap/` 這兩層改用 curl（桌面 Chrome UA，也就是第 6 點指定的方式）抓 HTML 和 JS，再讀原始碼確認流程。因此 `/pe/` 之後的請求順序是**從原始碼推得**，不是瀏覽器實錄；下表會標明哪些是實錄。

---

## 1. 影片資訊怎麼傳給播放器

- 播放頁 HTML **沒有** MacCMS 的 `var player_xxx = {...}`，也沒有任何影片網址。
- 播放器容器只有三個屬性：
  ```html
  <div class="player-frame" id="player-frame"
       data-ep="932037-6-1"
       data-pk="2d966f57572148ad784a0a583d5b0d72"
       data-pic="https://imgs.1777cdn.com/upload/vod/…webp">
  ```
- `player-engine.js` 讀 `data-pk`，呼叫 `fetch('/api.php/pk/q?k=' + PK, {credentials:'same-origin'})`，拿到線路清單後**自己建立** iframe，把 m3u8 網址放在 iframe 網址參數裡：
  ```
  https://v.attzy.com/pe/?v=nmksxsn&mode=yt
      &url=<m3u8，URL 編碼>          ← 影片網址，明文
      &key=932037-1-1                 ← 進度記憶用的 key（API 的 k）
      &engine=art                     ← 播放器引擎（art/dplayer/plyr/mc/xg）
      &parent=https://gmtv.app
      &next=https://gmtv.app/watch/u6r0zX2yJRH
      &pic=<海報>&title=兩京十五日
  ```
- **沒有編碼或加密**：`url` 參數只是 `encodeURIComponent` 過的明文 m3u8。唯一不透明的是 `data-pk`，但不需要解它，直接送回 API 即可。
- `data-ep` 的第三段（`nid`）是這一集在列表中的序號；第二段 `sid` 不可靠（第 1 集頁面是 `932037-6-1`，API 的 `k` 卻是 `932037-1-1`），不要拿來選線路。
- **API 錯誤碼**（`player-engine.js` 的處理方式）：
  - `403` + `{"c":403}`：金鑰無效／過期，網站會 `location.reload()` 重抓頁面（60 秒內最多一次）。
  - `404`：「找不到這一集」。
- **PK 的時效**：同一集在不同請求、不同 UA 下拿到的 PK 都一樣；33 分鐘前（13:13 UTC）拿到的 PK 在 13:46 仍然有效。真正的有效期限不明（可能每天輪換），App 收到 403 時重抓播放頁即可。

## 2. `/pe/` → `/ap/` 的流程

### 請求順序（《兩京十五日》第 1 集）

時間是從 `page.goto` 開始的毫秒數。「實錄」= Playwright 實際錄到；「推得」= `/pe/` 被 headless 偵測擋掉後，依 curl 結果和原始碼推得。

| # | 時間 | 方法 | 類型 | 網址 | 狀態 | 來源 |
|---|---|---|---|---|---|---|
| 1 | 301 | GET | document | `https://gmtv.app/watch/RPfNj5LuiNO` | 200 text/html | 實錄 |
| 2 | 947 | GET | script | `/static/js/jquery.js`、`/template/gimytv/js/player-bridge.js?v=6`、`player-engine.js?v=53` 等 | 200 | 實錄 |
| 3 | 1334 | GET | fetch | `https://gmtv.app/api.php/pk/q?k=2d966f57…` （Referer = 播放頁） | 200 application/json（352 ms） | 實錄 |
| 4 | 1692 | GET | document（iframe） | `https://v.attzy.com/pe/?v=nmksxsn&mode=yt&url=https%3A%2F%2Fjimaoys94.com%2F…%2Fsmart.m3u8&key=932037-1-1&…`（Referer = `https://gmtv.app/`） | headless：404「Aw, Snap!」；一般 UA：200 | 實錄 + curl |
| 5 | — | GET | script | `https://v.attzy.com/pe/app.js?v=20261123tc` | 200 | curl |
| 6 | — | GET | document（iframe） | `mode=yt`：`https://v.attzy.com/ap/?url=<m3u8>&pic=<海報>`。解析線路（`mode=qs/jd/lb/jx`）會先 `fetch('/ap/<mode>/api.php?url=<u>')` | 200 | curl + 原始碼 |
| 7 | — | GET | script | `/ap/shared/artplayer.min.js`、`artplayer-plugin-chromecast.js`、`hls-1.7.3.min.js`、`gimy-ap.js?v=20261123tc` | 200 | curl |
| 8 | — | GET | xhr（hls.js） | m3u8（master）→ media playlist → `.ts` 分段。`/ap/` 有 `<meta name="referrer" content="no-referrer">`，所以**不帶 Referer**；Origin = `https://v.attzy.com` | 200 / 206 | 原始碼 + curl |

同一頁的其他請求：`/index.php/comment/activity`（留言）、`/index.php/ajax/hits`（人氣）、`/sw.js`、`ads.superad.cc`、Cloudflare Insights。

### 外框怎麼把資料交給內層

- **用網址參數**，不是 postMessage。`/pe/` 讀 `?url=`；`mode=yt` 時原樣轉交給 `/ap/?url=`，`/ap/`（`gimy-ap.js`）再讀 `url` 參數交給 hls.js。
- `/pe/` 本身不呼叫任何 API（`mode=yt` 時）。只有解析線路（`qs/jd/lb/jx`）會呼叫 `/ap/<mode>/api.php?url=…`，回應 `{"code":200,"url":"https://…m3u8","type":"hls"}`。
- postMessage 只用在附屬功能（實錄到的訊息格式與原始碼一致）：
  - 主頁 → `/pe/`：`{source:'gimy-pe-host', type:'switch'|'prefetch'|'ping'|'lines'|'next'}`（換播放器引擎、預載、線路清單、下一集網址）
  - `/pe/` → 主頁：`{source:'gimy-pe', version:1, type:'ready'|'need-lines'|'line'|'error'|'next'}`
  - `/ap/` → 上層：`{source:'gimy-yt-player', version:2, type:'source-blocked'|'web-fullscreen'|'volume-memory-*'}`；`source-blocked` 會讓網站自動換下一條線路（最多 3 次）。

## 3. m3u8 本身

所有 43 條線路的詳細結果都在 `tools/extract_stream.py --verify` 的輸出裡。整理如下：

| 線路主機（例） | 入口 | 分段網域 | 格式 | token | 廣告 |
|---|---|---|---|---|---|
| `jimaoys94.com/…/smart.m3u8`、`jimaoys92.com` | 直接是 media playlist | `super.ffzy-online6.com`（劇集）、`xgplay17.dibgrt.com`（動漫）——會轉到別家 CDN | TS | 無 | 未發現 |
| `svip.czzyplay.com/play/<id>/e<集>/index.m3u8` | 302 → `v-cz-tpmsg0_<固定字串>.m3u8`（media） | `xgplay17.dibgrt.com` | TS | 分段有 `?hash=<64 hex>`，但伺服器**不檢查**（拿掉或改掉都 206）；302 目標每次都一樣 | 每 5 段一個 DISCONTINUITY（切片造成） |
| `vip.dytt-kan.com`、`play.dyttzyv.com`、`svip.dyttplay1.com` | master → `3000k/hls/mixed.m3u8` | 同主機 | TS | 無（dyttplay1 有不檢查的 `hash`） | **有**：插入 19.07 s + 17.47 s 的片段組，不同影片都一樣 |
| `cdn.yzzy30-play.com`、`cdn.yzzy27-play.com`、`player.yzzy*-play.*` | master → media | 同主機 | TS | 無 | **有**：插入 16.47 s + 17.67 s 的片段組 |
| `play.modujx17.com` | master → media（含 `#EXT-X-KEY:METHOD=NONE`） | 正片 `bf.modujx17.com`，廣告 `play.modujx17.com/20261119/scO5af3x/…` | TS（Content-Type 是 `application/octet-stream`） | 無 | **有**：每個廣告 17.64 s，路徑固定是 `/20261119/scO5af3x/10137kb/hls/`，跨影片相同，可用路徑過濾 |
| `svip.ryiplay18.com`、`svip.ryplay14.com`、`cdn.ryplay12.com` | master → media | 同主機 | TS | 無 | 大量 DISCONTINUITY（每 5 段），總長比無廣告線路多約 19 s |
| `svip.xgplay17.com`／`xgplay20` | master 302 → `xgplay17.dibgrt.com` | `xgplay*.dibgrt.com` | TS | 不檢查的 `hash` | 大量 DISCONTINUITY |
| `v15.yaaabc.com`、`v14.yaaabc.com` | master → `2000k_1080/hls/index.m3u8` | `snv15.tscjzy.com` + `yyv15.qwe132456.cc`（同路徑分流） | TS | 無 | 總長多 29–44 s，可能有廣告，未確認 |
| `svip.jijiplay6.com`、`svip.jijiplay18.com` | master → media | 同主機 | TS | 無 | **無**（總長等於基準） |
| `v8.ppqrrs.com` 等 | master → media | `v8.adfg8.vip` | TS | 無 | **無** |
| `tyyszywvod2.com` | 直接是 media playlist | 同主機 | TS | 無 | **無** |
| `qsvip-…`（解析線路）→ `aws.shenhua7.vip/data/telegram/…m3u8` | media（`EXT-X-TARGETDURATION:15`） | 同主機，分段網址**沒有副檔名**：`/tg/22/BQAC…?verify=…` | TS（有 ID3 資料流） | **有**：m3u8 與每個分段都帶 `verify=<簽發 unix 時間>-<簽章>`，竄改 → 403 | 未發現 |

- **master 或 media**：大多數是 master，而且只有**一個** variant（1080p 或 720p），沒有多碼率可選。jimaoys、tyyszywvod、czzyplay、qsvip 直接是 media playlist。
- **加密**：都沒有 AES（modujx17 只寫了 `METHOD=NONE`）。分段全是 MPEG-TS（開頭 `0x47`），沒有 fMP4。
- **token／過期時間**：
  - 一般線路（`mode=yt`）**沒有會過期的 token**。`hash` 參數只是裝飾。
  - qsvip 的 `verify` 時間戳是**簽發時間**，不是過期時間（剛拿到的值等於當下時間）。實測簽發 19 分鐘後 m3u8 和分段都仍然有效，真正的期限未測出；m3u8 回應是 `Cache-Control: public, max-age=31536000, immutable`。App 應在播放失敗（403）時重新解析。
  - 範例檔 `m3u8_media_qsvip.m3u8` 和 `attzy_ap_qs_api.json` 裡的簽章簽發於 2026-12-07 13:25 UTC，之後可能失效，只能拿來測解析邏輯。
- **廣告**：插在 m3u8 裡的廣告會用 `#EXT-X-DISCONTINUITY` 前後包住，但「有 DISCONTINUITY」不等於有廣告（czzyplay、ryplay、xgplay 每 5 段就插一個）。比較可靠的判斷方式：
  - modujx17：分段路徑和正片不同（`/20261119/scO5af3x/`）。
  - dytt／yzzy：固定時長的短片段組（約 16–20 s），跨影片一致。
  - 無廣告線路：jijiplay、ppqrrs（adfg8.vip）、tyyszywvod、jimaoys。

## 4. 需要哪些標頭

用 curl 對 m3u8 和第一個分段測試（`-r 0-1023`）：

| 請求 | 不帶任何 UA（`-H "User-Agent:"`） | curl 預設 UA | 只帶 Chrome UA | Chrome UA + `Referer: https://v.attzy.com/` |
|---|---|---|---|---|
| `vip.dytt-kan.com` m3u8 | **403** | 200 | 200 | 200 |
| `vip.dytt-kan.com` 第一個 `.ts` | **403**（text/html） | 206 video/mp2t | 206 | 206 |
| `svip.jijiplay6.com` m3u8 | **403** | 200 | 200 | 200 |
| `svip.xgplay17.com` m3u8 | **403** | 200 | 200 | 200 |
| `play.dyttzyv.com`、`svip.dyttplay1.com`、`svip.xgplay20.com` m3u8 | **403** | — | 200 | 200 |
| `jimaoys94.com` m3u8 | 200 | 200 | 200 | 200 |
| `xgplay17.dibgrt.com` `.ts`（czzyplay） | 206 | 206 | 206 | 206 |
| `super.ffzy-online6.com` `.ts`（jimaoys） | 206 | 206 | 206 | 206 |
| `aws.shenhua7.vip` m3u8（qsvip） | 200 | — | 200 | — |

另外用 `Mozilla/5.0`、`Dalvik/2.1.0 (Linux; U; Android 14; …)`（HttpURLConnection 的預設值）、Android WebView UA、`ExoPlayerLib/1.5.0` 測 4 個主機，**全部 200**。

結論：**只要有 User-Agent 就好，內容不限；Referer、Origin、cookie 都不需要。** 播放器實際上本來就不送 Referer（`/ap/` 設了 `no-referrer`）。App 建議統一送 WebView 的 UA，讓網站看到的是同一個客戶端。

## 5. 線路和集數

**一個播放頁 HTML 拿不到所有線路與每一集的播放資訊。**

- HTML 只有：
  - **一份**集數列表 `.episodes-grid a`（每集／每個版本一個 `/watch/<代碼>`，`a.active` 是這一集）。劇集是「第 1 集…第 26 集」，電影是版本（「HD中字」「英语」「TC」）。
  - `.updown a[data-step=next]`（下一集；最後一集時是空的）。
  - **沒有線路名稱、沒有影片網址**。
- 線路來自 API，而且是**每一集各自查詢**：`/api.php/pk/q` 只回傳「這一集」在各線路上的網址。要拿到「每條線路每一集」需要每集 1 個頁面 + 1 個 API 請求（`--deep` 對 26 集的劇共 53 個請求）。
- **線路名稱不存在**：網站介面只顯示「線路 1、線路 2…」（API 順序）。`s`（sid）是穩定的來源 ID，可以拿來記住使用者選的線路。
- **`n` 是線路自己的集數索引，不一定等於頁面的集數**：《兩京十五日》sid 11（yaaabc）缺第 13、14 集，所以第 15 集起 `n` 都少 2（第 26 集頁面回 `n=24`）。用網址的上傳日期和片長比對，確認拿到的**是正確的那一集**——API 是依集名配對的，`n` 不能拿來判斷對錯。
- 電影的不同版本在不同線路上：「HD中字」有 7 條（sid 2, 11, 3, 6, 8, 9, 10），「英语」只有 sid 7，「TC」有 sid 4, 1, 5。
- 劇集不同集數的線路組合也會不同（缺集的線路在那一集不會出現在 `l[]`）。

### 換線路時網頁做了什麼

實錄：點「換線路」→ 選一條 → 主頁網址**不變**，`#player-frame` 裡的 iframe 被設成新的 `/pe/?…&url=<新線路的 m3u8>&…`（其他參數相同），整個 `/pe/`、`/ap/` 重新載入。

原始碼（`player-engine.js`）：
- `choose(sid)` → `keep(sid)` 把 `{<vod>: [sid, 時間]}` 存進 `localStorage['gimy-pk-line']`（24 小時內有效，下一集沿用）→ `play(line)` → `swap()` 換 iframe `src`。
- 打開選單時會對每條 `mode=yt` 的線路 `fetch(m3u8)` 測速，顯示「1080P · 順暢」之類的標籤（實錄：開選單瞬間同時發出 11 個 m3u8 請求，`credentials:'omit'`、`referrerPolicy:'no-referrer'`）。
- 播放失敗（`/ap/` 送出 `source-blocked`，或 `/pe/` 送出 `error`）時會自動換下一條線路，最多 3 次。

## 6. Cloudflare

curl 不帶 cookie，三種 UA：

| 網址 | 不帶 UA | 桌面 Chrome UA | Android WebView UA |
|---|---|---|---|
| `https://gmtv.app/` | 200 | 200 | 200 |
| `https://gmtv.app/watch/RPfNj5LuiNO` | 200 | 200 | 200 |
| `https://gmtv.app/api.php/pk/q?k=…` | 200 | 200 | 200 |
| `https://v.attzy.com/pe/?…` | **404「Aw, Snap!」** | 200 | 200 |
| `https://v.attzy.com/ap/?url=…` | **404「Aw, Snap!」** | 200 | 200 |
| `https://gmtv.app/search/-------------.html?wd=test`（參考） | 403 `cf-mitigated: challenge` | 403 challenge | 403 challenge |

- 播放需要的頁面**都沒有** Cloudflare challenge，所以不需要 `cf_clearance`。本次沒有取得也沒有使用 `cf_clearance`，「帶 cookie 能否通過」沒有測試的必要。
- `v.attzy.com` 的「Aw, Snap!」404 是站方自己的過濾（UA 為空或含 `HeadlessChrome` 時觸發），不是 Cloudflare challenge。
- 只有搜尋頁有 Cloudflare 真人驗證，跟播放無關（README 已記錄）。

## 7. 不用解析的備案：在 WebView 裡攔截

- **m3u8 會在頁面載入後自動請求，不需要按播放**：`/ap/` 建立 ArtPlayer 時（`autoplay:false`）就呼叫 `hls.loadSource(url)`，hls.js 預設 `autoStartLoad:true`，所以會立刻抓 master/media playlist 和前幾個分段。Android 不是 iOS，`preferNativeHls()` 會回傳 false，走 hls.js 的 XHR，`shouldInterceptRequest` 看得到這些請求。（這點是從原始碼得知；headless 實測時 `/pe/` 被擋，沒錄到 `/ap/` 的請求。）
- **更乾淨的攔截點是 `/pe/` 的 iframe 導覽本身**：`https://v.attzy.com/pe/?…&url=<m3u8>&key=…&next=…&title=…` 這個子框架請求會經過 `shouldInterceptRequest`，而且比 hls.js 的請求更早出現。直接從 `url` 參數就能拿到 m3u8，不必猜哪個 `.m3u8` 才是正片。
- 要注意的干擾：使用者打開「換線路」選單時，主頁會同時對**所有**線路的 m3u8 發出測速請求；只攔 `.m3u8` 會誤判。解析線路（`mode=qs`）的 `/pe/` 參數是 `qsvip-…` 而不是 m3u8，要等 `/ap/qs/api.php` 的回應或 hls.js 的請求。
- App 的 WebView 已經把 UA 改成一般 Chrome（去掉 `; wv`），`v.attzy.com` 會放行，而且 `MainActivity` 已經有 `shouldInterceptRequest`，可以直接掛上去。
- **評估**：可行，但比純 HTTP 慢（要等 WebView 跑完網站 JS）、會載入廣告，也依賴網站的 iframe 結構。建議只當備案（例如 API 格式改變時）。

---

## 建議的 App 實作（Kotlin）

1. 攔截 WebView 導航到 `https://gmtv.app/watch/<代碼>`（或在播放頁注入按鈕），改由原生流程處理。
2. OkHttp `GET` 播放頁（用 WebView 的 UA，可共用 WebView 的 cookie，但不需要），Jsoup 解析：
   - `#player-frame` 的 `data-pk`、`data-ep`、`data-pic`
   - `h1.watch-title a` 標題、`.episodes-grid a`（`a.active`）、`.updown a[data-step=next]`
3. `GET /api.php/pk/q?k=<pk>`。403 → 重抓播放頁一次；404 → 顯示「找不到這一集」。
4. 依 `l[]` 順序當作線路 1…N，記住使用者選的 `s`（sid），下一集優先用同一個 sid（網站的做法）。
5. 解析線路：`mode_of(u)` 規則與 `player-engine.js` 的 `modeOf()` 相同。`qs/jd/lb/jx` → `GET https://v.attzy.com/ap/<mode>/api.php?url=<u>`（要帶 UA），取 `url`；`ns` 不支援，跳過。
6. ExoPlayer：
   ```kotlin
   val http = DefaultHttpDataSource.Factory()
       .setUserAgent(webViewUserAgent)          // 必填：不帶 UA 會 403
       .setAllowCrossProtocolRedirects(true)    // czzyplay / xgplay 會 302
   val source = HlsMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(streamUrl))
   ```
   ExoPlayer 依內容判斷分段格式，qsvip 那種沒有副檔名的分段沒有問題（FFmpeg 才需要 `extension_picky=0`）。
7. 播放錯誤（HTTP 403/404、解析失敗）→ 自動換下一條線路（網站最多換 3 次）。qsvip 線路遇到 403 先重新解析一次再換線。
8. 播完 → 用 `next_page_url` 走同樣的流程。

## 風險

- **網站改版**：`data-pk`／`/api.php/pk/q` 是近期才改的機制（`player-engine.js` 裡還留著舊的 `#gpe-lines`、`.route-chip[data-route-switch]` MacCMS 寫法），之後可能再改。App 應在解析失敗時退回 WebView 播放。
- **PK 金鑰的期限不明**：同一集的 PK 至少 33 分鐘不變，可能每天輪換。播放頁不要快取太久；API 回 403 就重抓頁面。
- **UA 過濾**：`v.attzy.com` 和部分 CDN 會擋沒有 UA 的請求，`v.attzy.com` 還會擋 `HeadlessChrome`。之後可能擴大到其他 UA；用 WebView 的 UA 最保險。
- **qsvip 簽章**：期限未知（至少 19 分鐘），長片中途可能失效。
- **廣告片段**：dytt、yzzy、modujx17 等線路有插入的廣告，ExoPlayer 會照播。若要過濾，需要自己改寫 media playlist（依路徑或片段時長判斷），會增加維護成本；比較簡單的做法是把無廣告線路排前面。
- **線路品質**：CDN 偶爾會斷線（實測有幾次 ConnectionError，重試就好），網站本身也靠「自動換線」處理。
- **同一集在不同線路的內容可能不同**：《泥麵人》的 jijiplay 線路（sid 6）片長 4045 秒，其他線路都在 6200–6640 秒之間，可能是不同剪輯版本或不完整的檔案。播放器無法自動判斷，只能讓使用者換線。
- **`jimaoys*.com/…/smart.m3u8`** 會把分段轉到其他 CDN，同一個網址兩次探測拿到的解析度不同（1280×536 與 1728×720），可能每次回傳不同來源。

---

## 驗證腳本 `tools/extract_stream.py`

只用 Python 標準函式庫，流程和上面的 Kotlin 建議一一對應。

```
python tools/extract_stream.py https://gmtv.app/watch/RPfNj5LuiNO            # 基本：頁面 + API + 解析線路
python tools/extract_stream.py <url> --verify          # 每條線路抓播放清單 + 第一個分段
python tools/extract_stream.py <url> --verify --probe  # 另外用 ffprobe（或 PyAV）探測目前線路
python tools/extract_stream.py <url> --deep            # 逐集查詢每條線路（每集 2 個請求）
python tools/extract_stream.py <url> -v                # 在 stderr 印出每個 HTTP 請求
```

輸出（節錄）：
```json
{
  "title": "兩京十五日",
  "episode": "第 1 集",
  "page_url": "https://gmtv.app/watch/RPfNj5LuiNO",
  "vod_id": 932037,
  "episode_index": 1,
  "lines": [
    {"name": "線路 1", "sid": 6, "nid": 1, "mode": "yt",
     "raw_url": "https://jimaoys94.com/public/playback/6a7a…/smart.m3u8",
     "stream_url": "https://jimaoys94.com/public/playback/6a7a…/smart.m3u8",
     "episodes": [{"name": "第 1 集", "page_url": "https://gmtv.app/watch/RPfNj5LuiNO"}, …]},
    {"name": "線路 4", "sid": 2, "nid": 1, "mode": "qs",
     "raw_url": "qsvip-DX9k…",
     "stream_url": "https://aws.shenhua7.vip/data/telegram/2026-11-20/200483334_96a3be3c.m3u8?verify=…"}
  ],
  "current": {"line": "線路 1", "sid": 6,
              "stream_url": "https://jimaoys94.com/public/playback/6a7a…/smart.m3u8",
              "headers": {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) …"}},
  "next_page_url": "https://gmtv.app/watch/u6r0zX2yJRH"
}
```

- `lines[].episodes`：不加 `--deep` 時，是頁面上的共用集數列表；加 `--deep` 時，每集多了 `available`、`nid`、`stream_url`（解析線路只標 `mode`，因為簽章會過期，要播放時再解析），也會列出只在其他集／版本出現的 sid。
- `current`：網站預設的線路（API 順序第一條能用的）。加 `--verify` 時，會跳過驗證失敗的線路。
- `lines[].note`：解析失敗原因，或「線路自有集數索引」的提示（不是錯誤）。

### 實測結果（2026-12-07）

| 頁面 | 線路 | `--verify` 通過 | 目前線路 | FFmpeg 探測 | 請求數 |
|---|---|---|---|---|---|
| 《兩京十五日》第 1 集 | 12 | 12/12 | 線路 1（jimaoys94） | hls，h264 1920×1080 + aac，2767 s | 35 |
| 《兩京十五日》第 26 集 | 12 | 12/12 | 線路 1（jimaoys94） | hls，h264 1920×1080 + aac，2754 s | 35 |
| 《泥麵人》HD中字 | 7 | 7/7 | 線路 1（dyttzyv） | hls，h264 1920×1080 + aac，6581 s | 24 |
| 《擇日飛昇》第 1 集 | 12 | 12/12 | 線路 1（jimaoys92） | hls，h264 + aac，1488 s | 35 |

另外對 qsvip（需 `extension_picky=0`）、modujx17、ryiplay18 線路單獨跑 FFmpeg，都能讀出 h264 1920×1080 + aac。本機沒有 ffprobe，探測是用 PyAV 19.0.2（內含 FFmpeg）在獨立 venv 裡執行的。

---

## 範例檔 `app/src/test/resources/gmtv/`

全部是 2026-12-07 不帶 cookie、匿名抓取的原始回應，沒有登入資訊或個人資料，所以不需要 `REDACTED`（HTML 裡唯一提到 `user_id` 的地方，是一段檢查 `document.cookie` 的 script，不含資料）。

| 檔案 | 內容 |
|---|---|
| `watch_drama_ep01.html` | 《兩京十五日》第 1 集播放頁 `/watch/RPfNj5LuiNO`（26 集、有下一集） |
| `api_pk_q_drama_ep01.json` | 上面那頁 `data-pk` 對應的 `/api.php/pk/q` 回應（12 條線路，含 1 條 qsvip） |
| `watch_drama_ep26.html` | 同一部劇第 26 集 `/watch/LlLKxiczV8c`（最後一集，`.updown` 沒有下一集） |
| `api_pk_q_drama_ep26.json` | 第 26 集的 API 回應；sid 11 的 `n` 是 24（線路自有索引的例子） |
| `watch_movie_hd.html` | 電影《泥麵人》「HD中字」版 `/watch/tTFTpSv9Cfr`（集數列表其實是 3 個版本，沒有下一集） |
| `api_pk_q_movie_hd.json` | 電影的 API 回應（7 條線路） |
| `watch_anime_ep01.html` | 動漫《擇日飛昇》第 1 集 `/watch/0EJkQ57We9w` |
| `api_pk_q_anime_ep01.json` | 動漫的 API 回應（12 條線路） |
| `api_pk_q_invalid_403.json` | 用無效金鑰呼叫 API 的回應 `{"c":403}`（HTTP 403） |
| `attzy_pe.html` | `v.attzy.com/pe/` 外框 HTML（只載入 `./app.js`） |
| `attzy_ap.html` | `v.attzy.com/ap/` ArtPlayer 頁 HTML（`no-referrer`、hls.js 1.7.3、`gimy-ap.js`） |
| `attzy_blocked_no_ua_404.html` | 不帶 UA 時 `v.attzy.com` 回的偽裝 404「Aw, Snap!」頁（可用來偵測被擋） |
| `attzy_ap_qs_api.json` | `/ap/qs/api.php?url=qsvip-…` 解析線路的回應；`verify` 簽發於 2026-12-07 13:25 UTC |
| `m3u8_master_dytt.m3u8` | master playlist（`vip.dytt-kan.com/20261120/15524_d12e9ce9/index.m3u8`，單一 variant、相對路徑、檔尾沒有換行，照原樣保存） |
| `m3u8_media_modujx_with_ads.m3u8` | media playlist（`play.modujx17.com/20260723/wsxvd0K3/2322kb/hls/index.m3u8`）：正片在 `bf.modujx17.com`（絕對網址），兩段廣告是 `/20261119/scO5af3x/…`（根目錄相對路徑），各 6 段：第一段在中間，前後都有 `#EXT-X-DISCONTINUITY`；第二段在結尾，前面有 `#EXT-X-DISCONTINUITY` + `#EXT-X-KEY:METHOD=NONE`，後面直接是 `#EXT-X-ENDLIST` |
| `m3u8_media_qsvip.m3u8` | qsvip 解析出來的 media playlist（`aws.shenhua7.vip`）：分段沒有副檔名、每段帶 `verify` 簽章（2026-12-07 13:25 UTC 簽發，之後可能失效） |
