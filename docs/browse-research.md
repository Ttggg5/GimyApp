# gmtv.app 首頁／分類／搜尋：原生畫面調查

2026-12-07 實測。目的：第二階段把「首頁、分類、搜尋」改成原生畫面，這份文件整理各頁的網址、HTML 結構、
分頁方式，以及 Cloudflare 對搜尋的限制。範例檔在 `app/src/test/resources/gmtv/browse/`（見文末），
驗證腳本是 `tools/browse_extract.py`。

## 總結

- 首頁、分類、篩選、排行：**純 HTTP 就能抓**，不需要 cookie、不需要 Referer。連續抓 140 次（間隔 1～2 秒）全部 200，
  沒有被 Cloudflare 擋過。HTML 是伺服器直出，沒有 lazy-load，海報網址就在 `<img src>`。
- 所有清單頁共用同一個卡片模板 `article.card`；排行用 `li.top-item`；搜尋結果用 `article.search-item`。
- 手機 UA 和桌面 UA 拿到的 HTML **逐位元組相同**（含快取 MISS 的頁面），所以手機版和電視版可以共用一套解析。
- 搜尋：Cloudflare 規則看的是**路徑 `/search*` 或查詢字串裡有 `wd=`**，任何一個符合就是 Managed Challenge（403，
  `cf-mitigated: challenge`）。不是頻率限制：第一次就擋，間隔 10 秒連試 6 次也是 6 次都擋。
  網站的建議 API `/index.php/ajax/suggest` 也一樣被擋。**沒有找到不被擋、又能用關鍵字查的 API。**
- 一般使用者用正常的瀏覽器開搜尋頁：Turnstile 大約 **10 秒自動通過，不需要點**。通過後拿到 `cf_clearance`，
  用**完全相同的 UA** 加這個 cookie，純 HTTP 就能抓搜尋頁和建議 API。UA 差一個字就失效。
