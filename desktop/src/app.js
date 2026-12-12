'use strict'

// ================= 資料（網站 HTML，解析規則在 site.js） =================

// 用瀏覽器預覽（devserver）時網站沒有 CORS 標頭，經過 devserver 的 /proxy 轉一手；Electron 版由 net-policy 補標頭
const PROXY = location.protocol.startsWith('http') ? '/proxy?u=' : ''

async function getHtml(url) {
  const ctl = new AbortController()
  const timer = setTimeout(() => ctl.abort(), 20000)
  let res
  try {
    res = await fetch(PROXY ? PROXY + encodeURIComponent(url) : url, { signal: ctl.signal })
  } catch {
    throw new Error('網路錯誤，請檢查連線')
  } finally {
    clearTimeout(timer)
  }
  if (!res.ok) throw new Error(res.status === 404 ? '找不到這個頁面（可能已下架）' : `伺服器錯誤（HTTP ${res.status}）`)
  return res.text()
}

// 快取存太多就丟掉最舊的（Map 依加入順序）
function capCache(m, max) { while (m.size > max) m.delete(m.keys().next().value) }

// 列表快取 3 分鐘：返回上一頁、首頁重開時不用重抓
const listCache = new Map()
async function list(q, page = 1) {
  const url = Site.listUrl(q, page)
  const c = listCache.get(url)
  if (c && Date.now() - c.at < 3 * 60 * 1000) return c.data
  const data = Site.parseList(await getHtml(url))
  listCache.delete(url)
  listCache.set(url, { at: Date.now(), data })
  capCache(listCache, 120)
  return data
}

const detailCache = new Map()
async function detail(id) {
  const c = detailCache.get(id)
  if (c && Date.now() - c.at < 10 * 60 * 1000) return c.data
  const data = Site.parseDetail(await getHtml(Site.pageUrl(id)), id)
  if (!data.item.name) throw new Error('作品頁格式無法辨識')
  detailCache.delete(id)
  detailCache.set(id, { at: Date.now(), data })
  capCache(detailCache, 60)
  return data
}

async function search(w) {
  return Site.parseSearch(await getHtml(Site.searchUrl(w)))
}

/** 集數名稱：「01」→「第 01 集」，其他（正片、上、下…）照原樣 */
const epLabel = (name) => (/^\d+$/.test(name) ? `第 ${name} 集` : name)
const KIND_NAME = { movies: '電影', drama: '連續劇', tvshows: '電視劇系列' }

// ================= 本機儲存（收藏、紀錄、進度） =================

/**
 * 字串對字串的儲存區，用法和 localStorage 一樣。
 * 桌面版存在程式資料夾的 data/filmhub-data.json（主程序負責寫檔），程式更新、搬資料夾都不會掉。
 * 用瀏覽器開（devserver）時沒有 appData，才退回 localStorage。
 */
const kv = (() => {
  const native = window.appData
  if (!native) {
    return {
      getItem: (k) => localStorage.getItem(k),
      setItem: (k, v) => { try { localStorage.setItem(k, String(v)) } catch {} },
      removeItem: (k) => localStorage.removeItem(k),
      keys: () => Object.keys(localStorage),
      replace() {},
    }
  }
  const { data: loaded } = native.load()
  const data = Object.assign(Object.create(null), loaded)
  let timer = 0
  const save = () => {
    clearTimeout(timer)
    timer = setTimeout(() => native.save({ ...data }), 500)
  }
  // pagehide 在所有 beforeunload（例如播放頁存進度）之後才觸發，最後一次寫入不會漏掉
  window.addEventListener('pagehide', () => { clearTimeout(timer); native.saveNow({ ...data }) })
  return {
    getItem: (k) => (k in data ? data[k] : null),
    setItem(k, v) { data[k] = String(v); save() },
    removeItem(k) { if (k in data) { delete data[k]; save() } },
    keys: () => Object.keys(data),
    /** 還原備份後換成新資料（主程序已經寫好檔案） */
    replace(map) {
      clearTimeout(timer)
      for (const k of Object.keys(data)) delete data[k]
      Object.assign(data, map)
    },
  }
})()

// 作品 id 是網站路徑（movies/xxx、drama/123、tvshows/xxx）。
// 播放進度用「作品 + 集數名稱」當 key，不含線路：換線路可以接著看
const posKey = (id, ep) => `pos|${id}|${ep}`

const store = {
  get(k, def) {
    try { return JSON.parse(kv.getItem(k)) ?? def } catch { return def }
  },
  set(k, v) {
    kv.setItem(k, JSON.stringify(v))
  },
  favorites() { return this.get('favorites', []) },
  isFav(id) { return this.favorites().some((a) => a.id === id) },
  toggleFav(a) {
    let f = this.favorites()
    if (f.some((x) => x.id === a.id)) f = f.filter((x) => x.id !== a.id)
    else f.unshift(a)
    this.set('favorites', f)
  },
  // 待看清單：想看但還沒開始看的作品，新加的在前面
  later() { return this.get('watch_later', []) },
  isLater(id) { return this.later().some((a) => a.id === id) },
  toggleLater(a) {
    let l = this.later()
    if (l.some((x) => x.id === a.id)) l = l.filter((x) => x.id !== a.id)
    else l.unshift(a)
    this.set('watch_later', l)
  },
  /** 觀看紀錄：{ anime: 作品, source: 線路, episode: 集數索引, episodeName, finished?, dismissed? } */
  history() { return this.get('history', []) },
  last(id) { return this.history().find((h) => h.anime.id === id) },
  addHistory(item) {
    const h = this.history().filter((x) => x.anime.id !== item.anime.id)
    h.unshift(item)
    this.set('history', h.slice(0, 300))
  },
  /** 看完最後一集時標記 finished，不再出現在「繼續觀看」；重新播放任何一集（addHistory）就會變回未看完 */
  setFinished(id, finished) {
    const h = this.history()
    const x = h.find((x) => x.anime.id === id)
    if (!x || !!x.finished === finished) return
    x.finished = finished
    this.set('history', h)
  },
  /** 從「繼續觀看」移除（觀看紀錄保留）；重新播放任何一集就會回來 */
  setDismissed(id) {
    const h = this.history()
    const x = h.find((x) => x.anime.id === id)
    if (!x || x.dismissed) return
    x.dismissed = true
    this.set('history', h)
  },
  /** 一次加很多部到收藏，已經收藏的略過；回傳實際加了幾部 */
  addFavMany(list) {
    const f = this.favorites()
    const have = new Set(f.map((a) => a.id))
    const add = []
    for (const a of list) {
      if (have.has(a.id)) continue
      have.add(a.id)
      add.push({ ...a })
    }
    if (add.length) this.set('favorites', [...add, ...f])
    return add.length
  },
  /** 批量移除：kind＝favorites / later / history；觀看紀錄連播放進度一起刪 */
  removeMany(kind, ids) {
    const drop = new Set(ids)
    if (kind === 'favorites') this.set('favorites', this.favorites().filter((a) => !drop.has(a.id)))
    else if (kind === 'later') this.set('watch_later', this.later().filter((a) => !drop.has(a.id)))
    else if (kind === 'history') {
      this.set('history', this.history().filter((h) => !drop.has(h.anime.id)))
      kv.keys().filter((k) => k.startsWith('pos|') && drop.has(k.split('|')[1])).forEach((k) => kv.removeItem(k))
    }
  },
  clearHistory() {
    this.set('history', [])
    kv.keys().filter((k) => k.startsWith('pos|')).forEach((k) => kv.removeItem(k))
  },
  // 播放進度存成「秒數/片長」，例如 "754/1420"
  pos(id, ep) { return this.posInfo(id, ep).sec },
  posInfo(id, ep) {
    const [sec, dur] = String(kv.getItem(posKey(id, ep)) || '').split('/').map(Number)
    return { sec: sec || 0, dur: dur || 0 }
  },
  savePos(id, ep, sec, dur = 0) {
    const k = posKey(id, ep)
    const v = dur > 0 ? `${Math.floor(sec)}/${Math.floor(dur)}` : String(Math.floor(sec))
    sec > 0 ? kv.setItem(k, v) : kv.removeItem(k)
  },
  words() { return this.get('search_words', []) },
  addWord(w) { this.set('search_words', [w, ...this.words().filter((x) => x !== w)].slice(0, 20)) },
  /** 觀看紀錄最多 300 部，被擠出紀錄的作品，播放進度也一起刪掉 */
  prunePositions() {
    const ids = new Set(this.history().map((h) => h.anime.id))
    try {
      kv.keys().filter((k) => k.startsWith('pos|') && !ids.has(k.split('|')[1])).forEach((k) => kv.removeItem(k))
    } catch {}
  },
}
store.prunePositions()

/** 收藏、紀錄裡只存卡片要用的欄位 */
const slim = (a) => ({ id: a.id, kind: a.kind, name: a.name, cover: a.cover, remarks: a.remarks || '', score: a.score || '', year: a.year || '', tag: a.tag || '' })

