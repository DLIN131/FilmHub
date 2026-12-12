# FilmHub

電影、連續劇播放器，三個版本共用同一個資料來源：

| 版本 | 資料夾 | 技術 | 產出 |
|---|---|---|---|
| 手機 App | `android/phone` | Kotlin + Jetpack Compose (Material 3) | `release/FilmHub.apk` |
| Android TV | `android/tv` | Kotlin + Compose for TV | `release/FilmHubTV.apk` |
| Windows 桌面 | `desktop` | Electron + hls.js | `release/FilmHub-Windows.zip` |

`android/core` 是手機版和電視版共用的解析、收藏／紀錄、播放器（Media3 ExoPlayer，HLS）。
桌面版的解析在 `desktop/src/site.js`，規則和 `android/core/.../net/Api.kt` 一樣。

## 功能

- 首頁：待看清單、繼續觀看、熱門電影、本月熱門、最新電影、最近更新連續劇、各地區本週熱門劇、動漫、電視劇系列
- 分類：電影（類型 × 地區 × 年份 × 排序）、連續劇（地區 × 年份 × 排序）、電視劇系列
- 排行榜：電影／連續劇／韓劇／美劇／陸劇／日劇／動漫 × 今日／本週／本月／總排行／評分
- 搜尋（含搜尋紀錄）
- 作品頁：簡介、導演、演員、標籤（點了開列表）、片源、選集、電視劇系列的各季、猜你喜歡
- 收藏、待看清單、觀看紀錄、每集播放進度（存在本機；電腦版存在程式資料夾的 `data/`，更新不會消失，可匯出備份、從備份還原）
- 播放器：多片源、**開播時同時測所有片源**（清單上標速度／連不上）、**片源播不動自動換最快的下一個**（同一集、接著目前的時間）、選集、上一集／下一集、看完自動下一集、倍速、記住進度
- 片源主機有些被 ISP 的 DNS 擋掉：三個版本都改用 DNS-over-HTTPS（Cloudflare → Google；都連不上時退回系統 DNS）
- 每天自動連網站檢查解析規則（`.github/workflows/site-check.yml`），網站改版會寄信通知

### 操作

- **手機**：點畫面顯示控制列，雙擊左右側快退／快進 10 秒
- **電視遙控器**：左右快退／快進（長按加速）、OK 暫停、長按 OK 2 倍速、上鍵選單（選集／片源／速度）、下鍵進度列、紅色鍵換片源
- **桌面鍵盤**：空白鍵暫停、← → 快退／快進、↑ ↓ 音量、F 全螢幕、N／P 下一集／上一集、L 換下一個片源

## 建置

```bash
cd android
./gradlew :phone:assembleRelease :tv:assembleRelease
./gradlew :core:testDebugUnitTest   # 直接連網站檢查解析規則
```

```bash
cd desktop
npm install
npm run pack                         # 一定要用 pack.js 打包
node test/site.test.js               # 直接連網站檢查解析規則
node devserver.js                    # 在瀏覽器預覽 http://localhost:5588/src/index.html
```
