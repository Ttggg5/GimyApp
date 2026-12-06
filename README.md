# Gimy TV

這是 [gmtv.app](https://gmtv.app/) 的 Android 外殼 App，讓 **Google TV / Android TV 遙控器** 和 **手機** 都更容易操作。

## 功能

| | Google TV（遙控器） | 手機 |
|---|---|---|
| 網頁瀏覽 | 方向鍵移動**黃色焦點框**，確認鍵點選 | 一般觸控；頂端下拉重新整理 |
| 播放影片 | 焦點移到影片上按確認：**全螢幕播放** | 選單 → 全螢幕播放（自動橫向） |
| 播放中 | 左/右快退快進 10 秒（按住加速）、確認鍵暫停、上/下顯示進度 | 播放器原本的觸控操作 |
| 搜尋 | 原生輸入框 + **語音搜尋** | 原生輸入框 |
| 下一集 | 選單 → 下一集，或遙控器「下一首」鍵；全螢幕中換集會自動接著播 | 選單 → 下一集 |
| 功能選單 | 長按確認鍵、選單鍵，或在最左邊再按左鍵 | 右下角按鈕 |
| 游標模式 | 方向鍵移動滑鼠游標，用來點播放器內的小按鈕 / 驗證框 | — |
| 其他 | 擋彈出視窗與外部廣告網址、常見廣告網域、字體大小調整、記住上次的頁面、播放時螢幕不休眠 | 同左 |

## 安裝

到 GitHub 的 **Actions → Build APK** 下載 `gimy-tv-apk`，或自行建置：

```bash
./gradlew assembleRelease
# 產出：app/build/outputs/apk/release/app-release.apk
```

安裝到 Google TV：

1. 電視：設定 → 系統 → 關於 → 連按「Android TV 作業系統版本」7 次開啟開發人員選項，再開啟 **USB 偵錯 / 網路偵錯**。
2. 電腦：`adb connect <電視 IP>`，然後 `adb install -r app-release.apk`。
   （也可以用 *Send Files to TV* 之類的 App 傳 APK 到電視上安裝。）

手機直接開啟 APK 安裝即可（需允許「安裝不明來源的應用程式」）。

> 目前 release 版本是用 debug 金鑰簽署，方便直接側載。若要正式發佈，請在 `app/build.gradle.kts` 換成自己的簽署設定。

## 運作方式

- `MainActivity.kt`：WebView 外殼、遙控器按鍵處理、全螢幕/游標模式、選單與對話框。
- `assets/tv_nav.js`：注入到網頁的每個 frame（包含跨網域的播放器 iframe）：
  - 依元素位置計算「上下左右最近的可點元素」來做方向鍵導航；
  - 用 `postMessage` 一路傳到播放器 iframe 裡控制 `<video>`（播放/暫停/快轉），並把進度回報給 App；
  - 「全螢幕播放」是把播放器元素放大成 `position: fixed` 蓋滿畫面，不需要網站支援全螢幕 API。
- 點擊是由 App 送出真正的觸控事件到元素中心，所以網站會視為使用者操作（可播放影片、開全螢幕）。
- `AdBlocker.kt`：簡單的廣告網域封鎖清單。

網址設定在 `MainActivity.kt` 的 `HOME_URL`、`SEARCH_FALLBACK_URL`、`ALLOWED_HOST_KEYWORDS`。
如果網站換網域，修改這幾個值即可。
