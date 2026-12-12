'use strict'
// 資料來源網站的 HTML 解析（電影、連續劇、電視劇系列、搜尋）。
// 純字串處理，不依賴 DOM：桌面版頁面直接用，也可以在 Node 跑測試（test/site.test.js）。
// Android 版的 core/net/Site.kt 是同一套規則的 Kotlin 版本，改這裡要一起改。
;(function (root) {
  const BASE = (typeof atob === 'function' ? atob : (s) => Buffer.from(s, 'base64').toString('latin1'))('aHR0cHM6Ly93d3cubXZmZm0ubmV0Lw==')
  const b64 = (s) => (typeof atob === 'function' ? atob(s) : Buffer.from(s, 'base64').toString('latin1'))

  // ---------- 分類選項 ----------
  const KINDS = [['movies', '電影'], ['drama', '連續劇'], ['tvshows', '電視劇系列']]
  const TVTYPES = [['', '全部'], ['usdrama', '美劇'], ['krdrama', '韓劇'], ['cndrama', '陸劇'], ['twdrama', '台劇'], ['jpdrama', '日劇'],
    ['hkdrama', '港劇'], ['thdrama', '泰劇'], ['11', '海外劇'], ['anime', '動漫'], ['10', '綜藝'], ['documentary-film', '紀錄片']]
  const GENRES = [['', '全部'], ['action', '動作'], ['science-fiction', '科幻'], ['fantasy', '奇幻'], ['adventure', '冒險'], ['thriller', '驚悚'],
    ['mystery', '懸疑'], ['crime', '犯罪'], ['horror', '恐怖'], ['war', '戰爭'], ['comedy', '喜劇'], ['romance', '愛情'], ['disaster', '災難'],
    ['history', '歷史'], ['biography', '傳記'], ['drama', '劇情'], ['animation', '動畫'], ['family', '家庭'], ['music', '音樂'],
    ['western', '西部'], ['sports', '運動'], ['documentary', '紀錄']]
  const REGIONS = [['', '全部'], ['歐美', '歐美'], ['台灣', '台灣'], ['香港', '香港'], ['大陸', '大陸'], ['韓國', '韓國'], ['日本', '日本'],
    ['泰國', '泰國'], ['印度', '印度'], ['海外', '海外']]
  const ORDERS = [['', '最新'], ['modified', '最近更新'], ['view', '總人氣'], ['month', '月人氣'], ['week', '週人氣'], ['day', '日人氣'], ['rating', '評分']]
  function years() {
    const now = new Date().getFullYear() + 1
    const out = [['', '全部']]
    for (let y = now; y >= 2008; y--) out.push([String(y), String(y)])
    out.push(['2007-1970', '2007 以前'])
    return out
  }

  /**
   * 列表網址。q：{ kind: movies|drama|tvshows, tvtype, genres, region, dtyear, cats, orderby }；page 從 1 開始。
   * 篩選參數只對電影、連續劇有效（電視劇系列只有分頁）。
   */
  function listUrl(q, page = 1) {
    const kind = q.kind || 'movies'
    let u = BASE + kind + '/' + (page > 1 ? `page/${page}/` : '')
    if (kind === 'tvshows') return u
    const p = []
    for (const k of ['genres', 'region', 'dtyear', 'cats', 'orderby', 'tvtype']) if (q[k]) p.push(`${k}=${encodeURIComponent(q[k])}`)
    return p.length ? `${u}?${p.join('&')}` : u
  }
  const searchUrl = (w) => `${BASE}xssearch?q=${encodeURIComponent(w)}`
  const pageUrl = (id) => BASE + id + '/'

  // ---------- 文字工具 ----------
  const ENT = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ', hellip: '…', middot: '·', ndash: '–', mdash: '—' }
  const unescape = (s) => String(s || '').replace(/&(#x[0-9a-f]+|#\d+|[a-z]+);/gi, (m, e) => {
    if (e[0] === '#') {
      const n = e[1] === 'x' || e[1] === 'X' ? parseInt(e.slice(2), 16) : Number(e.slice(1))
      return Number.isFinite(n) ? String.fromCodePoint(n) : m
    }
    return ENT[e.toLowerCase()] ?? m
  })
  const text = (html) => unescape(String(html || '').replace(/<br\s*\/?>/gi, '\n').replace(/<[^>]+>/g, '')).replace(/[ \t ]+/g, ' ').replace(/\n\s*/g, '\n').trim()
  const attr = (tag, name) => { const m = tag.match(new RegExp(`\\s${name}\\s*=\\s*(["'])([\\s\\S]*?)\\1`, 'i')); return m ? unescape(m[2]) : '' }

  /** https://站/movies/xxx/ → movies/xxx；不是站內作品頁就回傳空字串 */
  function idOf(href) {
    const m = String(href || '').match(/^(?:https?:)?\/\/(?:www\.)?[^/]+\/((?:movies|drama|tvshows)\/[^/?#]+)\/?(?:[?#]|$)/i) ||
      String(href || '').match(/^\/((?:movies|drama|tvshows)\/[^/?#]+)\/?(?:[?#]|$)/i)
    return m ? m[1] : ''
  }
  const kindOf = (id) => String(id).split('/')[0]
  /** 封面：lazyload 的真網址在 data-lazy-src，src 是佔位圖 */
  function imgOf(html) {
    const tag = (html.match(/<img\b[^>]*>/i) || [''])[0]
    let u = attr(tag, 'data-lazy-src') || attr(tag, 'data-src')
    if (!u || u.startsWith('data:')) u = attr(tag, 'src')
    if (!u || u.startsWith('data:')) {
      const ns = html.match(/<noscript>\s*(<img\b[^>]*>)/i)
      u = ns ? attr(ns[1], 'src') : ''
    }
    u = u.trim()
    if (u.startsWith('//')) u = 'https:' + u
    else if (u.startsWith('/')) u = BASE + u.slice(1)
    return u.startsWith('data:') ? '' : u
  }
  const pick = (s, re) => { const m = s.match(re); return m ? text(m[1]) : '' }

  // ---------- 列表 ----------
  /** 列表頁 → { items, pages }；items：{ id, kind, name, cover, remarks, score, year, tag } */
  function parseList(html) {
    const items = []
    const re = /<article\b[^>]*class="item\s+(movies|drama|tvshows)"[^>]*>([\s\S]*?)<\/article>/g
    let m
    while ((m = re.exec(html))) {
      const b = m[2]
      const link = b.match(/<h3>\s*<a\s+href="([^"]+)"[^>]*>([\s\S]*?)<\/a>/i)
      const id = link ? idOf(unescape(link[1])) : ''
      if (!id) continue
      const date = pick(b, /<div class="data">[\s\S]*?<span>([^<]*)<\/span>/i)
      items.push({
        id, kind: kindOf(id),
        name: text(link[2]),
        cover: imgOf(b),
        remarks: pick(b, /class="upinfo">([\s\S]*?)<\/div>/i) || pick(b, /class="quality">([\s\S]*?)<\/span>/i) || pick(b, /<div class="update">([\s\S]*?)<\/div>/i),
        score: pick(b, /class="rating">(?:<span[^>]*><\/span>)?([\s\S]*?)<\/div>/i),
        year: pick(b, /class="update upyear">([\s\S]*?)<\/div>/i) || (date.match(/(19|20)\d\d/) || [''])[0],
        tag: pick(b, /class="dramaleixing">([\s\S]*?)<\/div>/i),
      })
    }
    const pm = html.match(/頁面\s*(\d+)\s*of\s*(\d+)/)
    return { items, page: pm ? Number(pm[1]) : 1, pages: pm ? Number(pm[2]) : items.length ? 1 : 0 }
  }

  /** 搜尋結果頁（不分頁，一次全部）。只留電影、連續劇、電視劇系列 */
  function parseSearch(html) {
    const items = []
    const seen = new Set()
    const re = /<div class="result-item">([\s\S]*?)<\/article>/g
    let m
    while ((m = re.exec(html))) {
      const b = m[1]
      const a = b.match(/<div class="title">\s*<a\s+href="([^"]+)"[^>]*>([\s\S]*?)<\/a>/i)
      const id = a ? idOf(unescape(a[1])) : ''
      if (!id || seen.has(id)) continue
      seen.add(id)
      const dbl = [...b.matchAll(/<div class="dbl">([\s\S]*?)<\/div>/g)].map((x) => text(x[1]))
      items.push({
        id, kind: kindOf(id),
        name: text(a[2]),
        cover: imgOf(b),
        remarks: '',
        score: '',
        year: dbl.find((x) => /^(19|20)\d\d$/.test(x)) || '',
        tag: (dbl.find((x) => x.startsWith('分類：')) || '').replace('分類：', '') || pick(b, /<span class="(?:movies|drama|tvshows)">([^<]*)</i),
      })
    }
    return items
  }

  // ---------- 作品頁 ----------
  /** 從 s 的 from 位置（必須是 [ 或 {）找到對應的結尾，回傳那一段字串；會跳過字串裡的括號 */
  function balanced(s, from) {
    const open = s[from], close = open === '[' ? ']' : '}'
    let depth = 0, q = ''
    for (let i = from; i < s.length; i++) {
      const c = s[i]
      if (q) {
        if (c === '\\') i++
        else if (c === q) q = ''
        continue
      }
      if (c === '"' || c === "'") q = c
      else if (c === '[' || c === '{') depth++
      else if (c === ']' || c === '}') { depth--; if (depth === 0) return s.slice(from, i + 1) }
    }
    return ''
  }
  function jsonAfter(html, key) {
    const i = html.indexOf(key)
    if (i < 0) return null
    const j = html.slice(i + key.length).search(/[[{]/)
    if (j < 0) return null
    try { return JSON.parse(balanced(html, i + key.length + j)) } catch { return null }
  }

  /** 片源網址：base64；電影的會再多一層 encodeURIComponent */
  function decodeUrl(s) {
    if (!s) return ''
    let u
    try { u = b64(s) } catch { return '' }
    if (/^https?%3A/i.test(u)) { try { u = decodeURIComponent(u) } catch {} }
    return /^https?:\/\//i.test(u) ? u.trim() : ''
  }

  const dbls = (html) => {
    const box = (html.match(/<div class="dramacbox">([\s\S]*?)<\/div>\s*(?:<span><\/span>|<\/div>|<div class="sgeneros)/i) || [])[1] || ''
    return [...box.matchAll(/<div class="dbl">([\s\S]*?)<\/div>/g)].map((x) => text(x[1]).replace(/\s+/g, ' '))
  }
  const field = (lines, label) => { const l = lines.find((x) => x.startsWith(label + '：')); return l ? l.slice(label.length + 1).trim() : '' }

  /**
   * 作品頁 → {
   *   item, aka, blurb, info: [文字], tags: [{ name, q }], director, actors, score,
   *   sources: [{ name, episodes: [{ name, url }] }],   // 電影、連續劇
   *   seasons: [{ id, name, sub }],                     // 電視劇系列：各季（點了去連續劇頁）
   *   related: [item]
   * }
   */
  function parseDetail(html, id) {
    const kind = kindOf(id)
    const head = (html.match(/<div class="sheader">([\s\S]*?)<div class="(?:single_tabs|starstruck-ptype)"/i) || [])[1] || ''
    const name = pick(head, /<h1>([\s\S]*?)<\/h1>/i) || pick(html, /<meta property="og:title" content="([^"]*)"/i)
    const lines = dbls(html)
    const score = pick(html, /class="dt_rating_vgs"[^>]*>([\s\S]*?)<\/span>/i)
    const extra = [...head.matchAll(/<span[^>]*class='(?:country|runtime)'[^>]*>([\s\S]*?)<\/span>/g)].map((x) => text(x[1]))

    // 類型、地區等連結 → 可以點的標籤
    const tags = []
    const tagRe = /<a\s+href="[^"]*?\/(genre|region|cats|tvtype)\/([^/"]+)\/?"[^>]*>([\s\S]*?)<\/a>/g
    // 電影在 .sgeneros，連續劇在 .dramacbox 的「類型／地區」，都在標頭區塊裡（主演是 /cast/，不會比對到）
    for (const x of head.matchAll(tagRe)) {
      let v = x[2]
      try { v = decodeURIComponent(v) } catch {}
      const n = text(x[3])
      if (!n || tags.some((t) => t.name === n)) continue
      const key = x[1] === 'genre' ? 'genres' : x[1]
      tags.push({ name: n, q: { kind: key === 'tvtype' ? 'drama' : kind === 'drama' ? 'drama' : 'movies', [key]: v } })
    }

    const blurb = text((html.match(/class="wp-content"[^>]*>\s*<p>([\s\S]*?)<\/p>/i) || [])[1] || '') ||
      pick(html, /<meta name="description" content="([^"]*)"/i)
    const cf = (label) => pick(html, new RegExp(`<b class="variante">${label}<\\/b>\\s*<span class="valor">([\\s\\S]*?)<\\/span>`, 'i'))
    const persons = (title) => {
      // 這一段到下一個 <h2> 為止（裡面有好幾層 div，不能用 </div> 判斷結尾）
      const i = html.indexOf(`<h2>${title}</h2>`)
      if (i < 0) return []
      let sec = html.slice(i + 6, i + 30000)
      const end = sec.search(/<h2>|<div id="|<\/section>/)
      if (end > 0) sec = sec.slice(0, end)
      return [...sec.matchAll(/<div class="name">\s*<a[^>]*>([\s\S]*?)<\/a>/g)].map((x) => text(x[1]))
    }

    const item = {
      id, kind, name,
      cover: imgOf((head.match(/<div class="poster">([\s\S]*?)<\/div>/i) || [])[1] || ''),
      remarks: field(lines, '狀態') || field(lines, '畫質'),
      score: score && score !== '0' ? score : '',
      year: field(lines, '年份') || field(lines, '上映') || pick(head, /<span class="date"[^>]*>(\d{4})/i),
      tag: field(lines, '類型'),
    }
    const director = field(lines, '導演') || persons('導演').join('、')
    const actors = field(lines, '主演') || persons('演員').slice(0, 12).join('、')
    const info = [
      ...extra,
      ...lines.filter((l) => /^(地區|更新時間|類型)：/.test(l)),
      cf('IMDb 評分') ? `IMDb ${cf('IMDb 評分').replace(/\s+/g, ' ')}` : '',
    ].filter(Boolean)

    const d = {
      item, blurb, info, tags, director, actors,
      aka: field(lines, '別名') || cf('別名'),
      sources: kind === 'tvshows' ? [] : parseSources(html, kind),
      seasons: kind === 'tvshows' ? parseSeasons(html) : [],
      related: parseRelated(html, id),
    }
    if (!d.item.year && d.seasons.length) d.item.year = d.seasons[0].year
    return d
  }

  function parseSources(html, kind) {
    const raw = jsonAfter(html, 'videourls:')
    if (!Array.isArray(raw)) return []
    if (kind === 'movies' || (raw.length && !Array.isArray(raw[0]))) {
      // 電影：每個片源一個網址；名稱在選單 <li … data-idx='N'><span class='title'>HD 片源</span><span class='tuijian'>推薦10</span>
      const names = {}
      for (const x of html.matchAll(/data-idx='(\d+)'>([\s\S]*?)<\/li>/g)) {
        const t = pick(x[2], /<span class='title'>([\s\S]*?)<\/span>/i)
        const r = pick(x[2], /<span class='tuijian'>([\s\S]*?)<\/span>/i)
        // 「推薦10」「海外推薦11」留著；只有數字的（意義不明）不顯示
        names[x[1]] = [t, /\D/.test(r) ? r : ''].filter(Boolean).join(' ')
      }
      return raw.map((v, i) => {
        const type = String(v.type || '').toLowerCase()
        const url = decodeUrl(v.url)
        if (!url || (type !== 'hls' && type !== 'mp4' && type !== '')) return null
        const label = names[v.source ?? i] || `${v.qname || ''} 片源`.trim()
        return { name: `${i + 1}. ${label}`, episodes: [{ name: '正片', url }] }
      }).filter(Boolean)
    }
    // 連續劇：videourls[線路][集] = { name, url }；線路名稱在 tables[i].ht（HTML）
    const tables = jsonAfter(html, 'tables:') || []
    return raw.map((group, i) => {
      const eps = (Array.isArray(group) ? group : []).map((e) => ({ name: text(e.name) || '播放', url: decodeUrl(e.url) })).filter((e) => e.url)
      const label = text((tables[i] && tables[i].ht) || '').replace(/\s+\d+$/, '') || `片源 ${i + 1}`
      return eps.length ? { name: label, episodes: eps } : null
    }).filter(Boolean)
  }

  function parseSeasons(html) {
    const out = []
    for (const x of html.matchAll(/<div class='se-q'>\s*<a href="([^"]+)">([\s\S]*?)<\/a>/g)) {
      const id = idOf(unescape(x[1]))
      if (!id) continue
      const t = x[2]
      const num = pick(t, /<span class='se-t[^']*'>([\s\S]*?)<\/span>/i)
      const is = [...t.matchAll(/<i>([\s\S]*?)<\/i>/g)].map((y) => text(y[1]))
      const title = text(t.replace(/<span class='se-t[^']*'>[\s\S]*?<\/span>/, '').replace(/<i>[\s\S]*?<\/i>/g, ''))
      out.push({ id, name: title || `第 ${num} 季`, year: is.find((v) => /^\d{4}$/.test(v)) || '', sub: is.join(' · ') })
    }
    return out
  }

  /** 「猜你喜歡」（第一個分頁） */
  function parseRelated(html, self) {
    const i = html.indexOf('id="single_relacionados_b"')
    if (i < 0) return []
    let box = html.slice(i, i + 40000)
    const second = box.indexOf('class="relacion_tab', 60)
    if (second > 0) box = box.slice(0, second)
    const out = []
    for (const x of box.matchAll(/<article>\s*<a href="([^"]+)">([\s\S]*?)<\/a>\s*<\/article>/g)) {
      const id = idOf(unescape(x[1]))
      if (!id || id === self || out.some((o) => o.id === id)) continue
      const tag = (x[2].match(/<img\b[^>]*>/i) || [''])[0]
      out.push({ id, kind: kindOf(id), name: attr(tag, 'alt'), cover: imgOf(x[2]), remarks: '', score: '', year: '', tag: '' })
    }
    return out
  }

  const Site = { BASE, KINDS, TVTYPES, GENRES, REGIONS, ORDERS, years, listUrl, searchUrl, pageUrl, idOf, kindOf, parseList, parseSearch, parseDetail, decodeUrl, text }
  if (typeof module !== 'undefined' && module.exports) module.exports = Site
  else root.Site = Site
})(typeof window !== 'undefined' ? window : globalThis)
