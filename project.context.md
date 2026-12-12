# FilmHub 專案脈絡（project.context.md）

這份文件記錄 FilmHub 每次改動的**技術細節**、**改了什麼／修了什麼**，以及踩過的坑。
給之後接手（或下一次對話）的人看，避免重複犯錯。

> 維護規則：**每次改動都要更新這份文件**——在「改動紀錄」最上面新增一筆（版本、日期、改了什麼、技術細節、修了什麼），
> 有新的坑就補到「重要技術細節與坑」。這份文件、程式碼、README、commit 都**不要寫出資料來源網站的名稱或網域**（網域以 Base64 存在程式裡）。

---

## 1. 專案概覽

電影、連續劇播放器，架構照 AniPlay（`D:\code\another\AniPlay`）做：三個版本共用同一個資料來源。
資料來源是 WordPress（DooPlay 系主題）的網站，**沒有 JSON API，全部解析 HTML**；沒有 Cloudflare，直接抓就行。

| 版本 | 位置 | 技術 | Release 檔名 |
|---|---|---|---|
| 手機 | `android/phone` | Kotlin + Jetpack Compose (Material 3)，applicationId `com.filmhub.phone` | `FilmHub.apk` |
| Android TV | `android/tv` | Kotlin + Compose for TV (`tv-material`)，applicationId `com.filmhub.tv` | `FilmHubTV.apk` |
| Windows 桌面 | `desktop` | Electron 33 + hls.js 1.6.13，純 HTML/CSS/JS（無框架） | `FilmHub-Windows.zip` |

### Android（`android/`，多模組）
- `core`：手機、電視共用。
  - `net/Api.kt`：抓網頁與解析（`Anime`、`AnimeDetail`、`PlaySource`、`Season`、`Tag`、`Query`、`Page`）。**規則和 `desktop/src/site.js` 一樣，改一邊要一起改另一邊。** 網域 Base64 存在 `BASE`。`client` 用 DNS-over-HTTPS（見坑 #2），播放器的 `OkHttpDataSource` 也用這個 client。
  - `net/Store.kt`：本機資料（SharedPreferences + Compose state list）：收藏、待看清單、觀看紀錄（上限 300）、播放進度、搜尋紀錄。作品 id 是字串（`movies/xxx`、`drama/123`、`tvshows/xxx`）。進度 key＝`pos|<id>|<集數名稱>`（用名稱不用索引，換片源也接得上）。
  - `player/PlayerActivity.kt`：全螢幕播放器（Media3 ExoPlayer），觸控與遙控器共用。只帶 `id/片源索引/集索引` 進來，自己再抓一次作品頁（有 10 分鐘快取）拿全部片源。自動換片源見坑 #3。
  - `ui/ViewModels.kt`：`HOME_SECTIONS`、`RANK_KINDS`、`RANK_ORDERS`、Home（4 個並行、各列各自顯示）／Feed（分頁）／Search（一次全部）／Detail／Changelog。
  - `util/Updater.kt`：App 內更新（GitHub `DLIN131/FilmHub`）；是不是開發版看 `FLAG_DEBUGGABLE`（不是版本號），release 版從 v1.0.1 起就會自動檢查更新；`App.kt` 內有 `Prefs`（`speed` 倍速、略過的版本…）。
  - `src/test/.../ApiLiveTest.kt`：**直接連網站**的解析測試（JVM，不用模擬器）：`gradlew :core:testDebugUnitTest`。CI 的 check 只編譯不跑（避免網站暫時連不上就失敗）。
- 手機 `phone`：底部分頁 首頁／分類／排行榜／搜尋／我的（收藏・待看・紀錄、多選管理、更新紀錄、檢查更新）。
- 電視 `tv`：左側選單 首頁／分類／排行榜／搜尋／收藏／待看清單／觀看紀錄／更新紀錄。
- 版本：AGP 9.0.1、Gradle 9.1.0、Compose BOM 2025.06.00、Media3 1.6.1、Coil 2.7.0、OkHttp 4.12.0（+ `okhttp-dnsoverhttps`）。
- 導覽：不用 navigation library，自己維護 `stack: mutableStateListOf<Route>()` + `LocalNav`。

### 桌面（`desktop/`）
- `main.js`：建立視窗、單一實例鎖、`netPolicy.useSecureDns()`（DoH）、`allowCors()`、`data-store`、`updater`；`userAgentFallback` 去掉 Electron 字樣。
- `net-policy.js`：關閉磁碟快取、補 CORS 標頭、`useSecureDns()`（`app.configureHostResolver` secure 模式，Cloudflare + Google）。
- `data-store.js` + `preload.js`（`window.appData`）：資料存在**程式資料夾**的 `data/filmhub-data.json`（開發時是 `desktop/data/`，gitignore），每天自動備份。
- `src/site.js`：解析（UMD：瀏覽器是 `window.Site`，node 測試用 `require`）。
- `src/app.js`：前端，hash 路由：`#/home`、`#/browse`、`#/rank`、`#/search?q=`、`#/favorites`、`#/later`、`#/history`、`#/changelog`、`#/data`、`#/list?title=&q=`、`#/detail/<kind>/<slug>`、`#/play/<kind>/<slug>/<片源>/<集>?t=秒`。
- `devserver.js`：瀏覽器預覽（port **5588**，5577 是 AniPlay 的），有 `/proxy?u=` 轉抓網站（瀏覽器沒有 CORS）。
- `pack.js`：打包（**一定要用這個打包**，排除規則寫在裡面，打包後檢查 asar 裡有 `hls.js/dist/hls.min.js`）。
- `test/site.test.js`：直接連網站的解析測試（`node test/site.test.js`）。