// ================= 畫面工具 =================

const view = document.getElementById('view')
// 捲動的是外層 main（裡面有返回列和 view）
const scroller = document.getElementById('scroller')
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c])
const h = (html) => { const t = document.createElement('template'); t.innerHTML = html.trim(); return t.content.firstElementChild }
const loading = () => '<div class="center"><div class="spinner"></div></div>'

// 線條風格 SVG 圖示（stroke／fill 跟著文字顏色）
const ICONS = {
  play: '<path d="M7 4.5v15a1 1 0 0 0 1.5.9l12-7.5a1 1 0 0 0 0-1.8l-12-7.5A1 1 0 0 0 7 4.5z" fill="currentColor" stroke="none"/>',
  pause: '<rect x="6" y="4" width="4" height="16" rx="1.2" fill="currentColor" stroke="none"/><rect x="14" y="4" width="4" height="16" rx="1.2" fill="currentColor" stroke="none"/>',
  prev: '<path d="M18 5.5v13a1 1 0 0 1-1.6.8L8 13a1.2 1.2 0 0 1 0-2l8.4-6.3a1 1 0 0 1 1.6.8z" fill="currentColor" stroke="none"/><path d="M5 5v14"/>',
  next: '<path d="M6 5.5v13a1 1 0 0 0 1.6.8L16 13a1.2 1.2 0 0 0 0-2L7.6 4.7A1 1 0 0 0 6 5.5z" fill="currentColor" stroke="none"/><path d="M19 5v14"/>',
  volume: '<path d="M11 5 6 9H3v6h3l5 4z" fill="currentColor"/><path d="M15.5 8.5a5 5 0 0 1 0 7M18.5 5.5a9 9 0 0 1 0 13"/>',
  mute: '<path d="M11 5 6 9H3v6h3l5 4z" fill="currentColor"/><path d="m22 9-6 6M16 9l6 6"/>',
  expand: '<path d="M8 3H5a2 2 0 0 0-2 2v3M21 8V5a2 2 0 0 0-2-2h-3M16 21h3a2 2 0 0 0 2-2v-3M3 16v3a2 2 0 0 0 2 2h3"/>',
  shrink: '<path d="M8 3v3a2 2 0 0 1-2 2H3M21 8h-3a2 2 0 0 1-2-2V3M16 21v-3a2 2 0 0 1 2-2h3M3 16h3a2 2 0 0 1 2 2v3"/>',
  back: '<path d="m15 18-6-6 6-6"/>',
  close: '<path d="M18 6 6 18M6 6l12 12"/>',
  heart: '<path d="M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8l1 1.1L12 21.2l7.8-7.7 1-1.1a5.5 5.5 0 0 0 0-7.8z"/>',
  heartFill: '<path d="M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8l1 1.1L12 21.2l7.8-7.7 1-1.1a5.5 5.5 0 0 0 0-7.8z" fill="currentColor"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  check: '<path d="M20 6 9 17l-5-5"/>',
}
const icon = (name) => `<svg class="ic" viewBox="0 0 24 24" aria-hidden="true">${ICONS[name]}</svg>`

function errorBox(msg, retry) {
  const el = h(`<div class="center"><div>${esc(msg)}</div><button>重試</button></div>`)
  el.querySelector('button').onclick = retry
  return el
}

/**
 * 作品卡片。opts：
 * - href：點了去哪（預設作品頁）
 * - progress：0～1，封面底部顯示觀看進度條
 */
function card(a, sub, opts = {}) {
  const score = a.score && a.score !== '0' && a.score !== '0.0' ? `<span class="score">${esc(a.score)}</span>` : ''
  const badge = a.remarks ? `<div class="badge">${esc(a.remarks)}</div>` : ''
  const progress = opts.progress > 0 ? `<div class="progress"><i style="width:${Math.min(100, opts.progress * 100).toFixed(1)}%"></i></div>` : ''
  const kindTag = opts.kind ? `<span class="status kind-${esc(a.kind)}">${esc(KIND_NAME[a.kind] || '')}</span>` : ''
  if (sub === undefined) sub = [a.year, a.tag].filter(Boolean).join(' · ')
  const cover = a.cover ? `<img loading="lazy" src="${esc(a.cover)}" alt="" referrerpolicy="no-referrer">` : ''
  const el = h(`<div class="card">
    <div class="cover">${cover}${badge}${progress}${kindTag}${score}</div>
    <div class="name">${esc(a.name)}</div>
    ${sub ? `<div class="sub">${esc(sub)}</div>` : ''}
  </div>`)
  el.onclick = () => go(opts.href || `#/detail/${a.id}`)
  if (opts.onRemove) {
    const x = h(`<button class="remove" title="從繼續觀看移除" aria-label="從繼續觀看移除">${icon('close')}</button>`)
    x.onclick = (ev) => { ev.stopPropagation(); opts.onRemove() }
    el.querySelector('.cover').appendChild(x)
  }
  return el
}

/** 觀看紀錄的一筆 → 「第 03 集 12:34 / 23:40」和進度（0～1） */
function watchInfo(x) {
  const p = store.posInfo(x.anime.id, x.episodeName)
  if (x.finished) return { text: '已看完', progress: 0 }
  let text = x.anime.kind === 'movies' ? '' : epLabel(x.episodeName)
  if (p.sec > 0) text += `${text ? ' ' : ''}${fmt(p.sec)}${p.dur ? ` / ${fmt(p.dur)}` : ''}`
  return { text: text || '剛開始看', progress: p.sec > 0 && p.dur > 0 ? p.sec / p.dur : 0 }
}

function chips(label, options, selected, onSelect) {
  const el = h(`<div class="chips">${label ? `<span class="label">${esc(label)}</span>` : ''}</div>`)
  for (const [v, text] of options) {
    const b = h(`<button>${esc(text)}</button>`)
    if (String(v) === String(selected)) b.classList.add('on')
    b.onclick = () => onSelect(v)
    el.appendChild(b)
  }
  return el
}

/** 分頁載入的網格，捲到底自動載下一頁 */
function feed(container, q) {
  const grid = h('<div class="grid"></div>')
  const foot = h('<div></div>')
  container.append(grid, foot)
  let page = 0, pages = Infinity, busy = false, done = false
  const seen = new Set()
  const token = (route.token = {})
  async function more() {
    if (busy || done || route.token !== token) return
    busy = true
    foot.innerHTML = loading()
    try {
      const p = await list(q, page + 1)
      if (route.token !== token) return
      page = p.page || page + 1
      pages = p.pages
      for (const a of p.items) {
        if (seen.has(a.id)) continue
        seen.add(a.id)
        grid.appendChild(card(a))
      }
      done = !p.items.length || page >= pages
      foot.innerHTML = !seen.size ? '<div class="center">這裡什麼都沒有</div>' : done ? '<div class="center muted">沒有更多了</div>' : ''
      if (!done && scroller.scrollHeight <= scroller.clientHeight + 300) setTimeout(more, 0)
    } catch (e) {
      foot.replaceChildren(errorBox(e.message, () => { busy = false; more() }))
    } finally {
      busy = false
    }
  }
  route.onScroll = () => { if (scroller.scrollTop + scroller.clientHeight > scroller.scrollHeight - 700) more() }
  more()
}

// ================= 路由 =================

const route = { token: null, onScroll: null, cleanup: null }
scroller.addEventListener('scroll', () => route.onScroll && route.onScroll())

function go(hash) { location.hash = hash }

// ---------- 返回 ----------
// 自己記走過的頁面：要知道「有沒有上一頁」才能決定顯示返回列
const navStack = []
let replacing = false

/** 換掉目前這一頁、不留在返回紀錄裡（例如播放器裡換集） */
function goReplace(hash) {
  replacing = true
  location.replace(hash)
}

function trackNav() {
  const cur = location.hash || '#/home'
  if (replacing) {
    replacing = false
    if (navStack.length) navStack[navStack.length - 1] = cur
    else navStack.push(cur)
  } else if (navStack.length >= 2 && navStack[navStack.length - 2] === cur) {
    navStack.pop() // 按了返回
  } else if (navStack[navStack.length - 1] !== cur) {
    navStack.push(cur)
  }
}

const canGoBack = () => navStack.length > 1

/** 返回上一頁；沒有上一頁就去 fallback */
function goBack(fallback = '#/home') {
  if (canGoBack()) history.back()
  else if (location.hash !== fallback) goReplace(fallback)
}

const backbar = document.getElementById('backbar')
backbar.querySelector('.back-btn').onclick = () => goBack()