- 建議的 App 搜尋做法：OkHttp 帶 WebView 的 `cf_clearance` + 完全相同的 UA；遇到 403 challenge 時，
  開**看得到的** WebView 讓 Turnstile 跑完，再同步 cookie 重試。詳見[結論](#結論app-原生搜尋怎麼做)。

---

## 1. 首頁 `/`

### 區塊

首頁沒有輪播大圖（banner），也沒有 swiper／carousel。`main` 裡是一列分類捷徑 `nav.chips`，接著 5 個 `section.section`，
每個區塊 18 張卡片：

| # | 標題 `h2` | 「更多」`a.section__more` | 備註 |
|---|---|---|---|
| 1 | 精選推薦 | 無 | `h2` 是視覺隱藏（inline style `position:absolute;width:1px…`），但文字存在；沒有 `.section__head` |
| 2 | 熱門電視劇 | `/type/2.html` | |
| 3 | 熱門電影 | `/type/1.html` | `section` 多一個 class `auth-only`（見下） |
| 4 | 熱門動漫 | `/type/4.html` | |
| 5 | 熱門綜藝 | `/type/29.html` | |

`auth-only` 出現在「電影」「美劇」的連結與區塊上。CSS 和可讀的 JS 裡都找不到隱藏它的規則，未登入的桌面瀏覽器也照樣顯示。
目前不影響內容，但這表示網站之後可能讓電影只對登入者顯示，App 不要以此為前提。

### 卡片 `article.card`

```html
<article class="card card--c5">
  <a href="/watch/RPfNj5LuiNO" class="card__thumb" aria-label="兩京十五日">
    <img src="https://imgs.1777cdn.com/upload/vod/20261120-1/4c9a…80f.webp" alt="兩京十五日"
         loading="eager" fetchpriority="high" decoding="async" width="200" height="300" referrerpolicy="no-referrer">
    <span class="card__badge">全26集</span>
  </a>
  <a href="/watch/RPfNj5LuiNO" class="card__body">
    <h3 class="card__title">兩京十五日</h3>
    <p class="card__meta">成毅,林更新,姜珮瑤,…</p>
  </a>
</article>
```

- 連結：`a.card__thumb[href]` 與 `a.card__body[href]` 相同，都是 `/watch/<11 碼代碼>`。
- 海報：`img[src]`。**沒有** `data-src`／`srcset`；`loading="lazy"` 只是瀏覽器原生 lazy-load，網址已經在 `src`。
  網址主機是 `imgs.1777cdn.com`（新）或 `img.1777cdn.com`（舊），副檔名 `.webp` 或 `.jpg`。
  `imgfix.js` 只在載入失敗時重試 2 次（加 `?rt=1`），仍失敗換成 `/images/load_f.png`。
- 片名：`h3.card__title`。可能比 `aria-label` 長（例：`我的有罪之人 偽裝戀愛` vs `我的有罪之人`），用 `h3` 的文字。
- 角標：`span.card__badge`，自由文字，例如 `全26集`、`更新至12`、`更新第30集`、`12集全`、`已完結`、`HD`、
  `HD國語|粵語`、`更新至20261204(搶鮮版)`、`番綜05集全`。格式不一致，原樣顯示就好。
- `p.card__meta`：首頁與分類頁是**主演**（逗號分隔，可能很長）；篩選頁是 `<分類> · <年份>`（年份未知時是 `0`，例 `AI漫劇 · 0`）。
- `card--c0`～`card--c7` 只是佔位底色，無意義。
- 首頁卡片沒有年份。

## 2. 分類 `/type/<id>.html`

### 分類 id

| 頂層 | id | 子分類（id） |
|---|---|---|
| 電視劇 | 2 | 陸劇 13、韓劇 20、美劇 16、日劇 15、台劇 14、港劇 21、短劇 34、AI漫劇 38、海外劇 31、紀錄片 22 |
| 電影 | 1 | 劇情片 11、動作片 6、科幻片 9、喜劇片 7、恐怖片 10、愛情片 8、戰爭片 12、動畫電影 24 |
| 動漫 | 4 | 無 |
| 綜藝 | 29 | 無（排行頁另分「國內綜藝」`#cat-29a`／「國外綜藝」`#cat-29b`） |

側邊欄（`nav.sidebar a.sidebar__item`）列的是 2、1、4、29 和電視劇的子分類；電影的子分類只出現在 `/type/1.html` 的「類型」篩選列。

### 版面有兩種

| 頁面 | 區塊 | 分頁 |
|---|---|---|
| `/type/2.html`（電視劇） | 「熱播推薦」18 張 + 每個子分類一列（各 18 張，`a.section__more` → `/type/<子分類>.html`），共 11 個 `section.section` | **沒有** `.pager`。`/type/2-2.html` 回傳和第 1 頁一模一樣的內容 |
| `/type/1.html`、`/type/4.html`、`/type/29.html`、所有子分類 | 「熱播推薦」18 張 + 「最新上架」（動漫／綜藝叫「最新更新」）36 張 | `nav.pager` |

「熱播推薦」每一頁都一樣，翻頁只換第二個區塊。

### 分頁

- 網址：第 1 頁 `/type/13.html`，第 N 頁 `/type/13-N.html`（`/type/13-1.html` 也可以）。
- `.pager` HTML：

  ```html
  <nav class="pager" aria-label="分頁">
    <a href="/type/13-1.html" rel="prev">‹ 上一頁</a>
    <a href="/type/13-1.html">1</a>
    <span class="current">2</span>
    <a href="/type/13-3.html">3</a> … <a href="/type/13-5.html">5</a>
    <a href="/type/13-3.html" rel="next">下一頁 ›</a>
  </nav>
  ```

- 頁碼只顯示目前頁附近幾頁（第 1 頁顯示 1–5，之後約為目前頁 ±2～4），**沒有總頁數、沒有「最後一頁」連結**。
  判斷方式：**沒有 `a[rel=next]` 就是最後一頁**；不然用「下一頁」連結繼續載入（無限捲動）。
- 超過最後一頁不會 404：回 200，第二個區塊 `.grid` 是空的，`.pager` 只有「上一頁」和 1…最後一頁的頁碼，沒有 `span.current`。
  此時頁碼連結的最大值就是最後一頁。
- **子分類的 `/type/<id>-N.html` 只列最近上架的一小段**：陸劇只到第 6 頁、韓劇第 4 頁、動作片第 7 頁；
  頂層的 `/type/4-N.html` 則到第 461 頁。子分類要完整翻頁請改用篩選網址 `/show/<子分類id>-----------.html`
  （陸劇到第 300 頁，與 `ajax/data` 的 total 10794 ÷ 36 相符）。

### 篩選 `/show/…`

`/type/` 頁和 `/show/` 頁上方都有 `section.filter-bar`，裡面 4 列 `.filter-row`：`span.filter-label`（類型、地區、年份、排序）
+ `.filter-options a`（目前選的有 `class="active"`）。App 可以直接讀這些連結當篩選選項，不用自己拼網址。

網址是 MacCMS 標準格式，`-` 分隔 12 段：

```
/show/{id}-{area}-{by}-{class}-{lang}-{letter}-{level}-{order}-{page}-{state}-{tag}-{year}.html
         1     2     3      4      5       6       7       8      9      10     11     12
```

| 段 | 意義 | 網站用到的值 |
|---|---|---|
| 1 id | 分類 id | 上表的 id（頂層或子分類） |
| 2 area | 地區（URL 編碼的中文） | 電視劇：中國大陸、大陸、韓國、日本、台灣、香港、美國、歐美、泰國、英國、法國、新加坡、越南、其他；電影另有 內地；動漫／綜藝另有 中國、臺灣。每個分類的清單不同，以頁面上的連結為準 |
| 3 by | 排序 | `time`（按更新，預設）、`time_add`（按上架）、`hits_week`（週人氣）、`hits`（總人氣） |
| 4–8 | class、lang、letter、level、order | 網站沒提供選項，留空 |
| 9 page | 頁碼 | 空白 = 1 |
| 10–11 | state、tag | 留空 |
| 12 year | 年份 | 2026 … 2016（電影到 2018） |

例：`/show/2-%E9%9F%93%E5%9C%8B-hits---------2025.html` = 電視劇・韓國・總人氣・2025。
第 2 頁：`/show/2--------2---.html`（網站自己的連結會把頁碼放第 9 段，例 `/show/2-韓國-hits------2---2025.html`）。

篩選頁和分類頁不同：

- 只有一個 `.grid`（不在 `section.section` 裡），每頁 36 張，標題在 `h2.filter-bar__title > span`（例：「電視劇」，另有 `span.sub` 「篩選」）。
- 卡片的 `.card__meta` 是 `<分類> · <年份>`。
- 頁碼顯示目前頁 ±2。`/show/2-----------.html` 第 200 頁仍有「下一頁」；`/show/2--------5000---.html` 回 200、0 張、沒有 pager。
- 沒有結果：`.grid` 空的，`nav.pager` 也空的，沒有任何「找不到」的文字。

### 排行 `/label/top.html`

導覽列的「排行」（側邊欄叫「排行榜」）。一頁就是全部，沒有分頁。

```html
<div class="rank-chips"><a class="chip rank-chip" href="#cat-13">陸劇</a>…</div>
<div class="top-cols">
  <section class="top-col" id="cat-13">
    <h2 class="top-col__title">陸劇</h2>
    <ol class="top-list">
      <li class="top-item">
        <div class="top-item__rank">1</div>
        <a href="/watch/RPfNj5LuiNO" class="top-item__thumb" aria-label="兩京十五日"><img src="…webp" width="70" height="105" …></a>
        <div class="top-item__info">
          <a class="top-item__title" href="/watch/RPfNj5LuiNO">兩京十五日</a>
          <p class="top-item__status">全26集</p>
          <p class="top-item__cast">成毅,林更新,…</p>   <!-- 有些項目沒有這行 -->
        </div>
      </li>
```

12 欄，每欄 25 名：陸劇 13、韓劇 20、日劇 15、美劇 16（`auth-only`）、動漫 4、國內綜藝 29a、國外綜藝 29b、紀錄片 22、
港劇 21、台劇 14、短劇 34、電影 1（`auth-only`）。

## 3. 搜尋

### 網址與結果頁

- 第 1 頁：`/search/-------------.html?wd=<關鍵字>`（網站表單 `form.search` 送出的就是這個）。
- 第 N 頁：`/search/<URL 編碼關鍵字>----------N---.html`。14 段：
  `{wd}-{actor}-{area}-{by}-{class}-{director}-{lang}-{letter}-{level}-{order}-{page}-{state}-{tag}-{year}`，頁碼在第 11 段。
- 每頁 20 筆；`.pager` 格式同篩選頁（目前頁 ±2、`rel=prev/next`，沒有總頁數）。

結果卡片和清單頁不同：

```html
<div class="member">
  <h1 class="search-summary">關鍵字: <strong>「兩京」</strong> 相關的影片</h1>
  <div class="search-list">
    <article class="search-item">
      <a href="/watch/RPfNj5LuiNO" class="search-item__thumb" aria-label="兩京十五日">
        <img src="https://imgs.1777cdn.com/…webp" width="180" height="270" loading="lazy" referrerpolicy="no-referrer">
      </a>
      <div class="search-item__body">
        <h2 class="search-item__title"><a href="/watch/RPfNj5LuiNO">兩京十五日</a></h2>
        <p class="search-item__meta">陸劇 · 2026 · 中國大陸 · 全26集</p>
        <p class="search-item__meta">主演: 成毅、林更新…<span class="actor-extra">、陳數…</span></p>  <!-- 可能沒有 -->
        <p class="search-item__desc">劇情簡介…</p>                                              <!-- 可能沒有 -->
      </div>
    </article>
  </div>
  <nav class="pager">…</nav>   <!-- 只有一頁時沒有 -->
</div>
```

- 第一個 `.search-item__meta` 固定是 `分類 · 年份 · 地區 · 狀態`；沒有獨立的角標元素，**角標用最後一段**（`全26集`、`已完結`、`更新至HD`…）。
  地區可能有斜線（`加拿大 / 美國`）。
- **找不到結果**：`div.search-list` 是空的，沒有 pager，也沒有任何提示文字（標題仍是「搜尋:qzxqzxqzx - 劇迷 Gimy APP」）。
  App 要自己顯示「找不到」。

### 網站自己的搜尋頻率限制

通過 Cloudflare 之後，同一個 session 5 秒內再搜尋一次，回的是 **HTTP 200** 的另一個小頁面：

```html
<title>請不要頻繁操作，搜索時間間隔為5秒前</title> … <div class="jp-msg">請不要頻繁操作，搜索時間間隔為5秒前</div>
```

（2 秒後 `history.back()`。）這是 MacCMS 的 `search_timespan`。瀏覽器裡 gmtv.app 只有 `cf_clearance` 和 `PHPSESSID` 兩個 cookie，而只帶 `cf_clearance`、
間隔 1.4 秒的兩次 urllib 搜尋都正常回結果，所以推測限制是綁在 `PHPSESSID` session；App 若讓 OkHttp 保存 `PHPSESSID`，兩次搜尋要間隔 ≥ 5 秒。判斷方式：標題或內容含「請不要頻繁操作」。
第 2 頁以後是否也受限沒有特別測（網站本身是翻頁也走同一個入口；保守起見一樣隔 5 秒）。

### Cloudflare 驗證

**哪些請求會被擋**（純 HTTP，Android WebView 類 UA，不帶 cookie）：

| 請求 | 結果 |
|---|---|
| `/search/-------------.html?wd=…`、`/search/-------------.html`、`/search.html`、`/search/abc`（分頁網址） | 403 challenge |
| `/index.php/ajax/suggest?mid=1&wd=…`（MacCMS 建議 API） | 403 challenge |
| `/index.php/ajax/data?mid=1&wd=abc`、甚至 `…&wd=`（空值） | 403 challenge |
| `/index.php/vod/search.html?wd=…`、`/api.php/provide/vod/?ac=list&wd=…` | 403 challenge |
| `/index.php/ajax/data?mid=1&tid=13`（不帶 `wd`） | **200** JSON |
| `/`、`/type/…`、`/show/…`、`/label/top.html`、`/vod/<id>.html`、`/index.php` | 200（或 301） |

所以規則是「路徑以 `/search` 開頭，或查詢字串有 `wd`」。我沒有去試能不能用別的寫法繞過這個規則（例如 ThinkPHP 的 path 參數），
那等於繞過網站刻意設的驗證。

**是每次都擋，還是多次才擋？** 每次都擋。今天第一個搜尋請求就是 403；間隔 10 秒連續 6 次也 6/6 都是 403。
回應是 `cType: 'managed'`（Managed Challenge），`<title>Just a moment...</title>`（瀏覽器語系是中文時標題是「請稍候...」）。
另外 `/api.php/pk/q` 給錯的 key 也會 403，但那個**沒有** `cf-mitigated` 標頭，是播放 API 自己的錯誤（見 stream-research.md），判斷時要看標頭。

**有畫面的瀏覽器能不能自動通過？**（Windows，Edge 158，全新設定檔，每次都從乾淨狀態開始）

| 環境 | 結果 |
|---|---|
| 從命令列直接開 Edge 到搜尋網址（一般使用者的狀態，`navigator.webdriver = false`） | **約 10 秒自動通過，不需要點**。順序：`Just a moment...` → `請稍候...`（Turnstile「正在驗證…」）→ 搜尋結果頁 |
| 同一瀏覽器，通過後再搜尋其他關鍵字、翻第 2 頁、開建議 API | 都不再出現驗證，直接拿到結果 |
| Playwright 控制的 Edge（headed，`navigator.webdriver = true`） | 先轉約 3 秒，然後變成「驗證您是人類」**勾選框**，120 秒內不會自動通過；連續 3 個搜尋頁和建議 API 都一樣 |

也就是說自動通過與否取決於 Cloudflare 對瀏覽器環境的判斷；被當成自動化環境時會要求勾選。
Android WebView 的情況**沒有在這台電腦上測到**，要在實機上確認（見風險）。

**`cf_clearance` + 相同 UA 用純 HTTP 能不能抓？** 可以。

| 請求（Python urllib） | 結果 |
|---|---|
| 搜尋頁，`cf_clearance` + 與瀏覽器完全相同的 UA | 200，有結果 |
| 無結果的搜尋、建議 API，同上 | 200 |
| 同一個 cookie，但 UA 換成 Android Chrome | 403 challenge |
| 同一個 cookie，UA 只把 Edge／Chrome 版本號改一位數 | 403 challenge |
| 相同 UA，不帶 cookie | 403 challenge |

只需要 `cf_clearance` 一個 cookie（不需要 `PHPSESSID`、`__cf_bm`）。

**cookie 多久過期？** 瀏覽器裡 `cf_clearance` 的屬性：domain `.gmtv.app`、httpOnly、`SameSite=None`、**Expires = 1 年後**。
但 Cloudflare 實際的有效期由站方的 Challenge Passage 設定決定，和 cookie 屬性無關，所以我用同一個 cookie 定時重抓搜尋頁：

| 通過後經過 | 結果 |
|---|---|
| 2、5、10、15、20 分鐘 | 200 |
| 更久 | 測試持續中，結果補在這裡 |

App 不能依賴固定期限：遇到 403 `cf-mitigated: challenge` 就當成過期，重新驗證。

### 有沒有不被擋的搜尋方式？

- **搜尋框自動完成**：沒有。在首頁搜尋框逐字輸入，瀏覽器沒有發出任何請求（XHR／fetch 都沒有），只有按 Enter 才送出表單。
- **MacCMS 建議 API** `/index.php/ajax/suggest?mid=1&wd=<關鍵字>&limit=20`：存在，但被擋（帶 `wd`）。
  通過驗證後的回應（`suggest_liangjing.json`）：

  ```json
  {"code":1,"msg":"數據列表","page":1,"pagecount":0,"limit":20,"total":0,
   "list":[{"id":932037,"name":"兩京十五日","en":"liangjingshiwuri",
            "pic":"https://imgs.1777cdn.com/upload/vod/20261120-1/4c9a…80f.webp","type_is_vip_exclusive":0}],
   "url":"/search/mac_wd-------------.html"}
  ```

  欄位只有 id、片名、拼音、海報；沒有角標、年份、`/watch/` 網址。`total` 是 0 但 `list` 有東西（MacCMS 的固定行為）。
- **`/index.php/ajax/data`**（MacCMS 清單 API）：不帶 `wd` 時**不被擋**，回完整的 vod 欄位（`vod_id`、`vod_name`、`vod_pic`、
  `vod_remarks`、`vod_year`、`vod_area`、`vod_class`…78 個欄位）。參數 `mid=1`、`tid=<分類>`、`page=<頁>`，`limit` 被忽略（固定 10 筆）。
  但它**不支援關鍵字**：`name=` 之類的參數被忽略，`wd=` 則觸發驗證。可以當分類清單的備案，不能拿來搜尋。
- **其他 JSON API**：`/api.php/provide/vod/` 也被擋（帶 `wd`）。`app.js` 是混淆過的（字串被切成 `/index`、`.php/a`、`/ajax?` 之類的碎片），
  沒有完整解開；但實際在瀏覽器裡打字、送出搜尋時，除了搜尋頁本身沒有其他搜尋相關的請求。

**vod id → `/watch/<代碼>`**：`GET /vod/<id>.html` 回 **301**，`Location: /watch/<代碼>`（不被擋，不用跟隨就能讀到）。
例：`/vod/934541.html` → `/watch/COTkWPLeVfH`。`/index.php/vod/detail/id/<id>.html` 也可以，回 200 頁面，
`<link rel="canonical">` 是 `/watch/<代碼>`。代碼不是能從 id 直接算出來的東西，一定要問伺服器。
（`/watch/<id>` 直接用數字會回 410。）

## 4. 海報圖片

測了 `imgs.1777cdn.com`（新）與 `img.1777cdn.com`（舊）各幾張：

| 測試 | 結果 |
|---|---|
| 不帶 Referer、不帶 User-Agent | 200 |
| Referer 是別的網站 | 200 |
| `Accept: image/jpeg` | 200，照樣回原檔 |

**沒有防盜連**。Cloudflare 快取 HIT，`Cache-Control: max-age=2678400`（31 天）。網頁上的 `img` 也都加了 `referrerpolicy="no-referrer"`。

格式與尺寸不固定：

| 網址 | `Content-Type` | 實際內容 | 尺寸 | 大小 |
|---|---|---|---|---|
| `imgs…/4c9a….webp` | image/webp | WebP | 500×888 | 49 KB |
| `img…/96eb….jpg`（2021 年） | image/jpeg | JPEG | 270×383 | 27 KB |
| `imgs…/b759….jpg` | image/jpeg | **WebP** | 1080×1619 | 294 KB |

注意第三列：副檔名 `.jpg`、標頭 `image/jpeg`，內容卻是 WebP。解碼器要看檔頭而不是副檔名／標頭（Coil、Glide 預設就是這樣）。
大圖可到 300 KB，列表要做縮圖快取（約 2:3 的直式海報，網頁卡片用 200×300）。

## 5. 其他頁面會不會被擋

純 HTTP（Android WebView 類 UA、不帶 cookie），每次間隔 1～2 秒隨機：

| 頁面 | 次數 | 結果 | Cloudflare 快取 |
|---|---|---|---|
| 首頁 `/` | 20 | 20 × 200 | 全部 HIT |
| 頂層分類 `/type/2,4,29,1.html` | 20 | 20 × 200 | HIT |
| 子分類＋翻頁 `/type/13-1…6`、`/type/20-1…6` | 20 | 20 × 200 | HIT／EXPIRED／MISS |
| 篩選翻頁 `/show/2--------2…21---.html` | 20 | 20 × 200 | EXPIRED／MISS |
| 篩選組合（地區＋排序＋年份） | 20 | 20 × 200 | HIT／EXPIRED |
| 排行 `/label/top.html` | 20 | 20 × 200 | HIT |
| `/index.php/ajax/data?mid=1&tid=13&page=1…20` | 20 | 20 × 200 | DYNAMIC |
| 搜尋（不帶 cookie，間隔 10 秒） | 6 | 6 × 403 challenge | — |

非搜尋頁沒有被擋過。首頁有 `Cache-Control: max-age=300`，Cloudflare 快取命中率高。整個調查過程中
（同一個 IP 數百個請求）也沒有遇到任何非搜尋頁被擋。

## 選擇器與網址總表

| 頁面 | 網址 | 區塊 | 卡片 | 片名 | 連結 | 海報 | 角標 | 分頁 |
|---|---|---|---|---|---|---|---|---|
| 首頁 | `/` | `section.section`（標題 `h2`，可能是視覺隱藏；更多 `a.section__more`） | `article.card` | `h3.card__title` | `a.card__thumb[href]` | `a.card__thumb img[src]` | `span.card__badge` | 無 |
| 電視劇頂層 | `/type/2.html` | 同上（11 區，每個子分類一區） | 同上 | 同上 | 同上 | 同上 | 同上 | 無 |
| 其他分類 | `/type/<id>.html`、`/type/<id>-<頁>.html` | 同上（熱播推薦＋最新上架/更新） | 同上 | 同上 | 同上 | 同上 | 同上 | `nav.pager`：`span.current`、`a[rel=next]`、`a[rel=prev]` |
| 篩選 | `/show/<id>-<地區>-<排序>------<頁>---<年份>.html` | 無 `section`；一個 `.grid`，標題 `.filter-bar__title > span:not(.sub)` | 同上 | 同上 | 同上 | 同上 | 同上 | 同上 |
| 篩選選項 | 分類頁、篩選頁 | `.filter-row`：`span.filter-label` | `.filter-options a`（`.active`） | | | | | |
| 排行 | `/label/top.html` | `section.top-col`（`id=cat-<id>`，標題 `h2.top-col__title`） | `li.top-item` | `a.top-item__title` | `a.top-item__thumb[href]` | `a.top-item__thumb img[src]` | `p.top-item__status`（名次 `.top-item__rank`） | 無 |
| 搜尋 | `/search/-------------.html?wd=<kw>`、`/search/<kw>----------<頁>---.html` | `div.search-list`，標題 `h1.search-summary` | `article.search-item` | `h2.search-item__title a` | `a.search-item__thumb[href]` | `a.search-item__thumb img[src]` | 第一個 `p.search-item__meta` 以 ` · ` 分隔的最後一段 | 同分類 |
| 建議 API | `/index.php/ajax/suggest?mid=1&limit=20&wd=<kw>` | JSON `list[]` | | `name` | `id` → `/vod/<id>.html` 301 | `pic` | 無 | 無 |
| id → 網址 | `/vod/<id>.html` | 301 `Location: /watch/<代碼>` | | | | | | |

所有 `href`／`src` 都是站內相對路徑或完整網址，用頁面網址做 base 解析。

判斷頁面狀態：

| 狀態 | 判斷 |
|---|---|
| Cloudflare 驗證 | HTTP 403 且標頭 `cf-mitigated: challenge`（或 `<title>Just a moment...`） |
| 搜尋太頻繁 | HTTP 200，`<title>` 含「請不要頻繁操作」 |
| 沒有結果 | 搜尋：`div.search-list` 沒有子元素；篩選：`.grid` 沒有 `article` |
| 最後一頁 | `.pager` 裡沒有 `a[rel=next]`（沒有 `.pager` 也算） |
| 超過最後一頁 | 清單是空的、沒有 `span.current`，頁碼連結的最大值 = 最後一頁 |

## 結論：App 原生搜尋怎麼做

比較三種做法：

| 做法 | 可行性 | 問題 |
|---|---|---|
| 不被擋的 JSON API | **沒有**。所有能帶關鍵字的端點都需要通過驗證 | — |
| `cf_clearance` + 完全相同的 UA，用 OkHttp 抓 | 實測可行 | cookie 一定要先由真的瀏覽器（WebView）取得；UA 必須一字不差；失效時間由站方決定 |
| 隱藏的 WebView 開搜尋頁，再取 HTML | 可行，但隱藏時若出現勾選框，使用者看不到也點不到 | 慢（每次搜尋要載入整頁＋JS）；取 HTML 要 `evaluateJavascript` |

**建議：以第二種為主、WebView 驗證為備援。**

1. App 所有請求（OkHttp 和 WebView）都用**同一個** UA 字串。現在 App 抓網頁用的是「WebView UA 去掉 `; wv`」，
   那麼 WebView 本身也要用 `settings.userAgentString` 設成這同一個字串，否則 WebView 拿到的 `cf_clearance` 給 OkHttp 用會失效。
2. 搜尋時，OkHttp 帶 `CookieManager.getInstance().getCookie("https://gmtv.app")` 裡的 `cf_clearance` 抓搜尋頁，用 Jsoup 解析。
3. 若回 403 且有 `cf-mitigated: challenge`：開一個**看得到的** WebView（全螢幕或對話框，標題寫「安全驗證中…」）載入同一個搜尋網址。
   一般情況約 10 秒自動通過；若出現勾選框，使用者可以自己點（電視上要確認遙控器能點到 Turnstile 的框，見風險）。
   偵測方式：`onPageFinished` 時標題不是「Just a moment...」／「請稍候...」，且網址還是 `/search`。
   通過後可以直接從 WebView 取 HTML 解析，或 `CookieManager.flush()` 後用 OkHttp 重試。
4. 不要做「邊打字邊搜尋」：網站本身沒有自動完成，而且同一 session 5 秒內只能搜尋一次。搜尋送出後至少間隔 5 秒；
   收到「請不要頻繁操作」頁時等 5 秒再重試，不要把它當成「沒有結果」。
5. 建議 API 可以在使用者按下搜尋前顯示候選（帶 cookie 時可用），但只有 id／片名／海報，點選後要多一次 `/vod/<id>.html` 換網址；
   第一版可以不做。

首頁、分類、篩選、排行直接用 OkHttp + Jsoup，不需要任何 cookie。

## 風險

- **Android WebView 是否會自動通過沒有實測**。Cloudflare 判斷瀏覽器環境；這次 Playwright 控制的 Edge 就被要求勾選。
  WebView（特別是電視盒的舊版 WebView、或被當成嵌入式瀏覽器時）也可能被要求勾選或一直失敗，要在手機和電視實機上測。
  電視上若出現勾選框，遙控器要能把焦點移到 Turnstile 的 iframe 並按下確認。
- **cookie 綁 UA**：WebView 升級（Chrome 版本號變了）後 UA 改變，舊的 `cf_clearance` 立刻失效；要以 WebView 實際的 UA 為準，不要寫死。
  Cloudflare 也可能綁 IP，手機切換 Wi-Fi／行動網路後可能要重新驗證（未測）。
- **規則可能變**：站方隨時可以把驗證範圍擴大到首頁或分類頁。App 的所有 HTTP 請求都應該辨識 403 challenge，並走同一套 WebView 驗證流程，
  而不是只在搜尋時處理。
- **頁面結構會改**：這是一般網站的 HTML，不是 API。class 名稱（`card__title`、`search-item__meta`…）改了就要更新解析；
  把解析集中在一處，並用 `app/src/test/resources/gmtv/browse/` 的範例檔做單元測試。
- **角標是自由文字**：格式不一致（`更新至12`／`更新第12集`／`12集全`），不要試圖解析成集數。
- **子分類分頁很短**：`/type/<子分類>-N.html` 只有幾頁，要完整清單改用 `/show/<id>-----------.html`。
- **`auth-only`**：電影相關的區塊有這個 class，站方可能之後讓未登入者看不到電影。
- **圖片格式**：`.jpg` 可能是 WebP、大小差很多（27 KB～300 KB），要做縮圖與快取。

## 範例檔

`app/src/test/resources/gmtv/browse/`，除特別註明外都是純 HTTP、Android WebView 類 UA、不帶 cookie 抓的原始 HTML。

| 檔案 | 來源網址 | 內容 |
|---|---|---|
| `home.html` | `/` | 首頁，5 區 × 18 張 |
| `type_2_tv_sections.html` | `/type/2.html` | 電視劇頂層：熱播推薦＋10 個子分類各一列，沒有分頁 |
| `type_4_p1.html` | `/type/4.html` | 動漫（頂層，有分頁）第 1 頁：熱播推薦 18 ＋ 最新更新 36 |
| `type_4_p2.html` | `/type/4-2.html` | 動漫第 2 頁（有 `rel=prev`／`rel=next`） |
| `type_13_p1.html` | `/type/13.html` | 子分類「陸劇」第 1 頁 |
| `type_13_p2.html` | `/type/13-2.html` | 陸劇第 2 頁 |
| `type_13_last.html` | `/type/13-6.html` | 陸劇最後一頁：沒有 `rel=next`，最新上架只有 18 張 |
| `type_13_past_end.html` | `/type/13-60.html` | 超過最後一頁：最新上架是空的，pager 只有上一頁和 1–6 |
| `show_2_korea_hits_2025.html` | `/show/2-韓國-hits---------2025.html` | 篩選：電視劇・韓國・總人氣・2025，第 1 頁（36 張，有下一頁） |
| `show_2_p2.html` | `/show/2--------2---.html` | 篩選（電視劇全部）第 2 頁 |
| `show_13_korea_empty.html` | `/show/13-韓國-hits---------2025.html` | 篩選沒有結果：空 `.grid`、空 `nav.pager` |
| `top.html` | `/label/top.html` | 排行：12 欄 × 25 名 |
| `search_liangjing_browser.html` | `/search/-------------.html?wd=兩京` | 搜尋 1 筆結果，正常 Edge 通過驗證後存的 DOM（`page.content()`） |
| `search_liangjing_raw_http.html` | 同上 | 同一個搜尋，用 `cf_clearance` ＋相同 UA 以 urllib 抓的原始 HTML（OkHttp 會拿到的樣子） |
| `search_ai_p1_browser.html` | `/search/-------------.html?wd=愛` | 搜尋 20 筆＋分頁（瀏覽器 DOM） |
| `search_ai_p2_browser.html` | `/search/%E6%84%9B----------2---.html` | 搜尋第 2 頁（瀏覽器 DOM） |
| `search_empty_browser.html` | `/search/-------------.html?wd=qzxqzxqzx` | 搜尋沒有結果：空的 `div.search-list`（瀏覽器 DOM） |
| `search_rate_limited.html` | 5 秒內第二次搜尋 | 「請不要頻繁操作，搜索時間間隔為5秒」頁（HTTP 200） |
| `search_challenge_403.html` | `/search/-------------.html?wd=兩京`（不帶 cookie） | Cloudflare Managed Challenge，HTTP 403。一次性 token（`cH`、`md`、`cN`、`cRay`…）已改成 `REDACTED` |
| `suggest_liangjing.json` | `/index.php/ajax/suggest?mid=1&limit=20&wd=兩京` | 建議 API 回應（帶 `cf_clearance` 抓） |
| `ajax_data_tid13_limit5.json` | `/index.php/ajax/data?mid=1&tid=13&limit=5&page=1` | 不被擋的 MacCMS 清單 API（`limit` 被忽略，回 10 筆） |

範例檔裡沒有任何 cookie 值；瀏覽器存的 HTML 已把 `cf_clearance`、`PHPSESSID` 等 cookie 樣式的字串換成 `REDACTED`（實際上沒有出現）。
頁面內唯一的 `user_id` 字樣是網站自己的 JS 正規式。

## 驗證腳本 `tools/browse_extract.py`

只用標準函式庫。輸出：

```json
{"url": "...", "kind": "home|type|filter|ranking|search", "status": 200,
 "page": 2, "last_page": null, "next_page_url": "https://gmtv.app/type/13-3.html", "max_known_page": 5,
 "sections": [{"title": "最新上架", "more_url": null,
               "items": [{"title": "...", "url": "https://gmtv.app/watch/...", "poster": "https://...", "badge": "...", "meta": "..."}]}],
 "filters": [{"label": "地區", "options": [{"name": "韓國", "url": "...", "active": false}]}]}
```

`last_page` 只有確定時才有值（沒有下一頁、或超過最後一頁時從頁碼推得），否則是 `null`；排行項目多一個 `rank`。
被擋時輸出 `{"error": "cloudflare_challenge", "status": 403, …}`，搜尋太頻繁時 `{"error": "search_rate_limited", …}`。

```sh
python tools/browse_extract.py https://gmtv.app/
python tools/browse_extract.py https://gmtv.app/type/13-2.html --items-limit 3
python tools/browse_extract.py "https://gmtv.app/show/2-%E9%9F%93%E5%9C%8B-hits---------2025.html"
python tools/browse_extract.py https://gmtv.app/label/top.html
python tools/browse_extract.py --search 兩京                     # 不帶 cookie → cloudflare_challenge
python tools/browse_extract.py --file app/src/test/resources/gmtv/browse/type_13_last.html --base https://gmtv.app/type/13-6.html

# 搜尋：先用瀏覽器開一次搜尋頁，把 cf_clearance 放進環境變數（不要寫進檔案），UA 要和那個瀏覽器完全相同
$env:GMTV_COOKIE = "cf_clearance=..."
python tools/browse_extract.py --search 愛 --page 2 --cookie-env GMTV_COOKIE --ua "<瀏覽器的 UA>"
```

實際跑過的結果（2026-12-07）：

| 輸入 | 結果 |
|---|---|
| `/` | 5 區（精選推薦 18、熱門電視劇 18、熱門電影 18、熱門動漫 18、熱門綜藝 18），`last_page=1` |
| `/type/2.html` | 11 區 × 18，`last_page=1`，4 列篩選 |
| `/type/4-2.html` | 熱播推薦 18 ＋ 最新更新 36，`page=2`，`next=/type/4-3.html` |
| `/type/13-6.html` | `page=6`，`last_page=6`，沒有下一頁 |
| `/show/2-韓國-hits---------2025.html` | 1 區 36 張，`next` 有值 |
| `/show/2--------2---.html` | `page=2`，`next=/show/2--------3---.html` |
| `/label/top.html` | 12 區 × 25，含 `rank` |
| `--search 兩京`（不帶 cookie） | `cloudflare_challenge`，status 403 |
| `--search 兩京`（cookie＋相同 UA） | 1 筆：兩京十五日／全26集／`/watch/RPfNj5LuiNO` |
| `--search 愛`、`--search 愛 --page 2` | 各 20 筆，`next` 指向下一頁 |
| `--search qzxqzxqzx` | 1 區 0 筆，`last_page=1` |
| 所有範例檔（`--file`） | 21 個檔案都能解析，所有卡片的片名／連結／海報／角標都有值 |
