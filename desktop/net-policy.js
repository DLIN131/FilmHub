// 網路相關設定：補 CORS 標頭、關掉磁碟快取
const { app, session } = require('electron')
const fs = require('fs')
const path = require('path')
const https = require('https')

/**
 * 關掉 Chromium 的磁碟快取（要在 app ready 之前呼叫）。
 * 不關的話看過的影片片段都會存進 userData/Cache，看越多越大（實測看幾集就 300 MB）。
 * 在回應標頭加 Cache-Control: no-store 沒用：Electron 寫入快取比 webRequest 改標頭早。
 * 封面圖片同一次執行中還是有記憶體快取，只是下次開程式要重新下載（每張幾十 KB）。
 */
function disableDiskCache() {
  app.commandLine.appendSwitch('disable-http-cache')
}

/** 刪掉舊版留下的磁碟快取（快取已經關掉，這個資料夾不會再被使用） */
function removeOldCache() {
  fs.rm(path.join(app.getPath('userData'), 'Cache'), { recursive: true, force: true }, () => {})
}

/** 影片 CDN 只對特定來源回 CORS，本機 file:// 頁面的 Origin 是 null，統一改成允許全部 */
function allowCors(ses = session.defaultSession) {
  ses.webRequest.onHeadersReceived((details, callback) => {
    const headers = { ...details.responseHeaders }
    for (const k of Object.keys(headers)) {
      if (k.toLowerCase().startsWith('access-control-allow-')) delete headers[k]
    }
    headers['Access-Control-Allow-Origin'] = ['*']
    headers['Access-Control-Allow-Headers'] = ['*']
    callback({ responseHeaders: headers })
  })
}

/**
 * DNS 改走 DNS-over-HTTPS：有些片源（影片片段的主機）被本地 ISP 的 DNS 擋掉，
 * 查到的是阻擋頁的 IP，連不上；網站自己也教使用者改 DNS。程式內直接用 DoH 就不用改系統設定。
 * 'secure'：只用 DoH（automatic 模式遇到被竄改的回應也會照用系統 DNS 的結果）。
 * 但 secure 模式在 DoH 伺服器連不上時（公司、學校網路擋掉）整個程式都查不到網址，
 * 所以啟動時先試連，只用連得上的；全部連不上就退回系統 DNS，至少網站本身打得開。
 */
const DOH_SERVERS = ['https://1.1.1.1/dns-query', 'https://dns.google/dns-query']

/** 連得到這個網址嗎（有任何 HTTP 回應就算，400 也算） */
function reachable(url, ms = 2500) {
  return new Promise((resolve) => {
    const req = https.get(url, { timeout: ms }, (res) => { res.resume(); resolve(true) })
    req.on('timeout', () => req.destroy())
    req.on('error', () => resolve(false))
    // 保險：查網址本身卡住時 socket 逾時不一定會觸發
    setTimeout(() => { req.destroy(); resolve(false) }, ms + 500)
  })
}

async function useSecureDns() {
  const ok = await Promise.all(DOH_SERVERS.map((u) => reachable(u + '?name=example.com&type=A')))
  const usable = DOH_SERVERS.filter((_, i) => ok[i])
  if (usable.length) app.configureHostResolver({ secureDnsMode: 'secure', secureDnsServers: usable })
  else app.configureHostResolver({ secureDnsMode: 'off' })
  console.log(usable.length ? `DNS：DoH（${usable.join('、')}）` : 'DNS：DoH 伺服器都連不上，改用系統 DNS')
  return usable
}

// DOH_SERVERS 匯出給測試（模擬 DoH 被擋）用
module.exports = { disableDiskCache, removeOldCache, allowCors, useSecureDns, DOH_SERVERS }