// 滑鼠側鍵（上一頁／下一頁）、Alt+←、Backspace
window.addEventListener('mouseup', (e) => {
  if (e.button === 3) { e.preventDefault(); goBack() }
  else if (e.button === 4) { e.preventDefault(); history.forward() }
})
window.addEventListener('keydown', (e) => {
  const typing = /^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName) && e.target.type !== 'range'
  if ((e.altKey && e.key === 'ArrowLeft') || (e.key === 'Backspace' && !typing)) {
    if (document.fullscreenElement) return
    e.preventDefault()
    goBack()
  }
})

function render() {
  if (route.cleanup) { route.cleanup(); route.cleanup = null }
  route.onScroll = null
  route.token = {}
  trackNav()
  scroller.scrollTop = 0
  const [path, qs] = location.hash.slice(1).split('?')
  const parts = path.split('/').filter(Boolean)
  const params = new URLSearchParams(qs || '')
  const tab = parts[0] || 'home'
  // 播放器有自己的返回按鈕
  backbar.classList.toggle('show', canGoBack() && tab !== 'play')
  // 全螢幕只給播放器用：換集（還是播放頁）就維持全螢幕，離開播放器才退出
  if (document.fullscreenElement && tab !== 'play') document.exitFullscreen()
  document.querySelectorAll('.sidebar a[data-tab]').forEach((a) => a.classList.toggle('active', a.dataset.tab === tab))
  view.innerHTML = ''
  // 作品 id 是兩段路徑：#/detail/movies/xxx、#/play/drama/123/<線路>/<集>
  const id = parts.slice(1, 3).join('/')
  switch (tab) {
    case 'browse': return pageBrowse()
    case 'rank': return pageRank()
    case 'search': return pageSearch(params.get('q') || '')
    case 'favorites': return pageLocal('favorites')
    case 'later': return pageLocal('later')
    case 'history': return pageLocal('history')
    case 'changelog': return pageChangelog()
    case 'data': return pageData()
    case 'list': return pageList(params.get('title') || '', JSON.parse(params.get('q') || '{}'))
    case 'detail': return pageDetail(id)
    case 'play': return pagePlay(id, Number(parts[3]) || 0, Number(parts[4]) || 0, Number(params.get('t')) || 0)
    default: return pageHome()
  }
}
window.addEventListener('hashchange', render)

const listHref = (title, q) => `#/list?title=${encodeURIComponent(title)}&q=${encodeURIComponent(JSON.stringify(q))}`

// ================= 頁面 =================

const HOME_ROWS = [
  ['熱門電影', { kind: 'movies', cats: 'popular-movies' }],
  ['本月熱門電影', { kind: 'movies', orderby: 'month' }],
  ['最新上架電影', { kind: 'movies' }],
  ['最近更新連續劇', { kind: 'drama', orderby: 'modified' }],
  ['本週熱門韓劇', { kind: 'drama', tvtype: 'krdrama', orderby: 'week' }],
  ['本週熱門美劇', { kind: 'drama', tvtype: 'usdrama', orderby: 'week' }],
  ['本週熱門陸劇', { kind: 'drama', tvtype: 'cndrama', orderby: 'week' }],
  ['本週熱門日劇', { kind: 'drama', tvtype: 'jpdrama', orderby: 'week' }],
  ['本週熱門動漫', { kind: 'drama', tvtype: 'anime', orderby: 'week' }],
  ['電視劇系列', { kind: 'tvshows' }],
]

function rowSection(title, moreHref) {
  const head = h(`<h2>${esc(title)}${moreHref ? '<span class="more">更多 ›</span>' : ''}</h2>`)
  if (moreHref) head.querySelector('.more').onclick = () => go(moreHref)
  const row = h('<div class="row"></div>')
  return [head, row]
}

function pageHome() {
  const token = route.token
  const later = store.later().slice(0, 18)
  if (later.length) {
    const [head, row] = rowSection('待看清單')
    head.appendChild(h('<span class="more">全部 ›</span>')).onclick = () => go('#/later')
    later.forEach((x) => row.appendChild(card(x)))
    view.append(head, row)
  }
  // 最後一集已經看完的、自己移除的不顯示
  const hist = store.history().filter((x) => !x.finished && !x.dismissed).slice(0, 18)
  if (hist.length) {
    const [head, row] = rowSection('繼續觀看')
    // 點了直接從上次的位置繼續播；✕ 從這裡移除
    hist.forEach((x) => {
      const w = watchInfo(x)
      const c = card({ ...x.anime, remarks: '' }, w.text, {
        progress: w.progress,
        href: `#/play/${x.anime.id}/${x.source}/${x.episode}`,
        onRemove: () => {
          store.setDismissed(x.anime.id)
          c.remove()
          if (!row.children.length) { head.remove(); row.remove() }
        },
      })
      row.appendChild(c)
    })
    view.append(head, row)
  }
  // 每一列各自載入，先載好的先顯示（順序固定）
  let next = 0
  const slots = HOME_ROWS.map(([title, q]) => {
    const [head, row] = rowSection(title, listHref(title, q))
    row.innerHTML = loading()
    view.append(head, row)
    return { title, q, head, row }
  })
  const worker = async () => {
    while (next < slots.length) {
      const s = slots[next++]
      try {
        const p = await list(s.q)
        if (route.token !== token) return
        s.row.innerHTML = ''
        p.items.slice(0, 20).forEach((a) => s.row.appendChild(card(a)))
        if (!p.items.length) { s.head.remove(); s.row.remove() }
      } catch (e) {
        if (route.token !== token) return
        s.row.replaceChildren(errorBox(e.message, render))
      }
    }
  }
  for (let i = 0; i < 4; i++) worker()
}

const browseState = { kind: 'movies', tvtype: '', genres: '', region: '', dtyear: '', orderby: '' }

function pageBrowse() {
  const draw = () => {
    route.token = {}
    view.innerHTML = '<h1>分類</h1>'
    const set = (k) => (v) => {
      browseState[k] = v
      // 換類別時清掉只屬於另一個類別的篩選
      if (k === 'kind') Object.assign(browseState, { tvtype: '', genres: '', region: '', dtyear: '', orderby: '' })
      draw()
    }
    view.appendChild(chips('類別', Site.KINDS, browseState.kind, set('kind')))
    const k = browseState.kind
    if (k === 'drama') view.appendChild(chips('地區', Site.TVTYPES, browseState.tvtype, set('tvtype')))
    if (k === 'movies') {
      view.appendChild(chips('類型', Site.GENRES, browseState.genres, set('genres')))
      view.appendChild(chips('地區', Site.REGIONS, browseState.region, set('region')))
    }
    if (k !== 'tvshows') {
      view.appendChild(chips('年份', Site.years(), browseState.dtyear, set('dtyear')))
      view.appendChild(chips('排序', Site.ORDERS, browseState.orderby, set('orderby')))
    }
    view.appendChild(h('<div style="height:10px"></div>'))
    const q = { kind: k }
    for (const key of ['tvtype', 'genres', 'region', 'dtyear', 'orderby']) if (browseState[key]) q[key] = browseState[key]
    feed(view, q)
  }
  draw()
}

const RANKS = [
  ['電影', { kind: 'movies' }],
  ['連續劇', { kind: 'drama' }],
  ['韓劇', { kind: 'drama', tvtype: 'krdrama' }],
  ['美劇', { kind: 'drama', tvtype: 'usdrama' }],
  ['陸劇', { kind: 'drama', tvtype: 'cndrama' }],
  ['日劇', { kind: 'drama', tvtype: 'jpdrama' }],
  ['動漫', { kind: 'drama', tvtype: 'anime' }],
]
const RANK_ORDERS = [['day', '今日'], ['week', '本週'], ['month', '本月'], ['view', '總排行'], ['rating', '評分']]
const rankState = { i: 0, orderby: 'week' }

function pageRank() {
  route.token = {}
  view.innerHTML = '<h1>排行榜</h1>'
  view.appendChild(chips('類別', RANKS.map(([t], i) => [i, t]), rankState.i, (v) => { rankState.i = Number(v); pageRank() }))
  view.appendChild(chips('時間', RANK_ORDERS, rankState.orderby, (v) => { rankState.orderby = v; pageRank() }))
  view.appendChild(h('<div style="height:10px"></div>'))
  feed(view, { ...RANKS[rankState.i][1], orderby: rankState.orderby })
}

function pageList(title, q) {
  view.innerHTML = `<h1>${esc(title)}</h1>`
  feed(view, q)
}