### 建置、發布
- GitHub：`DLIN131/FilmHub`（public，2026-12-12 建立，Secrets 已設好）。固定下載網址：`https://github.com/DLIN131/FilmHub/releases/latest/download/<檔名>`。`release.yml`：push 到 `main` → android + desktop → release `v1.0.<run_number>`，附三個檔案；`**.md` 不發版。
- 簽章：`android/keystore/filmhub.jks` + `keystore.properties`（gitignore，alias `filmhub`）。CI 要設 Secrets：`KEYSTORE_BASE64`、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD`。弄丟 keystore 就無法覆蓋安裝。
- commit message＝Release 說明＝App 內「更新紀錄」→ 繁體中文、給使用者看的寫法。
- 本機輸出：`release/`（FilmHub.apk、FilmHubTV.apk、FilmHub-Windows.zip）、`desktop/dist/FilmHub-win32-x64`。

---

## 2. 資料來源網站結構

- 作品三種，id＝網址路徑：
  - `movies/<slug>`：電影。每個片源只有一個「正片」。
  - `drama/<數字>`：連續劇的**一季**，有多個片源（線路）× 多集。
  - `tvshows/<slug>`：電視劇系列，頁面只列各季（`<div class='se-q'><a href="…/drama/ID">…<span class='se-t'>1</span><span class='title'>Season 1 <i>2019</i><i>8集全</i>`），點了去 `drama/ID`。
- 列表：`BASE + kind + '/' + (page>1 ? 'page/N/' : '') + ?genres=&region=&dtyear=&cats=&orderby=&tvtype=`；每頁 42 個 `<article class="item movies|drama|tvshows">`；頁數在「頁面 1 of 514」。
  - 連續劇**不吃** `genres`，地區用 `tvtype`（krdrama、usdrama、cndrama、jpdrama、anime…）。電視劇系列只有分頁。
  - `orderby`：空＝最新、`modified`、`view`、`month`、`week`、`day`、`rating`。`dtyear` 可以是 `2007-1970`。
- 搜尋：`BASE + 'xssearch?q='`，一次回傳全部（`<div class="result-item">`），會混到非影劇的文章，只留 movies／drama／tvshows。
- 作品頁的播放資料在 Vue 的 inline script：
  - 電影：`videourls:[{source,url,type,qname},…]`，`url`＝base64(encodeURIComponent(網址))；片源名稱在 `<li … data-idx='N'><span class='title'>HD 片源</span><span class='tuijian'>推薦10</span>`。
  - 連續劇：`videourls:[[{name,url},…],…]`（url＝base64 網址），線路名稱在 `tables:[{ht:"片源 1 <font>推薦3</font>"}]`。
  - 「猜你喜歡」：`id="single_relacionados_b"` 的第一個 `relacion_tab`。
- m3u8：CORS `*`、不用 Referer；部分是 AES-128（hls.js / ExoPlayer 都能播）。

---

## 3. 重要技術細節與坑

1. **打包一定用 `node pack.js`**：命令列的 `^` 會被 cmd.exe 吃掉，連 `node_modules/hls.js/dist` 都被排除，影片播不了。
2. **片源主機被 ISP 的 DNS 擋**：很多影片片段主機在台灣 ISP 的 DNS 會解析成阻擋頁的 IP（182.173.0.181），症狀是 m3u8 抓得到、片段卡住不動。解法是 DNS-over-HTTPS：Electron 用 `app.configureHostResolver({ secureDnsMode: 'secure', … })`，但 secure 模式在 DoH 伺服器被擋時整個程式都查不到網址 → 啟動時先試連（`net-policy.js` 的 `useSecureDns()`，最多約 3 秒），只用連得上的，全部連不上就 `secureDnsMode: 'off'` 退回系統 DNS（測試：harness `FH_DOH=blocked`）；Android 用 `okhttp-dnsoverhttps`（Cloudflare → Google → 系統 DNS），ExoPlayer 共用同一個 OkHttpClient。瀏覽器預覽（devserver）沒有 DoH，部分片源會卡，屬正常。
3. **自動換片源**：開播前出錯、或 25 秒還沒開始播（`STALL_MS`／桌面 `stallTimer`）就換下一個還沒試過、而且有同一集的片源（比集數名稱，找不到用同位置）。用 `tried` 集合避免輪迴；全部試過就停下來提示手動換。播到一半斷線先原地重試一次。Android 在背景時暫停計時（`onPause` 取消、`onResume` 重新計時）。
   - **片源預先檢查**（v1.0.3）：開播時同時抓這一集所有片源的 m3u8 開頭（8 個並行、6 秒逾時，桌面 `probeSources()`、Android `startProbe()` + `Api.probe()`），清單上標速度／連不上。正在播的確定連不上、又還沒開始播就馬上換；換片源時先換測過最快的、跳過確定連不上的。同一集 5 分鐘內不重測（桌面 `probeCache`）。實測約 11% 片源已失效，第一個片源失效時從 25 秒以上縮到幾秒。播放清單抓得到不代表片段抓得到，所以 25 秒卡住保護還在。
4. **進度用集數名稱當 key**：各片源集數不一定對齊，換片源時用名稱找同一集、接著原本的時間。Android 播放中每 10 秒存一次（ticker），桌面每 5 秒，閃退或關機也不會整段不見。
5. 複製 AniPlay 時用 tar 排除 `dist`／`build` 會**連 node_modules 裡的也一起排除**（electron.exe、hls.min.js、bluebird…不見）→ node_modules 直接從 AniPlay 整個 robocopy /MIR 過來（依賴版本完全一樣）。
6. `android.util.Base64` 在 JVM 單元測試不能用 → `Api.kt` 改用 okio 的 `decodeBase64()`（minSdk 23 也不能用 `java.util.Base64`）。
7. 選項清單的「全部」值都是空字串，同一列 `ChipRow` 用 value 當 LazyRow key，不能再自己加一個 `"" to "全部年份"`（重複 key 會閃退）→ 用 `allLabel()` 改字。
8. GitHub Actions 的 action 版本要跑 Node 24（`runs.using: node24`），不然會有 Node 20 淘汰警告；升 artifact 的大版本前看 release notes（下載用 name＋`merge-multiple`，v5 起的路徑改變不影響）。
9. 列表／作品頁快取有上限（列表 120、作品頁 60，滿了丟最舊的），瀏覽久了不會一直佔記憶體。
10. `devserver.js` 只聽 `127.0.0.1`：`/proxy` 會轉抓任何網址，不能讓區網其他人用。
11. **不能在 GitHub Actions 上連資料來源網站**：網站對 GitHub 機房的 IP 回 403；而且 public repo 的 Actions log 任何人都看得到，測試輸出會印出網址＝洩漏網站名稱。v1.0.3 加的 `site-check.yml` 第一次跑就踩到，已刪掉那次 run、`gh workflow disable` 停用；檔案下次改程式時一起刪掉。解析測試只在本機跑（`node desktop/test/site.test.js`、`gradlew :core:testDebugUnitTest`），**任何會印出網址的東西都不要放進 CI**。
12. 測試要**靜音、不顯示視窗**：Electron 用 `show:false`、擋掉 `show/focus`、`setAudioMuted(true)`、`capturePage(…, { stayHidden: true })`；Android 不開模擬器，用 JVM 連線測試＋編譯檢查。

---

## 4. 改動紀錄

### v1.0.3（2026-12-12）— 片源預先檢查、穩定性修正
- 新增：開播時同時測所有片源，清單上標速度（綠）／連不上（紅）；第一個片源壞掉時幾秒內就換到能播的，換片源時先換最快的。
- 修正：Android 播放中每 10 秒存進度（以前只有暫停、離開、換集時才存）。
- 修正：桌面版的 DoH 伺服器被擋時退回系統 DNS（以前整個程式都打不開）。
- 修正：列表、作品頁快取設上限；devserver 只聽本機。
- 每日網站解析檢查（site-check.yml）：網站擋 GitHub 機房 IP（403），而且公開 log 會露出網址 → 已刪掉那次 run 並停用（見坑 #11）。
- 驗證：Android 編譯＋連線測試（含 `Api.probe`）全過；桌面隱藏靜音測試——第一～四個片源已失效的電影 6.6 秒就自動播第五個、清單標記正確；原本的電影／連續劇播放、續播正常；模擬 DoH 被擋時 2.5 秒後改用系統 DNS，首頁 203 張卡片正常。

### v1.0.2（2026-12-12）— 建置流程更新
- 內容和 v1.0.1 相同，只更新 GitHub Actions：`upload-artifact` v4→v7、`download-artifact` v4→v8、`action-gh-release` v2→v3（都改跑 Node 24，消掉 Node 20 淘汰警告）；桌面建置的 Node 20→22（和本機一樣）。

### v1.0.1（2026-12-12）— 初版
- 從 AniPlay 複製架構，改成電影／連續劇／電視劇系列：手機、電視、Windows 三個版本。
- 拿掉 AniPlay 的彈幕、時間表、雲端同步、繁簡轉換；新增排行榜、多片源與自動換片源、電視劇系列各季、猜你喜歡、DNS-over-HTTPS。
- 主色改成琥珀橘（#F5A524 → #FF5E3A），新圖示。
- 驗證：`node test/site.test.js`、`gradlew :core:testDebugUnitTest` 全過；打包後的桌面版在隱藏靜音視窗中電影（1920w）、連續劇（1440w）都播得起來，進度續播正常；APK 已簽章（CN=FilmHub），TV 版有 leanback launcher。
