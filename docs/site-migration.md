# gmtv.app → gimy.as 搬家調查

2026-12-28 實測。對照基準是 [browse-research.md](browse-research.md) 和 [stream-research.md](stream-research.md)（2026-12-07 的 gmtv.app）。
這次只做調查，沒有改 App 程式。範例檔在 `app/src/test/resources/gimy/`（見[文末](#範例檔)）。

## 總結

- **gimy.as 是 gmtv.app 的新網址，同一個經營者、同一個資料庫。** 舊站自己的程式會跳出搬家公告，指名 `gimy.as`。沒有發現仿冒站的跡象，但有幾點要留意（見第 1 節）。
- **不能只換網域。** 後端（網址規則、線路 API、影片 id）幾乎沒變，前端模板整套重寫。只改 `SITE` 的話：
  - 排行、篩選選項、簡介、影片資訊、同類推薦會變空白
  - `vodId` 讀不到，連帶影響最愛、紀錄、線路記憶
- **`/watch/<代碼>` 全部換新。** 舊代碼在新站是 404，App 裡已存的最愛和紀錄要用 vod id 轉換。
- **線路 API 格式相同**，每條線路多了名稱 `m`。播放器網域仍是 `v.attzy.com`。
- **Cloudflare 規則相同**：只有搜尋和帶 `wd` 的請求要驗證。
- **新站的影片頁沒有廣告程式**，舊站有兩支。
- **登入只有 Google 能用**，沒有帳號密碼，登入頁也沒有驗證碼。收藏和觀看紀錄有 JSON API 可讀。

---

## 1. 是不是同一個網站

### 證據

| 證據 | 內容 | 強度 |
|---|---|---|
| 舊站的搬家公告 | gmtv.app 每頁載入 `/template/gimytv/js/mig.js`，彈窗文字：「為提供更穩定的服務，現已升級遷移至新網址：gimy.as。您的帳號及相關資料不受影響，可直接在新網站登入使用，請您盡快收藏新網址！」 | 決定性 |
| 帳號資料互通 | 新網域 2026-12-12 才註冊，登入後卻看得到更早之前的加入日期、收藏和觀看紀錄 | 決定性 |
| 影片 id 相同 | 《兩京十五日》在兩站都是 vod `932037` | 強 |
| 線路 API 回應 | 同一集的 12 條線路，`s`、`n`、`u` 和順序完全相同，新站只多 `m`、`h` | 強 |
| DNS | 兩站都用 `agustin.ns.cloudflare.com` + `coraline.ns.cloudflare.com`，註冊商都是 Dynadot | 強（同一組 NS 通常是同一個 Cloudflare 帳號） |
| 共用資源 | 圖床 `imgs/img.1777cdn.com`、播放器 `v.attzy.com`（連參數 `v=nmksxsn` 都一樣）、分類 id、robots.txt 規則 | 中 |

證據的方向很重要：公告是**舊站指向新站**。仿冒站可以抄內容，但改不了 gmtv.app 的程式，也拿不到會員資料。

### 公告什麼時候會出現

`mig.js` 的條件（原始檔存成 `gmtv_mig_notice.js`）：

- 只對**手機／平板**顯示。桌面瀏覽器看不到，所以用電腦開舊站會以為沒有公告。
- UA 含 `GimyTVApp`、`TV`、`BRAVIA`、`AFT*`、`SHIELD` 等字樣時不顯示。
- `/user`、`/app` 開頭的頁面不顯示；關掉後 3 小時內不再出現（`localStorage['gm_mig_skip']`）。
- 會先確認 `https://gimy.as/apple-touch-icon.png` 載得到才跳出。
- 按「前往新站」只會到新站首頁。程式裡有跳到同一集的寫法（`/ep/<vod>-<sid>-<nid>.html`），但開關 `SAME=0`，目前關閉。

調查時舊站仍正常運作，沒有自動轉址，也沒有公布關站日期。

### 仿冒跡象檢查

**沒有發現**：要求輸入密碼、付款或下載檔案的頁面、竄改過的播放來源、可疑的轉址。Google 登入會導向真正的 `accounts.google.com`，回呼網址是 `https://gimy.as/user/googlecb`。

**要留意的地方**（不是仿冒證據）：

- **網域很新**：2026-12-12 註冊，調查時才 16 天，只註冊一年。
- **外部查不到佐證**：搜尋引擎沒有任何提到 gimy.as 的公開資料。結論完全來自舊站公告和技術比對。
- **同名網域很多**：gimy.video、gimy.la、gimytv.com、gimys.app、gimy.ai 等。這次只確認 gimy.as 和 gmtv.app 的關係，其他沒有查。
- **沒有「官方」可言**：這類盜版索引站沒有公開的經營者。能證明的是「和 gmtv.app 同一家」，不是「可信任」。
- **登入 cookie 保護很弱**：見第 4 節。
- **新站會趕走架在其他網域的複製品**：`app.js` 檢查 `location.hostname`，不是 `gimy.as` 就轉到 `https://gimy.news`；`watch.js` 則直接不執行。沒有調查 gimy.news。

---

## 2. 與舊站的差異

### 總表

| 項目 | gmtv.app | gimy.as | 對 App 的影響 |
|---|---|---|---|
| 模板 | `/template/gimytv/` | `/template/gimy/`（全新） | 選擇器大多要改 |
| 首頁區塊 | 5 區 × 18 | 相同 | 無 |
| 分類、篩選網址 | `/type/…`、`/show/…` | 相同 | 無 |
| 影片代碼 | `/watch/RPfNj5LuiNO` | `/watch/ysUl8ccc9Qi`（同一集） | **已存的網址全部失效** |
| 超過最後一頁 | 200 + 空清單 | **404** | 要處理 404 |
| 線路 API | `/api.php/pk/q?k=` | 相同，多 `m`、`h` | 相容 |
| 播放器 | `v.attzy.com` | 相同 | 無 |
| 搜尋驗證 | Managed Challenge | 相同 | cookie 網域改成 `.gimy.as` |
| 影片頁廣告 | `ads.superad.cc`、`mt11.js` | 無 | 無 |

### 卡片（首頁、分類、篩選）

連結從海報移到標題，`a.card__thumb` 變成 `div.card__thumb`：

```html
<article class="card card--c2">
  <div class="card__thumb">
    <img src="https://imgs.1777cdn.com/….webp" srcset="/pic/140/imgs/….webp 140w, /pic/240/imgs/….webp 240w, /pic/400/imgs/….webp 400w" alt="…">
    <span class="card__badge">更新至02</span>
  </div>
  <h3 class="card__title"><a href="/watch/gz3PROv0qF0">…</a></h3>
  <p class="card__meta">主演…</p>
</article>
```

- 新增縮圖服務 `/pic/<140|240|400>/<imgs|img>/<日期>/<檔名>.webp`，對應 `https://<imgs|img>.1777cdn.com/upload/vod/<日期>/<檔名>`。240 寬的實測約 15 KB，適合列表使用。
- 原圖可能是 `.gif`。

### 首頁、分類

- 首頁仍是 5 區（精選推薦、熱門電視劇、電影、動漫、綜藝），「更多」連結不變。「精選推薦」的 `h2` 現在是一般標題。
- 分類 id 沒變；38 從「AI漫劇」改名「AI短劇」。
- 第 1 頁仍是「熱播推薦」18 + 「最新更新」36（電影叫「最新上架」）。**第 2 頁起只剩「最新更新」**，舊站每一頁都有熱播推薦。
- 分頁一樣用 `nav.pager`、`span.current`、`a[rel=next]`。第 1 頁連結改成 `/type/13.html`。
- `/type/2-2.html`（電視劇沒有分頁）從「重複第 1 頁」變成 404。

### 篩選 `/show/`

網址 12 段格式不變，每頁 36 張。結構改了：

| | 舊 | 新 |
|---|---|---|
| 外框 | `section.filter-bar` | `nav.filter` |
| 列 | `.filter-row` | `.filter__row` |
| 標籤 | `.filter-label` | `.filter__label` |
| 選項 | `.filter-options a` | `.filter__options a`（目前選的仍是 `.active`） |
| 標題 | `.filter-bar__title > span` | `h1.page-title`（「電視劇 篩選」） |
| 清單 | 沒有 `section` | 在 `section.section` 裡，`h2` 是「篩選結果」 |
| 卡片副標 | `分類 · 年份` | **主演** |

電視劇和篩選頁有 4 列選項（類型、地區、年份、排序），子分類的 `/type/` 頁只有 3 列。

### 排行 `/label/top.html`

仍是 12 欄 × 25 名，class 全部改名：

| | 舊 | 新 |
|---|---|---|
| 欄 | `section.top-col#cat-13` | `section.rank__col#cat-13` |
| 欄標題 | `h2.top-col__title` | `h2.rank__title` |
| 項目 | `li.top-item` | `li.rank-item` |
| 名次 | `.top-item__rank` | `.rank-item__num` |
| 片名、連結 | `a.top-item__title` | `h3.rank-item__title a` |
| 狀態、主演 | `.top-item__status`、`.top-item__cast` | `.rank-item__status`、`.rank-item__cast` |

### 影片頁 `/watch/<代碼>`

| | 舊 | 新 |
|---|---|---|
| 影片／集數 id | `#player-frame[data-ep]` | `#player-frame[data-at]`（格式同樣是 `vod-sid-nid`） |
| 金鑰、海報 | `data-pk`、`data-pic` | 相同 |
| 新增屬性 | — | `data-name`（片名）、`data-episode`（集名）、`data-work`（作品網址） |
| 集數 | `.episodes-grid a` | 相同 |
| 上／下一集 | `a[data-step=prev/next]` | 相同；沒有時整個元素不存在 |
| 簡介 | `.yd-text` | `.synopsis__text` |
| 影片資訊 | `dl.yd-dl` | `dl.synopsis__list`（類別、年份、地區、狀態、導演、演員） |
| 推薦分頁 | `.rec-tabs [data-rec]` | 相同（猜你喜歡、本週熱播、同類推薦、最新更新） |
| 推薦清單 | `.recommend-list[data-rec-panel]` | `.rec-list[data-rec-panel]` |
| 推薦項目 | `a.recommend-item` | `div.rec`，連結是 `.rec__title a` |
| 推薦說明 | `.recommend-item__meta` | `.rec__meta`（兩行：類型＋地區、主演） |

**舊網址怎麼轉到新站**：

| 請求 | 結果 |
|---|---|
| `gimy.as/watch/<舊代碼>` | 404 |
| `gimy.as/watch/<vod id>` | 404（舊站是 410） |
| `gimy.as/vod/<vod id>.html` | 301 → `/watch/<新代碼>` |
| `gimy.as/ep/<vod>-<sid>-<nid>.html` | 301 → 該集的 `/watch/<新代碼>` |

App 的最愛和紀錄都用 vod id 當 key，用 `/vod/<id>.html` 就能換到新網址。要保留「看到第幾集」則用 `/ep/`。

### 搜尋

- 網址、14 段分頁格式、每頁 20 筆、5 秒頻率限制都相同。
- 結果項目仍是 `article.search-item`，但海報是 `div.search-item__thumb`，連結在 `h2.search-item__title a`。
- 標題從 `h1.search-summary` 改成 `h1.search-title`；隱藏的演員從 `.actor-extra` 改成 `.search-item__more`。
- 沒有結果仍是空的 `div.search-list`，沒有提示文字。
- 頻率限制頁換了版型（`main.jump`、`h1.jump__text`），標題文字相同，仍可用「請不要頻繁操作」判斷。
- 建議 API `/index.php/ajax/suggest` 回應格式相同，一樣需要先通過驗證。

### 線路 API

```
GET https://gimy.as/api.php/pk/q?k=<data-pk>
{"c":200,"k":"932037-1-1","l":[
  {"s":3,"n":1,"u":"https://vip.dytt-kan.com/…/index.m3u8","m":"天堂雲"},
  {"s":2,"n":1,"u":"qsvip-…","m":"藍光線路","h":1}, …]}
```

- `m` 是線路名稱（天堂雲、西瓜雲、清晰雲、暢快雲…）；`h:1` 表示 HD。
- **金鑰不能跨站使用**：同一集在兩站的 `data-pk` 不同，把新站的金鑰送給舊站會回 403。
- 金鑰無效一樣回 403 `{"c":403}`；網站的處理方式也相同（60 秒內最多重抓頁面一次）。
- 解析線路仍走 `https://v.attzy.com/ap/qs/api.php?url=`，實測可用。

線路實測（播放清單 + 第一個分段）：26 條中 22 條可用，其餘 4 條是測試電腦的網路問題，無法判斷。

| 影片 | 可用 | 無法判斷的線路 |
|---|---|---|
| 《兩京十五日》第 1 集 | 9/12 | `jimaoys94`（分段在 `v15.wsyzyts.vip`）、`v15.yaaabc.com`（分段在 `snv15.tscjzy.com`）、`v8.ppqrrs.com` |
| 動漫 vod 484965 第 1 集 | 11/11 | — |
| 電影 vod 939283 | 2/3 | `v15.yaaabc.com`（同上） |

- 這 4 條都是「憑證不受信任」。查過其中 `v15.wsyzyts.vip` 和 `v8.ppqrrs.com`：測試電腦的 DNS 把它們導到同一個 IP，和 Cloudflare DNS 查到的不同，應該是本地網路的攔截。
- `gghhij` 和 `yaaabc` 的播放清單會擋 Python（`extract_stream.py` 回報失敗，`yaaabc` 確認是 403），用 curl 帶簡單的 UA 就正常。看到腳本回報這兩家失敗時，不要當成線路壞掉。
- 《兩京十五日》的線路網址在兩站完全相同，所以那三條與搬家無關。

### 播放器網域

- 流程仍是 `/pe/?…&url=<m3u8>` → `/ap/?url=<m3u8>` → m3u8，瀏覽器實錄確認。只有 `parent`、`next` 參數換成 gimy.as。
- `mode=ns` 的線路會用 `https://player.aigm.tv/n/`。這次沒有遇到這類線路。

### Cloudflare

| 請求（不帶 cookie） | 結果 |
|---|---|
| 首頁、分類、篩選、排行、影片頁 | 200。6 個網址共 24 次請求沒有被擋；不帶 UA 開首頁也是 200 |
| `/api.php/pk/q`、`/index.php/ajax/data`（不帶 `wd`） | 200 |
| `/search/…`、`/index.php/ajax/suggest?wd=` | 403，`cf-mitigated: challenge` |

- 一般 Chrome（全新設定檔）開搜尋頁，約 **10 秒自動通過，不用點**，和舊站一樣。
- 通過後拿到 `cf_clearance`，網域是 `.gimy.as`。舊站的 cookie 不會送到新站，使用者換站後要重新驗證一次。
- 沒有重測「cookie + 相同 UA 用純 HTTP 抓」，也沒有在 Android WebView 上測。

### 廣告

| | gmtv.app | gimy.as |
|---|---|---|
| 影片頁 | `ads.superad.cc/www/delivery/asyncjs.php`、`mt11.js`（廣告載入器） | 沒有 |
| 側邊欄 | `nite.js` 在手機版插入「午夜版」成人站連結 | 沒有 |
| 影片內插播 | 部分線路有 | 相同（同一批線路） |

新站首頁和影片頁的實際請求只有自家網域、圖床、`v.attzy.com`、影片主機和 Cloudflare 統計，沒有任何廣告網域。這是桌面瀏覽器未登入時的結果；站方隨時可能加回來，App 的封鎖清單不用刪。

### 地區限制（新出現）

新站 CSS 有舊站沒有的規則：

```css
.geo-lock:not(.is-user) .auth-only{display:none !important}
```

`auth-only` 標在電影、美劇、海外劇、紀錄片。也就是頁面若帶有 `geo-lock`，**未登入的人會看不到這些分類**。
這次抓到的頁面都沒有 `geo-lock`，不知道哪些地區會觸發。隱藏是靠 CSS，HTML 裡內容還在，所以 App 解析 HTML 目前不受影響。

---

## 3. App 需要改的地方

只列清單，這次沒有動手。

| 檔案 | 要改的內容 |
|---|---|
| `browse/BrowseParser.kt` | `SITE`；排行、篩選、搜尋標題的選擇器。卡片的網址有 `a[href]` 後備，目前仍抓得到 |
| `player/Gmtv.kt` | `data-ep` → `data-at`；簡介、影片資訊、推薦的選擇器；可加讀線路名稱 `m` |
| `MainActivity.kt` | `HOME_URL`、`SEARCH_FALLBACK_URL`。允許網域用關鍵字 `gimy` 判斷，已涵蓋新站 |
| 最愛、紀錄 | 已存的 `gmtv.app/watch/…` 要用 vod id 轉成新網址 |
| 無限捲動 | 超過最後一頁會收到 404，應視為「沒有更多」 |
| `tools/*.py` | `SITE` 寫死 gmtv.app；`browse_extract.py` 對新站抓不到卡片網址、排行和篩選選項 |

建議讓解析器**同時支援兩種模板**：舊站還在運作，兩站的範例檔也都在測試資源裡，可以互相當備援。

---

## 4. 登入與帳號功能

登入由使用者自己在瀏覽器完成，之後只做讀取。**沒有**實際執行新增／刪除收藏、改暱稱、留言、登出；這些端點標為「原始碼」，是從 `watch.js`、`pages.js` 讀出來的，沒有驗證回應。

### 登入方式

| 項目 | 結果 |
|---|---|
| 登入頁 | `https://gimy.as/user/login.html` |
| Google | 唯一能用的方式 |
| 微信、QQ | 只有圖示，是沒有連結的 `<span aria-hidden>`。舊站也一樣 |
| 帳號密碼、註冊 | 沒有 |
| 驗證碼 | 登入頁沒有，也沒有 Cloudflare 驗證。Google 自己可能要求兩步驟驗證 |

流程是標準 OAuth 授權碼：

```
GET /user/google.html
 → 302 https://accounts.google.com/o/oauth2/v2/auth
       ?redirect_uri=https://gimy.as/user/googlecb&response_type=code
       &scope=openid email profile&prompt=select_account&state=<一次性>
 → 使用者在 Google 登入
 → /user/googlecb?code=…&state=… → 設定 cookie
```

網站會取得 Google 帳號的 email、名字和頭像，不會拿到密碼。

**對 App 的影響**：Google 禁止在嵌入式 WebView 裡登入（錯誤 `disallowed_useragent`）。App 的 WebView 已改用一般 Chrome 的 UA，可能不會被擋，但那等於規避 Google 的政策，帳號也可能被要求額外驗證。
如果改用系統瀏覽器（Custom Tabs），cookie 會留在瀏覽器裡，App 拿不到。**這點要先在實機上確認，再決定要不要做帳號同步。** 電視上用遙控器登入 Google 也很不方便。

### 登入狀態

cookie 名稱：`user_id`、`user_name`、`user_nick`、`user_check`、`group_id`、`group_name`（30 天），以及 `PHPSESSID`（瀏覽器關閉即失效）。

- **安全性很弱**：這些 cookie 都沒有 `HttpOnly`，也沒有 `Secure`。頁面上任何 JS 都讀得到，等同登入憑證。App 若要保存，請當成密碼處理，不要寫進 log。
- 前端用 `user_id > 0` 判斷是否登入，`<html>` 會加上 `is-user`。伺服器回的 HTML 不分登入與否，都是「登入」連結，由 JS 換成會員選單。
- 未登入時，會員頁和 `ajax_ulog` 都是 **302 到登入頁**，不是 JSON 錯誤。App 要關閉自動轉址或檢查 Content-Type。

### 功能與網址

| 功能 | 請求 | 回應 | 確認方式 |
|---|---|---|---|
| 個人資料 | `GET /user/index.html` | HTML：暱稱、email、帳號、加入年月、積分 | 實測 |
| 我的收藏 | `GET /user/favs.html` | HTML：`div.grid[data-records=2]` | 實測 |
| 觀看歷史 | `GET /user/plays.html` | HTML：`div.grid[data-records=4]` | 實測 |
| 收藏清單 | `POST /index.php/user/ajax_ulog`，`mid=1&type=2` | JSON | 實測 |
| 歷史清單 | 同上，`mid=1&type=4`，可加 `page`、`limit` | JSON | 實測 |
| 某片是否已收藏 | 同上，`mid=1&id=<vod>&type=2` | JSON，`list` 空的就是沒有 | 實測（未收藏的情況） |
| 加入收藏 | 同上，`ac=set&mid=1&id=<vod>&type=2` | — | 原始碼 |
| 寫入觀看紀錄 | 同上，`ac=set&mid=1&id=<vod>&type=4&sid=0&nid=0` | — | 原始碼 |
| 刪除收藏／紀錄 | `POST /index.php/user/ulog_del`，`ids=<ulog_id>&type=<2 或 4>` | `code==1` 成功 | 原始碼 |
| 改暱稱 | `POST /index.php/user_oauth/saveprofile`，`nick=` | `msg` | 原始碼 |
| 留言 | `POST /index.php/comment/activitysubmit`，`comment_mid=1`、`comment_rid=<vod>`、`comment_pid`、`comment_content`（最多 500 字） | `code` 1 成功、1003 未登入 | 原始碼 |
| 留言按讚 | `POST /index.php/comment/digg`，`id=<留言>&type=up/down` | 同上 | 原始碼 |
| 站方留言板 | `POST /gbook.html`，`gbook_content=` | `code` 1 成功、1003 未登入、1005 太頻繁 | 原始碼 |
| 登出 | `GET /user/logout.html` | — | 頁面連結 |

不用登入就能用：讀留言 `GET /index.php/comment/activity?rid=<vod>&page=1&sort=activity`（HTML 片段）、人氣 `GET /index.php/ajax/hits`、影片按讚 `POST /index.php/ajax/digg`（原始碼）。

網站的 POST 都帶 `Content-Type: application/x-www-form-urlencoded` 和 `X-Requested-With: XMLHttpRequest`。

### `ajax_ulog` 回應格式

```json
{"code":1,"msg":"數據列表","page":1,"pagecount":1,"limit":10,"total":1,
 "list":[{"ulog_id":1001,"user_id":1,"ulog_mid":1,"ulog_type":2,"ulog_rid":123456,
          "ulog_sid":0,"ulog_nid":0,"ulog_points":0,"ulog_time":1767225600,
          "data":{"id":123456,"name":"片名","pic":"https://imgs.1777cdn.com/…","link":"/watch/…",
                  "type":{"type_id":4,"type_name":"動漫","link":"/type/4.html"}},
          "user_name":null}]}
```

上面的值是假的，欄位和型別是實測的。`page`、`limit` 有效（`limit=3` 回 3 筆），預設 10 筆。

### 觀看紀錄的限制

**網站帳號沒有記錄看到第幾集或幾分幾秒。** 影片頁停留 15 秒或離開時才寫入，而且 `sid`、`nid` 固定送 0，只知道「看過這部」。
集數記在瀏覽器的 `localStorage['gmwk-last']`，片單記在 `gimy_history`，都不會同步。App 自己的續播紀錄比網站完整，同步帳號時不要拿網站的紀錄覆蓋。

---

## 範例檔

`app/src/test/resources/gimy/`，2026-12-28 抓取。除了下面註明的，都是不帶 cookie 的原始回應。

| 檔案 | 內容 |
|---|---|
| `watch_drama_ep01.html`、`watch_drama_ep26.html` | 《兩京十五日》第 1 集、最後一集（沒有下一集） |
| `watch_movie_hd.html`、`watch_anime.html` | 電影、動漫影片頁 |
| `api_pk_q_drama_ep01.json`、`api_pk_q_invalid_403.json` | 線路 API：12 條線路、無效金鑰 |
| `ajax_hits.json` | 人氣 API |
| `comment_activity.html` | 留言片段，只留 2 串；其他使用者的暱稱和內容已換掉 |
| `gmtv_mig_notice.js` | **舊站**的搬家公告程式 |
| `browse/home.html`、`browse/top.html` | 首頁、排行 |
| `browse/type_*.html` | 電視劇、電影、動漫第 1 頁；陸劇第 1、2、最後一頁；超過最後一頁的 404 |
| `browse/show_*.html` | 篩選第 1、2 頁、韓國 2025、沒有結果 |
| `browse/search_liangjing.html`、`search_ai_p1.html`、`search_ai_p2.html`、`search_empty.html`、`search_rate_limited.html` | 搜尋（通過驗證的瀏覽器抓的原始 HTML，未登入） |
| `browse/search_challenge_403.html` | Cloudflare 驗證頁，一次性 token 已換成 `REDACTED` |
| `browse/suggest_liangjing.json`、`browse/ajax_data_tid13.json` | 建議 API、清單 API |
| `user/login.html` | 登入頁 |
| `user/index.html`、`user/favs.html`、`user/plays.html` | 會員頁，已去識別化 |
| `user/ajax_ulog_empty.json` | 空清單的實際回應 |
| `user/ajax_ulog_favs_synthetic.json` | **人工製作**：欄位照實測，值是假的 |

會員頁的處理：暱稱、帳號、email、頭像字母、加入年月、積分、紀錄 id 都換成假值，收藏和歷史換成 3 部公開頁面上的影片。
Cloudflare 的 `data-cfemail` 是可以還原的 email 編碼，也已移除。存檔後用實際的 cookie 值和 email 比對過所有範例檔，沒有殘留。

## 尚未確認

- Android WebView 和電視上，新站的搜尋驗證能不能自動通過。
- App 內能不能完成 Google 登入。
- 寫入類端點的實際回應。
- `geo-lock` 在哪些地區觸發。
- 舊站什麼時候關閉或開始強制轉址。