async function pageSearch(q) {
  const token = route.token
  view.innerHTML = '<h1>搜尋</h1>'
  const box = h('<div class="search-box"><input placeholder="片名（繁體、簡體、英文都可以）後按 Enter" /><button class="primary">搜尋</button></div>')
  const input = box.querySelector('input')
  input.value = q
  const submit = () => {
    const w = input.value.trim()
    if (!w) return
    store.addWord(w)
    go(`#/search?q=${encodeURIComponent(w)}`)
  }
  input.onkeydown = (e) => { if (e.key === 'Enter') submit() }
  box.querySelector('button').onclick = submit
  view.appendChild(box)
  setTimeout(() => input.focus(), 0)
  if (!q) {
    const words = store.words()
    if (words.length) {
      view.appendChild(h('<div class="muted" style="margin-bottom:8px">搜尋紀錄</div>'))
      view.appendChild(chips('', words.map((w) => [w, w]), null, (w) => go(`#/search?q=${encodeURIComponent(w)}`)))
    }
    return
  }
  const out = h(`<div>${loading()}</div>`)
  view.appendChild(out)
  try {
    const items = await search(q)
    if (route.token !== token) return
    if (!items.length) { out.innerHTML = '<div class="center">找不到相關的作品，換個片名試試（繁體、簡體、英文都可以）</div>'; return }
    out.innerHTML = `<div class="muted" style="margin-bottom:10px">找到 ${items.length} 部</div>`
    const grid = h('<div class="grid"></div>')
    items.forEach((a) => grid.appendChild(card(a, undefined, { kind: true })))
    out.appendChild(grid)
  } catch (e) {
    if (route.token === token) out.replaceChildren(errorBox(e.message, render))
  }
}

const LOCAL_PAGES = {
  favorites: { title: '收藏', empty: '還沒有收藏，在作品頁按「收藏」加入' },
  later: { title: '待看清單', empty: '待看清單是空的，在作品頁按「＋ 待看」加入' },
  history: { title: '觀看紀錄', empty: '還沒有觀看紀錄' },
}

/** 收藏、待看清單、觀看紀錄。「批量管理」：點卡片勾選（Shift 連選），一次移除 */
function pageLocal(kind, manage = false, note = '') {
  const page = LOCAL_PAGES[kind]
  view.innerHTML = ''
  const head = h(`<h1 class="local-head">${page.title}</h1>`)
  view.appendChild(head)
  const list = () => (kind === 'favorites' ? store.favorites() : kind === 'later' ? store.later() : store.history())
  const items = kind === 'history'
    ? store.history().map((x) => {
      const w = watchInfo(x)
      return [{ ...x.anime, remarks: '' }, w.text, { progress: w.progress, kind: true }]
    })
    : list().map((a) => [a, undefined, { kind: true }])
  if (!items.length) {
    view.appendChild(h(`<div class="center">${page.empty}</div>`))
    return
  }
  const tools = h('<div class="head-tools"></div>')
  head.appendChild(tools)
  const grid = h(`<div class="grid${manage ? ' managing' : ''}"></div>`)
  if (!manage) {
    const m = h(`<button class="manage">${icon('check')}批量管理</button>`)
    m.onclick = () => pageLocal(kind, true)
    tools.appendChild(m)
    if (kind === 'history') {
      const b = h('<button>清除全部紀錄</button>')
      b.onclick = () => { if (confirm('確定清除所有觀看紀錄和播放進度？')) { store.clearHistory(); render() } }
      tools.appendChild(b)
    }
    items.forEach(([a, sub, opts]) => grid.appendChild(card(a, sub, opts)))
    view.appendChild(grid)
    return
  }

  const selected = new Set()
  let last = -1
  const verb = kind === 'history' ? '刪除' : '移除'
  const bar = h(`<div class="manage-bar" role="toolbar" aria-label="批量管理">
    <span class="count" aria-live="polite"></span>
    <button class="all"></button>
    ${kind === 'favorites' ? '' : `<button class="fav" disabled>${icon('heart')}<span></span></button>`}
    <button class="danger del" disabled></button>
    <button class="primary done">完成</button>
  </div>`)
  const draw = () => {
    const n = selected.size
    bar.querySelector('.count').textContent = n ? `已選 ${n} 部` : note || '點作品來選取（按住 Shift 可以連選）'
    if (n) note = ''
    bar.querySelector('.all').textContent = n === items.length ? '全部取消' : '全選'
    const del = bar.querySelector('.del')
    del.disabled = !n
    del.textContent = n ? `${verb}（${n}）` : verb
    const fav = bar.querySelector('.fav')
    if (fav) {
      fav.disabled = !n
      fav.querySelector('span').textContent = n ? `加到收藏（${n}）` : '加到收藏'
    }
  }
  const cards = items.map(([a, sub, opts], i) => {
    const el = card(a, sub, opts || {})
    el.classList.add('selectable')
    el.setAttribute('role', 'checkbox')
    el.setAttribute('aria-checked', 'false')
    el.tabIndex = 0
    el.querySelector('.cover').appendChild(h(`<span class="check" aria-hidden="true">${icon('check')}</span>`))
    // 待看、觀看紀錄裡已經收藏的，右下角標一顆愛心
    if (kind !== 'favorites' && store.isFav(a.id)) {
      el.querySelector('.cover').appendChild(h(`<span class="fav-mark" title="已收藏">${icon('heartFill')}</span>`))
    }
    const set = (on) => {
      if (on) selected.add(a.id)
      else selected.delete(a.id)
      el.classList.toggle('selected', on)
      el.setAttribute('aria-checked', String(on))
    }
    el.onclick = (ev) => {
      const on = !selected.has(a.id)
      // Shift＋點：從上一次點的那張到這張，全部設成同一個狀態
      if (ev.shiftKey && last >= 0) {
        const [from, to] = last < i ? [last, i] : [i, last]
        for (let j = from; j <= to; j++) cards[j].set(on)
      } else {
        set(on)
      }
      last = i
      draw()
    }
    el.onkeydown = (ev) => {
      if (ev.key === ' ' || ev.key === 'Enter') { ev.preventDefault(); el.click() }
    }
    grid.appendChild(el)
    return { set }
  })
  bar.querySelector('.all').onclick = () => {
    const on = selected.size !== items.length
    cards.forEach((c) => c.set(on))
    draw()
  }
  bar.querySelector('.del').onclick = () => {
    const n = selected.size
    const ask = kind === 'history' ? `要刪除 ${n} 部的觀看紀錄和播放進度嗎？` : `要把 ${n} 部從${page.title}移除嗎？`
    if (!n || !confirm(ask)) return
    store.removeMany(kind, selected)
    pageLocal(kind, list().length > 0, `已${verb} ${n} 部`)
  }
  const favBtn = bar.querySelector('.fav')
  if (favBtn) {
    favBtn.onclick = () => {
      const pick = list().map((x) => (kind === 'history' ? x.anime : x)).filter((a) => selected.has(a.id))
      const added = store.addFavMany(pick)
      const had = pick.length - added
      pageLocal(kind, true, added
        ? `已加入收藏 ${added} 部${had ? `（${had} 部原本就在收藏）` : ''}`
        : '選的作品都已經在收藏裡')
    }
  }
  bar.querySelector('.done').onclick = () => pageLocal(kind)
  draw()
  view.appendChild(bar)
  view.appendChild(grid)
}

