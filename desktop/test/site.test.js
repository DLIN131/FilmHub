// 解析測試：node test/site.test.js [存好的 HTML 資料夾]；沒給資料夾就直接連網站抓
const Site = require('../src/site.js')
const fs = require('fs')
const path = require('path')
const dir = process.argv[2]
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36'
async function get(url, file) {
  if (dir && file && fs.existsSync(path.join(dir, file))) return fs.readFileSync(path.join(dir, file), 'utf8')
  const r = await fetch(url, { headers: { 'User-Agent': UA } })
  if (!r.ok) throw new Error(`HTTP ${r.status} ${url}`)
  return r.text()
}
const ok = (c, msg) => { if (!c) { console.error('FAIL', msg); process.exitCode = 1 } else console.log('ok  ', msg) }
;(async () => {
  const movies = Site.parseList(await get(Site.listUrl({ kind: 'movies' })))
  ok(movies.items.length >= 20 && movies.pages > 10, `movies list ${movies.items.length} items, ${movies.pages} pages`)
  console.log('     ', movies.items[0])
  const drama = Site.parseList(await get(Site.listUrl({ kind: 'drama', tvtype: 'krdrama', orderby: 'view' }, 2)))
  ok(drama.items.length >= 20 && drama.page === 2, `drama krdrama p2 ${drama.items.length} items page ${drama.page}/${drama.pages}`)
  console.log('     ', drama.items[0])
  const tv = Site.parseList(await get(Site.listUrl({ kind: 'tvshows' })))
  ok(tv.items.length >= 20, `tvshows list ${tv.items.length}`)
  console.log('     ', tv.items[0])
  const s = Site.parseSearch(await get(Site.searchUrl('黑袍')))
  ok(s.length >= 3, `search 黑袍 ${s.length}`)
  console.log('     ', s.slice(0, 2))

  for (const id of [movies.items[0].id, 'movies/the-odyssey', drama.items[0].id, 'tvshows/the-boys']) {
    const d = Site.parseDetail(await get(Site.pageUrl(id)), id)
    const eps = d.sources.reduce((n, x) => n + x.episodes.length, 0)
    ok(d.item.name && (d.sources.length || d.seasons.length), `detail ${id}: ${d.item.name} sources=${d.sources.length} eps=${eps} seasons=${d.seasons.length} related=${d.related.length}`)
    console.log('      cover', d.item.cover, '| remarks', d.item.remarks, '| year', d.item.year, '| score', d.item.score)
    console.log('      aka', d.aka, '| info', d.info, '| tags', d.tags.map((t) => t.name + JSON.stringify(t.q)).join(' '))
    console.log('      director', d.director, '| actors', d.actors.slice(0, 60))
    console.log('      blurb', d.blurb.slice(0, 60))
    if (d.sources[0]) console.log('      src0', d.sources[0].name, d.sources[0].episodes.slice(0, 2))
    if (d.seasons[0]) console.log('      seasons', d.seasons.map((x) => `${x.name}(${x.sub})->${x.id}`).join(', '))
    if (d.related[0]) console.log('      related0', d.related[0])
  }
})().catch((e) => { console.error(e); process.exitCode = 1 })
