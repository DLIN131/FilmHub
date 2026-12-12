// 開發用：在瀏覽器預覽桌面版介面（node devserver.js → http://localhost:5588/src/index.html）
// 網站的 HTML 沒有 CORS 標頭，瀏覽器裡要經過 /proxy?u=… 轉一手（Electron 版由 net-policy 補標頭，不需要）
const http = require('http')
const https = require('https')
const fs = require('fs')
const path = require('path')
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.ico': 'image/x-icon' }
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36'
http.createServer((req, res) => {
  if (req.url.startsWith('/proxy?')) {
    const u = new URL(req.url, 'http://x').searchParams.get('u')
    if (!/^https:\/\//.test(u || '')) return res.writeHead(400).end()
    https.get(u, { headers: { 'User-Agent': UA } }, (r) => {
      res.writeHead(r.statusCode, { 'Content-Type': r.headers['content-type'] || 'text/html', 'Access-Control-Allow-Origin': '*' })
      r.pipe(res)
    }).on('error', () => res.writeHead(502).end())
    return
  }
  const p = path.join(__dirname, decodeURIComponent(req.url.split('?')[0]))
  if (!p.startsWith(__dirname)) return res.writeHead(403).end()
  fs.readFile(p, (err, data) => {
    if (err) return res.writeHead(404).end()
    res.writeHead(200, { 'Content-Type': types[path.extname(p)] || 'application/octet-stream' }).end(data)
  })
// 只聽本機：/proxy 會幫忙轉抓任何網址，不能讓區網其他人用
}).listen(5588, '127.0.0.1')