async function pageDetail(id) {
  const token = route.token
  view.innerHTML = loading()
  let d
  try {
    d = await detail(id)
  } catch (e) {
    if (route.token === token) view.replaceChildren(errorBox(e.message, render))
    return
  }
  if (route.token !== token) return
  const a = d.item
  const last = store.last(id)
  let source = last && last.source < d.sources.length ? last.source : 0

  const info = [a.year, a.tag, ...d.info.filter((x) => !x.startsWith('類型：'))].filter(Boolean).join(' · ')
  const el = h(`<div>
    <div class="detail-head">
      ${a.cover ? `<img class="poster" src="${esc(a.cover)}" alt="" referrerpolicy="no-referrer">` : ''}
      <div class="meta">
        <h1>${esc(a.name)}${a.score ? ` <span class="detail-score">${esc(a.score)}</span>` : ''}</h1>
        ${d.aka && d.aka !== a.name ? `<div class="muted">${esc(d.aka)}</div>` : ''}
        ${info ? `<div class="muted">${esc(info)}</div>` : ''}
        ${a.remarks ? `<div style="color:var(--accent)">${esc(a.remarks)}</div>` : ''}
        <div class="tags"></div>
        ${d.director ? `<div class="muted">導演：${esc(d.director)}</div>` : ''}
        ${d.actors ? `<div class="muted">主演：${esc(d.actors)}</div>` : ''}
        <div class="blurb">${esc(d.blurb)}</div>
        <div class="actions"></div>
      </div>
    </div>
    <div class="eps-area"></div>
    <div class="related"></div>
  </div>`)
  const tags = el.querySelector('.tags')
  d.tags.forEach((t) => {
    const x = h(`<span>${esc(t.name)}</span>`)
    x.onclick = () => go(listHref(t.name, t.q))
    tags.appendChild(x)
  })

  const actions = el.querySelector('.actions')
  const area = el.querySelector('.eps-area')
  const movie = a.kind === 'movies'
  const draw = () => {
    actions.innerHTML = ''
    if (d.sources.length) {
      const resume = last && last.source === source && last.episode < d.sources[source].episodes.length ? last : null
      const play = h(`<button class="primary">${icon('play')}${resume && !movie ? `繼續看${esc(epLabel(resume.episodeName))}` : resume ? '繼續播放' : '開始播放'}</button>`)
      play.onclick = () => go(`#/play/${id}/${source}/${resume ? resume.episode : 0}`)
      actions.appendChild(play)
    }
    const fav = h(`<button class="${store.isFav(id) ? 'is-on' : ''}">${store.isFav(id) ? `${icon('heartFill')}已收藏` : `${icon('heart')}收藏`}</button>`)
    fav.onclick = () => { store.toggleFav(slim(a)); draw() }
    actions.appendChild(fav)
    const later = h(`<button class="${store.isLater(id) ? 'is-on' : ''}">${store.isLater(id) ? `${icon('check')}已在待看` : `${icon('plus')}待看`}</button>`)
    later.onclick = () => { store.toggleLater(slim(a)); draw() }
    actions.appendChild(later)

    area.innerHTML = ''
    // 電視劇系列：列出各季，點了去那一季的連續劇頁
    if (a.kind === 'tvshows') {
      if (!d.seasons.length) { area.appendChild(h('<div class="center">這個系列暫時沒有可以看的季</div>')); return }
      area.appendChild(h('<h2>選擇季數</h2>'))
      const grid = h('<div class="grid"></div>')
      d.seasons.forEach((s) => grid.appendChild(card({ ...a, id: s.id, name: s.name, remarks: '', score: '' }, s.sub)))
      area.appendChild(grid)
      return
    }
    if (!d.sources.length) {
      area.appendChild(h('<div class="center">這部作品暫時沒有播放來源</div>'))
      return
    }
    // 電影：每個片源只有一個網址，直接列成按鈕；看不了就換下一個
    if (movie) {
      area.appendChild(h('<h2>片源<span class="h2-note">播放不順或無法播放時，換一個片源試試</span></h2>'))
      const eps = h('<div class="episodes wide"></div>')
      d.sources.forEach((s, i) => {
        const b = h(`<button title="${esc(s.name)}">${esc(s.name)}</button>`)
        if (last && last.source === i) b.classList.add('on')
        b.onclick = () => go(`#/play/${id}/${i}/0`)
        eps.appendChild(b)
      })
      area.appendChild(eps)
      return
    }
    area.appendChild(h('<h2>選集</h2>'))
    if (d.sources.length > 1) area.appendChild(chips('片源', d.sources.map((s, i) => [i, s.name]), source, (v) => { source = Number(v); draw() }))
    const eps = h('<div class="episodes"></div>')
    d.sources[source].episodes.forEach((e, i) => {
      const b = h(`<button title="${esc(e.name)}">${esc(e.name)}</button>`)
      if (last && last.episodeName === e.name) b.classList.add('on')
      b.onclick = () => go(`#/play/${id}/${source}/${i}`)
      eps.appendChild(b)
    })
    area.appendChild(eps)
  }
  draw()
  view.replaceChildren(el)

  if (d.related.length) {
    const box = el.querySelector('.related')
    const [head, row] = rowSection('猜你喜歡')
    d.related.forEach((x) => row.appendChild(card(x, '')))
    box.append(head, row)
  }
}

/** 在另一條線路找同一集：先比集數名稱，找不到就用同樣的位置 */
function sameEpisode(src, name, idx) {
  const i = src.episodes.findIndex((e) => e.name === name)
  if (i >= 0) return i
  return idx < src.episodes.length ? idx : -1
}

// ---------- 片源預先檢查：開播時同時測每個片源的播放清單，壞的先跳過、換片源時先換快的 ----------
// 播放清單抓得到不代表影片片段一定抓得到，所以還是保留出錯／卡住自動換的機制
const probeCache = new Map() // `${id}|${集數名稱}` → { at, done, res: Map(片源 → 毫秒；-1＝連不上), listeners }
async function probeUrl(url) {
  if (!/\.m3u8(\?|$)/i.test(url)) return null // mp4 之類不測
  const ctl = new AbortController()
  const timer = setTimeout(() => ctl.abort(), 6000)
  const t0 = performance.now()
  try {
    const r = await fetch(url, { signal: ctl.signal, cache: 'no-store' })
    if (!r.ok) return -1
    return (await r.text()).trimStart().startsWith('#EXTM3U') ? Math.round(performance.now() - t0) : -1
  } catch {
    return -1
  } finally {
    clearTimeout(timer)
  }
}
/** 測這一集所有片源（5 分鐘內不重測）；listener(片源, 毫秒) 每測完一個呼叫一次，已經有的結果會先補給它 */
function probeSources(id, d, epName, ep, listener) {
  const key = `${id}|${epName}`
  let p = probeCache.get(key)
  if (!p || Date.now() - p.at > 5 * 60 * 1000) {
    p = { at: Date.now(), done: false, res: new Map(), listeners: new Set() }
    probeCache.delete(key)
    probeCache.set(key, p)
    capCache(probeCache, 40)
    const jobs = d.sources.map((s, k) => [k, s.episodes[sameEpisode(s, epName, ep)]]).filter(([, e]) => e)
    let next = 0
    const worker = async () => {
      while (next < jobs.length) {
        const [k, e] = jobs[next++]
        const v = await probeUrl(e.url)
        if (v == null) continue
        p.res.set(k, v)
        p.listeners.forEach((fn) => fn(k, v))
      }
    }
    Promise.all(Array.from({ length: 8 }, worker)).then(() => { p.done = true; p.listeners.clear() })
  }
  p.res.forEach((v, k) => listener(k, v))
  if (!p.done) p.listeners.add(listener)
  return p.res
}

// 自動換線路：同一集從哪條線路開始試、試過哪些（全部失敗就停，不要無限輪迴）
let autoSwitch = null

async function pagePlay(id, source, ep, startAt) {
  const token = route.token
  view.innerHTML = loading()
  let d
  try {
    d = await detail(id)
  } catch (e) {
    if (route.token !== token) return
    // 全螢幕時換集失敗：退出全螢幕，不然只看得到黑畫面
    if (document.fullscreenElement) document.exitFullscreen()
    view.replaceChildren(errorBox(e.message, render))
    return
  }
  if (route.token !== token) return
  const src = d.sources[source]
  if (!src || !src.episodes[ep]) { goReplace(`#/detail/${id}`); return }
  const a = d.item
  const e = src.episodes[ep]
  const movie = a.kind === 'movies'
  store.addHistory({ anime: slim(a), source, episode: ep, episodeName: e.name })
  if (!autoSwitch || autoSwitch.key !== `${id}|${e.name}`) autoSwitch = { key: `${id}|${e.name}`, tried: new Set() }
  autoSwitch.tried.add(source)

  // 控制列全部疊在影片上（video-wrap 裡），全螢幕時 video-wrap 蓋滿整個畫面
  const multi = src.episodes.length > 1
  const title = `${a.name}${movie ? '' : `　${epLabel(e.name)}`}`
  const el = h(`<div class="player-page">
    <div class="player-main">
      <div class="video-wrap">
        <video autoplay disablepictureinpicture></video>
        <div class="toast" style="opacity:0"></div>
        <div class="ctrl">
          <div class="ctrl-top"><button class="back-in" title="返回" aria-label="返回">${icon('back')}</button><span class="ctrl-title">${esc(title)}</span><span class="ctrl-src">${esc(src.name)}</span></div>
          <div class="ctrl-click"></div>
          <div class="panel src-panel">
            <div class="panel-head"><b>片源</b><span class="muted">看不了或很卡就換一個</span><button class="panel-close" aria-label="關閉">${icon('close')}</button></div>
            <div class="episodes wide src-list"></div>
          </div>
          <div class="panel ep-panel">
            <div class="panel-head"><b>選集</b><span class="muted">${esc(src.name)}</span><button class="panel-close" aria-label="關閉">${icon('close')}</button></div>
            <div class="episodes"></div>
          </div>
          <div class="panel speed-panel">
            <div class="panel-head"><b>播放速度</b><button class="panel-close" aria-label="關閉">${icon('close')}</button></div>
            <div class="opts speed-opts"></div>
          </div>
          <div class="ctrl-bottom">
            <div class="seek"><div class="seek-buf"></div><div class="seek-play"></div><div class="seek-knob"></div><div class="seek-tip"></div></div>
            <div class="ctrl-row">
              <button class="c-play" title="播放／暫停（空白鍵）" aria-label="播放／暫停">${icon('play')}</button>
              ${multi ? `<button class="c-prev" title="上一集（P）" aria-label="上一集">${icon('prev')}</button><button class="c-next" title="下一集（N）" aria-label="下一集">${icon('next')}</button>` : ''}
              <span class="c-time">0:00 / 0:00</span>
              <button class="c-mute" title="靜音" aria-label="靜音">${icon('volume')}</button><input class="c-vol" type="range" min="0" max="1" step="0.05">
              <span class="grow"></span>
              ${d.sources.length > 1 ? '<button class="c-src" title="換片源（L）">片源</button>' : ''}
              <button class="c-speed" title="播放速度">1x</button>
              ${multi ? '<button class="c-eps" title="選集">選集</button>' : ''}
              <button class="c-fs" title="全螢幕（F／雙擊影片）" aria-label="全螢幕">${icon('expand')}</button>
            </div>
          </div>
        </div>
      </div>
      <div class="player-title">
        <button class="back">${icon('back')}返回</button>
        <h1>${esc(title)}</h1>
      </div>
      <div class="keys">空白鍵 暫停／播放　← → 快退／快進 10 秒　↑ ↓ 音量　F 全螢幕　N 下一集　P 上一集　L 換下一個片源　Esc 關閉面板／離開全螢幕</div>
    </div>
    <div class="player-side"><b>${movie ? '片源' : '選集'}</b>${movie ? '' : `<span class="muted">（${esc(src.name)}）</span>`}<div class="episodes side-list" style="margin-top:10px"></div></div>
  </div>`)
  const $ = (q) => el.querySelector(q)
  const wrap = $('.video-wrap')
  const video = $('video')
  const toast = $('.toast')
  let toastTimer
  const showToast = (t, ms = 1600) => {
    toast.textContent = t
    toast.style.opacity = 1
    clearTimeout(toastTimer)
    toastTimer = setTimeout(() => { toast.style.opacity = 0 }, ms)
  }

  // 換集、換片源用 replace：返回時直接回到進播放器前的那一頁
  const goEp = (i) => { if (i >= 0 && i < src.episodes.length) goReplace(`#/play/${id}/${source}/${i}`) }
  const goSource = (k, keepTime = true) => {
    const s = d.sources[k]
    if (!s || k === source) return
    const i = sameEpisode(s, e.name, ep)
    if (i < 0) { showToast(`「${s.name}」沒有這一集`); return }
    const t = keepTime && video.currentTime > 5 ? Math.floor(video.currentTime) : 0
    goReplace(`#/play/${id}/${k}/${i}${t ? `?t=${t}` : ''}`)
  }
  let probe = new Map() // 片源預先檢查的結果（下面開始播放後才開始測）
  /** 自動換到還沒試過、有這一集的片源：預先檢查過的先換快的，確定連不上的跳過；都沒有了就回傳 false */
  const tryNextSource = () => {
    const cands = []
    for (let n = 1; n < d.sources.length; n++) {
      const k = (source + n) % d.sources.length
      if (autoSwitch.tried.has(k) || sameEpisode(d.sources[k], e.name, ep) < 0 || probe.get(k) < 0) continue
      cands.push(k)
    }
    // 測過的照速度排在前面，還沒測完的照原本順序排後面（sort 是穩定排序）
    cands.sort((a, b) => (probe.get(a) ?? 1e9) - (probe.get(b) ?? 1e9))
    const k = cands[0]
    if (k == null) return false
    showToast(`這個片源無法播放，自動換到「${d.sources[k].name}」`, 2500)
    setTimeout(() => { if (route.token === token) goSource(k) }, 900)
    return true
  }
  $('.back').onclick = () => goBack(`#/detail/${id}`)
  $('.back-in').onclick = () => { if (document.fullscreenElement) document.exitFullscreen(); goBack(`#/detail/${id}`) }
  if (multi) {
    const p = $('.c-prev'), n = $('.c-next')
    p.disabled = ep <= 0
    n.disabled = ep >= src.episodes.length - 1
    p.onclick = () => goEp(ep - 1)
    n.onclick = () => goEp(ep + 1)
  }

  // 片源清單（影片上的面板；電影的右邊欄也是片源）
  const fillSources = (box) => d.sources.forEach((s, k) => {
    const has = sameEpisode(s, e.name, ep) >= 0
    const b = h(`<button title="${esc(s.name)}" data-k="${k}">${esc(s.name)}</button>`)
    if (k === source) b.classList.add('on')
    b.disabled = !has
    b.onclick = () => goSource(k)
    box.appendChild(b)
  })
  fillSources($('.src-list'))
  const fillEps = (box) => src.episodes.forEach((x, i) => {
    const b = h(`<button title="${esc(x.name)}">${esc(x.name)}</button>`)
    if (i === ep) b.classList.add('on')
    b.onclick = () => goEp(i)
    box.appendChild(b)
  })
  fillEps($('.ep-panel .episodes'))
  if (movie) { $('.side-list').classList.add('wide'); fillSources($('.side-list')) } else fillEps($('.side-list'))
  view.replaceChildren(el)
  $('.player-side .on')?.scrollIntoView({ block: 'center' })

  // ---------- 播放：mp4 直接播，m3u8 用 hls.js（Chromium 不支援 HLS） ----------
  let hls = null
  let started = false
  const start = startAt || store.pos(id, e.name)
  let failed = false
  const fail = (why) => {
    if (route.token !== token || failed) return
    failed = true
    if (!tryNextSource()) showToast(`${why}，請換其他片源`, 4000)
  }
  if (!/\.m3u8(\?|$)/i.test(e.url)) {
    video.src = e.url
  } else if (window.Hls && Hls.isSupported()) {
    // 往前最多預載 60 秒；已經播過的只留 90 秒在記憶體
    hls = new Hls({ maxBufferLength: 60, backBufferLength: 90, fragLoadingMaxRetry: 4, manifestLoadingMaxRetry: 2, levelLoadingMaxRetry: 2 })
    let netRetry = 0, mediaRetry = 0
    hls.loadSource(e.url)
    hls.attachMedia(video)
    hls.on(Hls.Events.ERROR, (_, data) => {
      if (!data.fatal) return
      if (data.type === Hls.ErrorTypes.NETWORK_ERROR) {
        // 播放清單都抓不到：這個片源壞了，直接換
        if (!started || /manifest|level/i.test(data.details) || netRetry >= 2) { hls.destroy(); hls = null; fail('片源連不上'); return }
        netRetry++
        showToast('網路錯誤，重新連線中…')
        hls.startLoad()
      } else if (data.type === Hls.ErrorTypes.MEDIA_ERROR && mediaRetry < 2) {
        mediaRetry++
        if (mediaRetry === 2) hls.swapAudioCodec()
        hls.recoverMediaError()
      } else {
        hls.destroy(); hls = null
        fail('影片無法播放')
      }
    })
  } else {
    video.src = e.url
  }
  video.addEventListener('error', () => { if (!hls) fail('影片無法播放') })
  // 開始播放 25 秒內都沒有畫面：多半是片源卡住，換下一個
  const stallTimer = setTimeout(() => { if (!started && route.token === token) { if (hls) { hls.destroy(); hls = null } fail('片源載入太久') } }, 25000)
  video.addEventListener('playing', () => { started = true; autoSwitch.tried = new Set([source]); clearTimeout(stallTimer) }, { once: true })

  // 片源預先檢查：清單上標速度／連不上；正在播的這個確定連不上、又還沒開始播，就不用等 25 秒，直接換
  probe = probeSources(id, d, e.name, ep, (k, v) => {
    if (route.token !== token) return
    el.querySelectorAll(`[data-k="${k}"]`).forEach((b) => {
      b.querySelector('.probe')?.remove()
      b.appendChild(h(v < 0 ? '<small class="probe bad">連不上</small>' : `<small class="probe ok">${(v / 1000).toFixed(1)}s</small>`))
    })
    if (k === source && v < 0 && !started) {
      clearTimeout(stallTimer)
      if (hls) { hls.destroy(); hls = null }
      fail('片源連不上')
    }
  })

  const savedSpeed = Number(kv.getItem('speed')) || 1
  video.volume = Math.min(1, Math.max(0, Number(kv.getItem('volume') ?? 1)))
  video.addEventListener('loadedmetadata', () => {
    video.playbackRate = savedSpeed
    if (start > 0 && start < video.duration - 5) {
      video.currentTime = start
      showToast(`從 ${fmt(start)} 繼續播放`)
    }
  }, { once: true })

  // ---------- 控制列 ----------
  const togglePlay = () => { video.paused || video.ended ? video.play() : video.pause() }
  const seekBy = (sec) => {
    if (!video.duration) return
    video.currentTime = Math.max(0, Math.min(video.duration, video.currentTime + sec))
    showToast(sec > 0 ? `快進 ${sec} 秒` : `快退 ${-sec} 秒`)
  }
  const setVolume = (v) => {
    video.volume = Math.max(0, Math.min(1, v))
    video.muted = false
    kv.setItem('volume', String(video.volume))
  }

  const playBtn = $('.c-play')
  const timeEl = $('.c-time')
  const seek = $('.seek')
  const vol = $('.c-vol')
  const muteBtn = $('.c-mute')
  const drawState = () => {
    const playIcon = video.paused || video.ended ? 'play' : 'pause'
    if (playBtn.dataset.icon !== playIcon) { playBtn.dataset.icon = playIcon; playBtn.innerHTML = icon(playIcon) }
    const dur = video.duration || 0
    const t = video.currentTime || 0
    timeEl.textContent = `${fmt(t)} / ${dur ? fmt(dur) : '--:--'}`
    const pct = dur ? (t / dur) * 100 : 0
    $('.seek-play').style.width = pct + '%'
    $('.seek-knob').style.left = pct + '%'
    let buf = 0
    for (let i = 0; i < video.buffered.length; i++) if (video.buffered.start(i) <= t + 1) buf = Math.max(buf, video.buffered.end(i))
    $('.seek-buf').style.width = (dur ? (buf / dur) * 100 : 0) + '%'
    vol.value = video.muted ? 0 : video.volume
    const muteIcon = video.muted || video.volume === 0 ? 'mute' : 'volume'
    if (muteBtn.dataset.icon !== muteIcon) { muteBtn.dataset.icon = muteIcon; muteBtn.innerHTML = icon(muteIcon) }
  }
  ;['timeupdate', 'play', 'pause', 'progress', 'durationchange', 'volumechange', 'ended'].forEach((ev) => video.addEventListener(ev, drawState))

  playBtn.onclick = togglePlay
  vol.oninput = () => setVolume(Number(vol.value))
  muteBtn.onclick = () => { video.muted = !video.muted }

  // 進度條：點擊或拖曳跳轉，滑過顯示時間
  const seekRatio = (ev) => {
    const r = seek.getBoundingClientRect()
    return Math.max(0, Math.min(1, (ev.clientX - r.left) / r.width))
  }
  seek.addEventListener('pointerdown', (ev) => {
    if (!video.duration) return
    seek.setPointerCapture(ev.pointerId)
    video.currentTime = seekRatio(ev) * video.duration
    const move = (m) => { video.currentTime = seekRatio(m) * video.duration }
    const up = () => { seek.removeEventListener('pointermove', move); seek.removeEventListener('pointerup', up) }
    seek.addEventListener('pointermove', move)
    seek.addEventListener('pointerup', up)
  })
  seek.addEventListener('pointermove', (ev) => {
    if (!video.duration) return
    const tip = $('.seek-tip')
    tip.textContent = fmt(seekRatio(ev) * video.duration)
    tip.style.left = seekRatio(ev) * 100 + '%'
  })

  // 面板：片源、選集、倍速，同時只開一個
  const panels = { src: $('.src-panel'), ep: $('.ep-panel'), speed: $('.speed-panel') }
  const openPanel = (name) => {
    for (const [k, p] of Object.entries(panels)) p.classList.toggle('open', k === name && !p.classList.contains('open'))
    if (name && panels[name]) panels[name].querySelector('.on')?.scrollIntoView({ block: 'center' })
    showCtrl()
  }
  const anyPanel = () => Object.values(panels).some((p) => p.classList.contains('open'))
  el.querySelectorAll('.panel-close').forEach((b) => { b.onclick = () => openPanel(null) })
  $('.c-speed').onclick = () => openPanel('speed')
  if (multi) $('.c-eps').onclick = () => openPanel('ep')
  if ($('.c-src')) $('.c-src').onclick = () => openPanel('src')

  const speedBtn = $('.c-speed')
  const speedOpts = $('.speed-opts')
  const drawSpeed = () => {
    speedBtn.textContent = `${video.playbackRate}x`
    speedOpts.querySelectorAll('button').forEach((b) => b.classList.toggle('on', Number(b.dataset.v) === video.playbackRate))
  }
  ;[0.5, 0.75, 1, 1.25, 1.5, 2].forEach((v) => {
    const b = h(`<button data-v="${v}">${v}x</button>`)
    b.onclick = () => { video.playbackRate = v; kv.setItem('speed', String(v)); drawSpeed() }
    speedOpts.appendChild(b)
  })
  video.addEventListener('ratechange', drawSpeed)

  // 控制列自動隱藏：滑鼠不動 3 秒、正在播放、沒開面板時隱藏
  let hideTimer
  let overBar = false
  const showCtrl = () => {
    wrap.classList.add('show')
    clearTimeout(hideTimer)
    hideTimer = setTimeout(() => {
      if (!video.paused && !anyPanel() && !overBar) wrap.classList.remove('show')
    }, 3000)
  }
  wrap.addEventListener('mousemove', showCtrl)
  $('.ctrl-bottom').addEventListener('mouseenter', () => { overBar = true })
  $('.ctrl-bottom').addEventListener('mouseleave', () => { overBar = false; showCtrl() })
  wrap.addEventListener('mouseleave', () => { if (!video.paused && !anyPanel()) wrap.classList.remove('show') })
  video.addEventListener('pause', showCtrl)
  video.addEventListener('play', showCtrl)
  showCtrl()

  // 點影片：關掉面板或暫停／播放；雙擊：全螢幕
  const clickArea = $('.ctrl-click')
  let clickTimer = null
  clickArea.addEventListener('click', () => {
    if (anyPanel()) { openPanel(null); return }
    clearTimeout(clickTimer)
    clickTimer = setTimeout(togglePlay, 220) // 等一下確定不是雙擊
  })
  clickArea.addEventListener('dblclick', (ev) => {
    ev.preventDefault()
    clearTimeout(clickTimer)
    toggleFs()
  })

  // 全螢幕的是整個頁面（html），再用 CSS 讓 video-wrap 蓋滿畫面。
  // 不直接全螢幕 video-wrap：換集會重建播放頁，舊的 video-wrap 被移除時就會跳出全螢幕
  const toggleFs = () => {
    if (document.fullscreenElement) document.exitFullscreen()
    else document.documentElement.requestFullscreen().catch(() => {})
  }
  $('.c-fs').onclick = toggleFs
  const drawFs = () => { $('.c-fs').innerHTML = document.fullscreenElement ? `${icon('shrink')}<span>離開</span>` : icon('expand') }
  const onFsChange = () => { drawFs(); showCtrl() }
  document.addEventListener('fullscreenchange', onFsChange)
  drawFs()
  drawSpeed()
  drawState()

  // 進度：每 5 秒存一次，看到最後 30 秒就當作看完
  const save = () => {
    if (!video.duration || !started) return
    const done = video.duration - video.currentTime < 30
    store.savePos(id, e.name, done ? 0 : video.currentTime, video.duration)
    if (done && ep === src.episodes.length - 1) store.setFinished(id, true)
  }
  const timer = setInterval(save, 5000)
  video.addEventListener('ended', () => {
    store.savePos(id, e.name, 0)
    if (ep === src.episodes.length - 1) store.setFinished(id, true)
    if (ep < src.episodes.length - 1) { showToast('自動播放下一集'); setTimeout(() => goEp(ep + 1), 1200) }
  })

  const onKey = (ev) => {
    if (ev.target.tagName === 'INPUT' && ev.target.type !== 'range') return
    if (ev.target.tagName === 'SELECT') return
    switch (ev.key) {
      case ' ': case 'k': togglePlay(); break
      case 'ArrowLeft': seekBy(-10); break
      case 'ArrowRight': seekBy(10); break
      case 'ArrowUp': setVolume(video.volume + 0.1); showToast(`音量 ${Math.round(video.volume * 100)}%`); break
      case 'ArrowDown': setVolume(video.volume - 0.1); showToast(`音量 ${Math.round(video.volume * 100)}%`); break
      case 'f': case 'F': toggleFs(); break
      case 'n': case 'N': goEp(ep + 1); break
      case 'p': case 'P': goEp(ep - 1); break
      case 'l': case 'L': {
        for (let n = 1; n < d.sources.length; n++) {
          const k = (source + n) % d.sources.length
          if (sameEpisode(d.sources[k], e.name, ep) >= 0) { goSource(k); break }
        }
        break
      }
      case 'Escape': if (anyPanel()) openPanel(null); else return; break
      default: return
    }
    ev.preventDefault()
    showCtrl()
  }
  document.addEventListener('keydown', onKey)

  route.cleanup = () => {
    save()
    clearInterval(timer)
    clearTimeout(hideTimer)
    clearTimeout(stallTimer)
    document.removeEventListener('keydown', onKey)
    document.removeEventListener('fullscreenchange', onFsChange)
    if (hls) hls.destroy()
    video.removeAttribute('src')
    video.load()
  }
}

function fmt(sec) {
  sec = Math.floor(sec)
  const hh = Math.floor(sec / 3600), mm = Math.floor(sec / 60) % 60, ss = sec % 60
  return hh ? `${hh}:${String(mm).padStart(2, '0')}:${String(ss).padStart(2, '0')}` : `${mm}:${String(ss).padStart(2, '0')}`
}

// ================= 更新 =================

const REPO = 'DLIN131/FilmHub'
const RELEASES_API = `https://api.github.com/repos/${REPO}/releases`

/** 發布說明裡 --- 以下是固定的下載資訊，Co-Authored-By 也不用給使用者看 */
const cleanNotes = (body) => String(body || '').split('\n---')[0].split('\n').filter((l) => !l.startsWith('Co-Authored-By')).join('\n').trim()

/** 所有版本的更新內容，新的在前面（就是每個 GitHub Release 的說明） */
async function fetchChangelog() {
  const res = await fetch(`${RELEASES_API}?per_page=50`, { headers: { Accept: 'application/vnd.github+json' } })
  if (!res.ok) throw new Error(`無法取得更新紀錄（HTTP ${res.status}）`)
  return (await res.json()).map((r) => ({
    code: Number(String(r.tag_name || '').split('.').pop()) || 0,
    version: r.tag_name || '',
    date: String(r.published_at || '').slice(0, 10),
    notes: cleanNotes(r.body),
  })).filter((n) => n.code).sort((a, b) => b.code - a.code)
}

async function pageChangelog() {
  const token = route.token
  const current = Number(window.APP_VERSION) || 0
  view.innerHTML = `<h1>更新紀錄</h1><div class="muted" style="margin:-4px 0 14px">目前版本 ${current ? 'v1.0.' + current : '開發版'}</div>` + loading()
  try {
    const list = await fetchChangelog()
    if (route.token !== token) return
    view.querySelector('.center')?.remove()
    if (!list.length) view.appendChild(h('<div class="note-card">還沒有發布過版本</div>'))
    for (const n of list) {
      const el = h(`<div class="note-card">
        <div class="note-head"><b>${esc(n.version)}</b>${n.code === current ? '<span class="note-current">目前版本</span>' : ''}<span class="muted">${esc(n.date)}</span></div>
        <div class="note-body"></div>
      </div>`)
      el.querySelector('.note-body').textContent = n.notes || '（這個版本沒有寫更新說明）'
      view.appendChild(el)
    }
  } catch (e) {
    if (route.token === token) view.replaceChildren(errorBox(e.message, render))
  }
}

/** 備份與還原：資料檔位置、匯出、從檔案或自動備份還原 */
async function pageData() {
  const token = route.token
  view.innerHTML = '<h1>備份與還原</h1>' + loading()
  if (!window.appData) {
    view.innerHTML = '<h1>備份與還原</h1><div class="note-card">只有電腦版程式可以備份和還原。</div>'
    return
  }
  const info = await window.appData.info()
  if (route.token !== token) return
  const fmtTime = (ms) => new Date(ms).toLocaleString('zh-TW', { hour12: false })
  const { summary: n } = info
  view.innerHTML = `<h1>備份與還原</h1>
    <div class="note-card data-card">
      <div>收藏 <b>${n.favorites}</b> 部　待看 <b>${n.later}</b> 部　觀看紀錄 <b>${n.history}</b> 部</div>
      <div class="muted data-path">紀錄存在：<span></span></div>
      <div class="muted">這個資料夾在 FilmHub 程式資料夾裡，程式內更新不會動到它。整個 FilmHub 資料夾搬到別的地方或別台電腦，紀錄也會跟著走。</div>
      <div class="data-actions">
        <button class="primary export">匯出備份…</button>
        <button class="import">從備份檔還原…</button>
        <button class="open">開啟資料夾</button>
      </div>
      <div class="muted data-status"></div>
    </div>
    <h2>自動備份</h2>
    <div class="muted" style="margin:-4px 0 10px">每天第一次開程式時自動備份一次，保留最新 20 份；還原前也會先把目前的紀錄備份起來。</div>
    <div class="backup-list"></div>`
  view.querySelector('.data-path span').textContent = info.file
  const status = view.querySelector('.data-status')
  const restored = (map) => {
    if (!map) return
    kv.replace(map)
    status.textContent = '已還原，重新載入中…'
    setTimeout(() => location.reload(), 600)
  }
  const fail = (e) => { status.textContent = String(e.message || e).replace(/^Error invoking remote method '[^']+': (Error: )?/, '') }
  view.querySelector('.export').onclick = async () => {
    try {
      const f = await window.appData.exportTo()
      if (f) status.textContent = `已匯出到 ${f}`
    } catch (e) { fail(e) }
  }
  view.querySelector('.import').onclick = () => window.appData.restore().then(restored, fail)
  view.querySelector('.open').onclick = () => window.appData.openFolder()
  const list = view.querySelector('.backup-list')
  if (!info.backups.length) list.innerHTML = '<div class="muted">還沒有自動備份</div>'
  for (const b of info.backups) {
    const row = h(`<div class="backup-row"><span class="name"></span><span class="muted">${fmtTime(b.time)}　${Math.max(1, Math.round(b.size / 1024))} KB</span><button>還原</button></div>`)
    row.querySelector('.name').textContent = b.name.replace(/\.json$/, '')
    row.querySelector('button').onclick = () => {
      if (!confirm(`要用「${b.name.replace(/\.json$/, '')}」的備份取代目前的紀錄嗎？\n目前的紀錄會先另外備份一份。`)) return
      window.appData.restore(b.name).then(restored, fail)
    }
    list.appendChild(row)
  }
}

/** 剛更新完第一次開啟：顯示這次更新了什麼。第一次安裝不顯示 */
async function checkWhatsNew() {
  const current = Number(window.APP_VERSION) || 0
  if (!current) return
  const last = Number(kv.getItem('last_seen_version')) || 0
  if (last === current) return
  kv.setItem('last_seen_version', String(current))
  if (!last) return
  try {
    const note = (await fetchChangelog()).find((n) => n.code === current)
    if (!note) return
    const dlg = h(`<div class="modal-backdrop"><div class="modal">
      <h2 style="margin:0 0 4px">已更新到 ${esc(note.version)}</h2>
      <div class="muted" style="margin-bottom:12px">這次更新了什麼</div>
      <div class="note-body"></div>
      <div class="modal-actions"><button class="more">所有更新紀錄</button><button class="primary ok">知道了</button></div>
    </div></div>`)
    dlg.querySelector('.note-body').textContent = note.notes || '（這個版本沒有寫更新說明）'
    const close = () => dlg.remove()
    dlg.querySelector('.ok').onclick = close
    dlg.querySelector('.more').onclick = () => { close(); go('#/changelog') }
    dlg.onclick = (e) => { if (e.target === dlg) close() }
    document.body.appendChild(dlg)
  } catch {}
}
checkWhatsNew()

// version.js 由 CI 寫入（APP_VERSION = run_number），本機開發是 0，不檢查
async function checkUpdate() {
  const current = Number(window.APP_VERSION) || 0
  if (!current) return
  try {
    const res = await fetch(`${RELEASES_API}/latest`, { headers: { Accept: 'application/vnd.github+json' } })
    if (!res.ok) return
    const r = await res.json()
    const code = Number(String(r.tag_name || '').split('.').pop()) || 0
    const asset = (r.assets || []).find((a) => a.name === 'FilmHub-Windows.zip')
    if (code <= current || !asset || Number(kv.getItem('skipped_version')) === code) return
    const notes = cleanNotes(r.body)
    const bar = h(`<div class="update-bar">
      <div><b>發現新版本 v1.0.${code}</b>（目前 v1.0.${current}）<div class="notes"></div><div class="status"></div></div>
      <button class="primary">立即更新</button><button class="skip">略過這個版本</button><button class="later">稍後</button>
    </div>`)
    bar.querySelector('.notes').textContent = notes
    const status = bar.querySelector('.status')
    const primary = bar.querySelector('.primary')
    const inApp = window.updater && (await window.updater.supported().catch(() => false))
    let busy = false
    primary.onclick = async () => {
      // 不是打包版（例如開發時）就退回用瀏覽器下載
      if (!inApp) { window.open(asset.browser_download_url); bar.remove(); return }
      if (busy) return
      busy = true
      primary.textContent = '下載中…'
      bar.querySelectorAll('.skip, .later').forEach((b) => { b.disabled = true })
      try {
        await window.updater.download(asset.browser_download_url, (p) => {
          status.textContent = p >= 0 ? `下載中 ${p}%` : '下載中…'
          if (p >= 100) status.textContent = '解壓縮中…'
        })
        status.textContent = '下載完成，程式會關閉並自動重新開啟'
        primary.textContent = '安裝中…'
        await window.updater.install()
      } catch (err) {
        busy = false
        primary.textContent = '重試'
        bar.querySelectorAll('.skip, .later').forEach((b) => { b.disabled = false })
        status.textContent = `更新失敗：${String(err.message || err).replace(/^Error invoking remote method '[^']+': (Error: )?/, '')}`
      }
    }
    bar.querySelector('.skip').onclick = () => { kv.setItem('skipped_version', String(code)); bar.remove() }
    bar.querySelector('.later').onclick = () => bar.remove()
    document.body.appendChild(bar)
  } catch {}
}
checkUpdate()

window.addEventListener('beforeunload', () => route.cleanup && route.cleanup())
if (!location.hash) location.hash = '#/home'
else render()
