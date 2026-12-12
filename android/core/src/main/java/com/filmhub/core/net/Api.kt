package com.filmhub.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import okio.ByteString.Companion.decodeBase64
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 卡片上顯示的一部作品。
 * id 是網站路徑：movies/xxx（電影）、drama/123（連續劇的一季）、tvshows/xxx（電視劇系列，底下有好幾季）
 */
data class Anime(
    val id: String,
    val kind: String,
    val name: String,
    val cover: String,
    /** 「HD」「更新至06集」「共二季」之類的角標 */
    val remarks: String = "",
    val year: String = "",
    val score: String = "",
    /** 「韓劇」「動漫」之類的分類 */
    val tag: String = "",
) {
    val isMovie get() = kind == "movies"
    val isSeries get() = kind == "tvshows"
}

data class Episode(val name: String, val url: String)

/** 一個片源（線路） */
data class PlaySource(val name: String, val episodes: List<Episode>)

/** 電視劇系列的一季（點了去那一季的連續劇頁） */
data class Season(val id: String, val name: String, val year: String, val sub: String)

/** 作品頁上可以點的標籤（類型、地區…），點了開對應的列表 */
data class Tag(val name: String, val query: Query)

data class AnimeDetail(
    val anime: Anime,
    val aka: String,
    val blurb: String,
    /** 「地區：英國」「片長：173 分鐘」之類 */
    val info: List<String>,
    val tags: List<Tag>,
    val director: String,
    val actors: String,
    val sources: List<PlaySource>,
    val seasons: List<Season>,
    /** 猜你喜歡 */
    val related: List<Anime>,
)

data class Page(val items: List<Anime>, val page: Int, val pages: Int)

/** 列表查詢條件（網站的篩選參數；電視劇系列只有分頁） */
data class Query(
    val kind: String = "movies",
    val tvtype: String = "",
    val genres: String = "",
    val region: String = "",
    val dtyear: String = "",
    val cats: String = "",
    val orderby: String = "",
)

/**
 * 資料來源網站的 HTML 解析。規則和桌面版 desktop/src/site.js 一樣，改一邊要一起改另一邊。
 */
object Api {
    val BASE = decode("aHR0cHM6Ly93d3cubXZmZm0ubmV0Lw==")

    private fun decode(s: String) = s.decodeBase64()?.utf8().orEmpty()
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"

    // ---------- 分類選項 ----------
    val kinds = listOf("movies" to "電影", "drama" to "連續劇", "tvshows" to "電視劇系列")
    fun kindName(kind: String) = kinds.firstOrNull { it.first == kind }?.second.orEmpty()
    val tvtypes = listOf(
        "" to "全部", "usdrama" to "美劇", "krdrama" to "韓劇", "cndrama" to "陸劇", "twdrama" to "台劇", "jpdrama" to "日劇",
        "hkdrama" to "港劇", "thdrama" to "泰劇", "11" to "海外劇", "anime" to "動漫", "10" to "綜藝", "documentary-film" to "紀錄片",
    )
    val genres = listOf(
        "" to "全部", "action" to "動作", "science-fiction" to "科幻", "fantasy" to "奇幻", "adventure" to "冒險", "thriller" to "驚悚",
        "mystery" to "懸疑", "crime" to "犯罪", "horror" to "恐怖", "war" to "戰爭", "comedy" to "喜劇", "romance" to "愛情",
        "disaster" to "災難", "history" to "歷史", "biography" to "傳記", "drama" to "劇情", "animation" to "動畫", "family" to "家庭",
        "music" to "音樂", "western" to "西部", "sports" to "運動", "documentary" to "紀錄",
    )
    val regions = listOf("" to "全部") + listOf("歐美", "台灣", "香港", "大陸", "韓國", "日本", "泰國", "印度", "海外").map { it to it }
    val orders = listOf("" to "最新", "modified" to "最近更新", "view" to "總人氣", "month" to "月人氣", "week" to "週人氣", "day" to "日人氣", "rating" to "評分")
    val years: List<Pair<String, String>> by lazy {
        val now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 1
        listOf("" to "全部") + (now downTo 2008).map { it.toString() to it.toString() } + listOf("2007-1970" to "2007 以前")
    }

    /** 集數名稱：「01」→「第 01 集」，其他（正片、上、下…）照原樣 */
    fun epLabel(name: String) = if (name.isNotEmpty() && name.all { it.isDigit() }) "第 $name 集" else name

    // ---------- 網路 ----------

    /**
     * DNS 走 DNS-over-HTTPS：有些片源（影片片段的主機）被本地 ISP 的 DNS 擋掉，查到的是阻擋頁的 IP。
     * 先問 Cloudflare、再問 Google，兩個都失敗才用系統 DNS。播放器也用這個 client，影片一樣受惠。
     */
    private val bootstrap = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build()
    private val dohServers: List<Dns> by lazy {
        listOf(
            "https://1.1.1.1/dns-query" to listOf("1.1.1.1", "1.0.0.1"),
            "https://dns.google/dns-query" to listOf("8.8.8.8", "8.8.4.4"),
        ).map { (url, ips) ->
            DnsOverHttps.Builder().client(bootstrap).url(url.toHttpUrl())
                .bootstrapDnsHosts(ips.map { InetAddress.getByName(it) })
                .includeIPv6(false)
                .build()
        }
    }
    private val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            for (d in dohServers) {
                val r = runCatching { d.lookup(hostname) }.getOrNull()
                if (!r.isNullOrEmpty()) return r
            }
            return Dns.SYSTEM.lookup(hostname)
        }
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(dns)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private suspend fun html(url: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404) throw ApiException("找不到這個頁面（可能已下架）")
            if (!resp.isSuccessful) throw ApiException("伺服器錯誤（HTTP ${resp.code}）")
            resp.body?.string().orEmpty()
        }
    }

    fun listUrl(q: Query, page: Int = 1): String {
        val u = BASE + q.kind + "/" + (if (page > 1) "page/$page/" else "")
        if (q.kind == "tvshows") return u
        val p = listOf("genres" to q.genres, "region" to q.region, "dtyear" to q.dtyear, "cats" to q.cats, "orderby" to q.orderby, "tvtype" to q.tvtype)
            .filter { it.second.isNotEmpty() }
            .joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
        return if (p.isEmpty()) u else "$u?$p"
    }

    private data class Cached<T>(val at: Long, val data: T)
    private val listCache = ConcurrentHashMap<String, Cached<Page>>()
    private val detailCache = ConcurrentHashMap<String, Cached<AnimeDetail>>()

    /** 放進快取；太多就丟掉最舊的，瀏覽久了不會一直佔記憶體 */
    private fun <T> ConcurrentHashMap<String, Cached<T>>.putCapped(key: String, value: Cached<T>, max: Int) {
        put(key, value)
        if (size > max) entries.sortedBy { it.value.at }.take(size - max).forEach { remove(it.key, it.value) }
    }

    /** 列表（3 分鐘快取）；page 從 1 開始 */
    suspend fun list(q: Query, page: Int = 1): Page {
        val url = listUrl(q, page)
        listCache[url]?.let { if (System.currentTimeMillis() - it.at < 3 * 60_000) return it.data }
        val p = withContext(Dispatchers.Default) { parseList(html(url)) }
        listCache.putCapped(url, Cached(System.currentTimeMillis(), p), 120)
        return p
    }

    /** 作品頁（10 分鐘快取） */
    suspend fun detail(id: String): AnimeDetail {
        detailCache[id]?.let { if (System.currentTimeMillis() - it.at < 10 * 60_000) return it.data }
        val d = withContext(Dispatchers.Default) { parseDetail(html("$BASE$id/"), id) }
        if (d.anime.name.isEmpty()) throw ApiException("作品頁格式無法辨識")
        detailCache.putCapped(id, Cached(System.currentTimeMillis(), d), 60)
        return d
    }

    private val probeClient by lazy { client.newBuilder().callTimeout(6, TimeUnit.SECONDS).build() }

    /**
     * 片源預先檢查：抓播放清單開頭，回傳花了幾毫秒；連不上或不是播放清單回傳 -1；不是 m3u8（mp4 之類）回傳 null 不測。
     * 播放清單抓得到不代表影片片段一定抓得到，所以播放器還是保留出錯／卡住自動換的機制。
     */
    suspend fun probe(url: String): Long? {
        if (!url.contains(".m3u8", ignoreCase = true)) return null
        return withContext(Dispatchers.IO) {
            val t0 = System.nanoTime()
            runCatching {
                probeClient.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build()).execute().use { r ->
                    val src = r.body?.source()
                    if (!r.isSuccessful || src == null) return@use -1L
                    src.request(16)
                    if (src.buffer.snapshot().utf8().trimStart().startsWith("#EXTM3U")) (System.nanoTime() - t0) / 1_000_000 else -1L
                }
            }.getOrDefault(-1L)
        }
    }

    /** 搜尋（網站一次回傳全部，不分頁）；繁體、簡體、英文片名都可以 */
    suspend fun search(word: String): List<Anime> =
        withContext(Dispatchers.Default) { parseSearch(html("${BASE}xssearch?q=${URLEncoder.encode(word, "UTF-8")}")) }

    // ---------- 文字工具 ----------

    private val ENT = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "hellip" to "…", "middot" to "·", "ndash" to "–", "mdash" to "—")
    private val entRe = Regex("&(#[xX][0-9a-fA-F]+|#\\d+|[a-zA-Z]+);")
    fun unescape(s: String): String = if ('&' !in s) s else entRe.replace(s) { m ->
        val e = m.groupValues[1]
        if (e.startsWith("#")) {
            val n = if (e.length > 1 && (e[1] == 'x' || e[1] == 'X')) e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull()
            n?.let { runCatching { String(Character.toChars(it)) }.getOrNull() } ?: m.value
        } else ENT[e.lowercase()] ?: m.value
    }

    private val brRe = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val tagRe = Regex("<[^>]+>")
    fun text(html: String): String = unescape(tagRe.replace(brRe.replace(html, "\n"), ""))
        .replace(Regex("[ \\t\\u00a0]+"), " ").replace(Regex("\\n\\s*"), "\n").trim()

    private fun attr(tag: String, name: String): String =
        Regex("\\s$name\\s*=\\s*([\"'])([\\s\\S]*?)\\1", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(2)?.let(::unescape).orEmpty()

    private fun pick(s: String, re: Regex): String = re.find(s)?.groupValues?.get(1)?.let(::text).orEmpty()
    private fun re(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private val idRe = re("^(?:https?:)?//(?:www\\.)?[^/]+/((?:movies|drama|tvshows)/[^/?#]+)/?(?:[?#]|$)")
    private val idRe2 = re("^/((?:movies|drama|tvshows)/[^/?#]+)/?(?:[?#]|$)")
    /** https://站/movies/xxx/ → movies/xxx；不是站內作品頁就回傳空字串 */
    fun idOf(href: String): String = (idRe.find(href) ?: idRe2.find(href))?.groupValues?.get(1).orEmpty()
    private fun kindOf(id: String) = id.substringBefore('/')

    private val imgTagRe = re("<img\\b[^>]*>")
    private val noscriptImgRe = re("<noscript>\\s*(<img\\b[^>]*>)")
    /** 封面：lazyload 的真網址在 data-lazy-src，src 是佔位圖 */
    private fun imgOf(html: String): String {
        val tag = imgTagRe.find(html)?.value.orEmpty()
        var u = attr(tag, "data-lazy-src").ifEmpty { attr(tag, "data-src") }
        if (u.isEmpty() || u.startsWith("data:")) u = attr(tag, "src")
        if (u.isEmpty() || u.startsWith("data:")) u = noscriptImgRe.find(html)?.groupValues?.get(1)?.let { attr(it, "src") }.orEmpty()
        u = u.trim()
        if (u.startsWith("//")) u = "https:$u" else if (u.startsWith("/")) u = BASE + u.substring(1)
        return if (u.startsWith("data:")) "" else u
    }

    // ---------- 列表 ----------

    private val articleRe = Regex("<article\\b[^>]*class=\"item\\s+(movies|drama|tvshows)\"[^>]*>([\\s\\S]*?)</article>")
    private val h3LinkRe = re("<h3>\\s*<a\\s+href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>")
    private val pagesRe = Regex("頁面\\s*(\\d+)\\s*of\\s*(\\d+)")
    private val yearRe = Regex("(19|20)\\d\\d")

    fun parseList(html: String): Page {
        val items = mutableListOf<Anime>()
        for (m in articleRe.findAll(html)) {
            val b = m.groupValues[2]
            val link = h3LinkRe.find(b) ?: continue
            val id = idOf(unescape(link.groupValues[1]))
            if (id.isEmpty()) continue
            val date = pick(b, re("<div class=\"data\">[\\s\\S]*?<span>([^<]*)</span>"))
            items += Anime(
                id = id, kind = kindOf(id),
                name = text(link.groupValues[2]),
                cover = imgOf(b),
                remarks = pick(b, re("class=\"upinfo\">([\\s\\S]*?)</div>"))
                    .ifEmpty { pick(b, re("class=\"quality\">([\\s\\S]*?)</span>")) }
                    .ifEmpty { pick(b, re("<div class=\"update\">([\\s\\S]*?)</div>")) },
                score = pick(b, re("class=\"rating\">(?:<span[^>]*></span>)?([\\s\\S]*?)</div>")),
                year = pick(b, re("class=\"update upyear\">([\\s\\S]*?)</div>")).ifEmpty { yearRe.find(date)?.value.orEmpty() },
                tag = pick(b, re("class=\"dramaleixing\">([\\s\\S]*?)</div>")),
            )
        }
        val pm = pagesRe.find(html)
        return Page(items, pm?.groupValues?.get(1)?.toInt() ?: 1, pm?.groupValues?.get(2)?.toInt() ?: if (items.isEmpty()) 0 else 1)
    }

    private val resultRe = Regex("<div class=\"result-item\">([\\s\\S]*?)</article>")
    private val titleLinkRe = re("<div class=\"title\">\\s*<a\\s+href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>")
    private val dblRe = Regex("<div class=\"dbl\">([\\s\\S]*?)</div>")

    /** 搜尋結果頁。只留電影、連續劇、電視劇系列 */
    fun parseSearch(html: String): List<Anime> {
        val out = mutableListOf<Anime>()
        val seen = HashSet<String>()
        for (m in resultRe.findAll(html)) {
            val b = m.groupValues[1]
            val a = titleLinkRe.find(b) ?: continue
            val id = idOf(unescape(a.groupValues[1]))
            if (id.isEmpty() || !seen.add(id)) continue
            val dbl = dblRe.findAll(b).map { text(it.groupValues[1]) }.toList()
            out += Anime(
                id = id, kind = kindOf(id),
                name = text(a.groupValues[2]),
                cover = imgOf(b),
                year = dbl.firstOrNull { Regex("^(19|20)\\d\\d$").matches(it) }.orEmpty(),
                tag = dbl.firstOrNull { it.startsWith("分類：") }?.removePrefix("分類：")
                    ?: pick(b, re("<span class=\"(?:movies|drama|tvshows)\">([^<]*)<")),
            )
        }
        return out
    }

    // ---------- 作品頁 ----------

    /** 從 from（必須是 [ 或 {）找到對應的結尾；會跳過字串裡的括號 */
    private fun balanced(s: String, from: Int): String {
        val close = if (s[from] == '[') ']' else '}'
        var depth = 0
        var q = 0.toChar()
        var i = from
        while (i < s.length) {
            val c = s[i]
            if (q != 0.toChar()) {
                if (c == '\\') i++ else if (c == q) q = 0.toChar()
            } else when (c) {
                '"', '\'' -> q = c
                '[', '{' -> depth++
                ']', '}' -> { depth--; if (depth == 0) return s.substring(from, i + 1) }
            }
            i++
        }
        return ""
    }

    private fun jsonAfter(html: String, key: String): Any? {
        val i = html.indexOf(key)
        if (i < 0) return null
        var j = i + key.length
        while (j < html.length && html[j] != '[' && html[j] != '{') j++
        if (j >= html.length) return null
        val s = balanced(html, j)
        if (s.isEmpty()) return null
        return runCatching { if (s[0] == '[') JSONArray(s) else JSONObject(s) }.getOrNull()
    }

    /** 片源網址：base64；電影的會再多一層 encodeURIComponent */
    fun decodeUrl(s: String): String {
        if (s.isEmpty()) return ""
        var u = s.decodeBase64()?.string(Charsets.ISO_8859_1) ?: return ""
        if (Regex("^https?%3A", RegexOption.IGNORE_CASE).containsMatchIn(u)) u = runCatching { URLDecoder.decode(u, "UTF-8") }.getOrDefault(u)
        return if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(u)) u.trim() else ""
    }

    private val headRe = re("<div class=\"sheader\">([\\s\\S]*?)<div class=\"(?:single_tabs|starstruck-ptype)\"")
    private val cboxRe = re("<div class=\"dramacbox\">([\\s\\S]*?)</div>\\s*(?:<span></span>|</div>|<div class=\"sgeneros)")
    private val tagLinkRe = Regex("<a\\s+href=\"[^\"]*?/(genre|region|cats|tvtype)/([^/\"]+)/?\"[^>]*>([\\s\\S]*?)</a>")

    fun parseDetail(html: String, id: String): AnimeDetail {
        val kind = kindOf(id)
        val head = headRe.find(html)?.groupValues?.get(1).orEmpty()
        val name = pick(head, re("<h1>([\\s\\S]*?)</h1>")).ifEmpty { pick(html, re("<meta property=\"og:title\" content=\"([^\"]*)\"")) }
        val lines = dblRe.findAll(cboxRe.find(html)?.groupValues?.get(1).orEmpty()).map { text(it.groupValues[1]).replace(Regex("\\s+"), " ") }.toList()
        fun field(label: String) = lines.firstOrNull { it.startsWith("$label：") }?.substring(label.length + 1)?.trim().orEmpty()
        val score = pick(html, re("class=\"dt_rating_vgs\"[^>]*>([\\s\\S]*?)</span>"))
        val extra = Regex("<span[^>]*class='(?:country|runtime)'[^>]*>([\\s\\S]*?)</span>").findAll(head).map { text(it.groupValues[1]) }.toList()

        // 類型、地區等連結 → 可以點的標籤（電影在 .sgeneros，連續劇在 .dramacbox，都在標頭區塊裡）
        val tags = mutableListOf<Tag>()
        for (x in tagLinkRe.findAll(head)) {
            val v = runCatching { URLDecoder.decode(x.groupValues[2], "UTF-8") }.getOrDefault(x.groupValues[2])
            val n = text(x.groupValues[3])
            if (n.isEmpty() || tags.any { it.name == n }) continue
            val listKind = if (x.groupValues[1] == "tvtype" || kind == "drama") "drama" else "movies"
            val q = when (x.groupValues[1]) {
                "genre" -> Query(kind = listKind, genres = v)
                "region" -> Query(kind = listKind, region = v)
                "cats" -> Query(kind = listKind, cats = v)
                else -> Query(kind = listKind, tvtype = v)
            }
            tags += Tag(n, q)
        }

        val blurb = text(re("class=\"wp-content\"[^>]*>\\s*<p>([\\s\\S]*?)</p>").find(html)?.groupValues?.get(1).orEmpty())
            .ifEmpty { pick(html, re("<meta name=\"description\" content=\"([^\"]*)\"")) }
        fun cf(label: String) = pick(html, re("<b class=\"variante\">$label</b>\\s*<span class=\"valor\">([\\s\\S]*?)</span>"))
        fun persons(title: String): List<String> {
            val i = html.indexOf("<h2>$title</h2>")
            if (i < 0) return emptyList()
            var sec = html.substring(i + 6, minOf(html.length, i + 30000))
            val end = Regex("<h2>|<div id=\"|</section>").find(sec)?.range?.first ?: -1
            if (end > 0) sec = sec.substring(0, end)
            return Regex("<div class=\"name\">\\s*<a[^>]*>([\\s\\S]*?)</a>").findAll(sec).map { text(it.groupValues[1]) }.toList()
        }

        val anime = Anime(
            id = id, kind = kind, name = name,
            cover = imgOf(re("<div class=\"poster\">([\\s\\S]*?)</div>").find(head)?.groupValues?.get(1).orEmpty()),
            remarks = field("狀態").ifEmpty { field("畫質") },
            score = score.takeIf { it != "0" }.orEmpty(),
            year = field("年份").ifEmpty { field("上映") }.ifEmpty { pick(head, re("<span class=\"date\"[^>]*>(\\d{4})")) },
            tag = field("類型"),
        )
        val imdb = cf("IMDb 評分")
        val info = (extra + lines.filter { Regex("^(地區|更新時間)：").containsMatchIn(it) } + listOfNotNull(imdb.takeIf { it.isNotEmpty() }?.let { "IMDb " + it.replace(Regex("\\s+"), " ") }))
        val seasons = if (kind == "tvshows") parseSeasons(html) else emptyList()
        return AnimeDetail(
            anime = if (anime.year.isEmpty() && seasons.isNotEmpty()) anime.copy(year = seasons[0].year) else anime,
            aka = field("別名").ifEmpty { cf("別名") },
            blurb = blurb,
            info = info,
            tags = tags,
            director = field("導演").ifEmpty { persons("導演").joinToString("、") },
            actors = field("主演").ifEmpty { persons("演員").take(12).joinToString("、") },
            sources = if (kind == "tvshows") emptyList() else parseSources(html, kind),
            seasons = seasons,
            related = parseRelated(html, id),
        )
    }

    private fun parseSources(html: String, kind: String): List<PlaySource> {
        val raw = jsonAfter(html, "videourls:") as? JSONArray ?: return emptyList()
        if (kind == "movies" || (raw.length() > 0 && raw.opt(0) is JSONObject)) {
            // 電影：每個片源一個網址；名稱在選單 <li … data-idx='N'><span class='title'>HD 片源</span><span class='tuijian'>推薦10</span>
            val names = HashMap<String, String>()
            for (x in Regex("data-idx='(\\d+)'>([\\s\\S]*?)</li>").findAll(html)) {
                val t = pick(x.groupValues[2], re("<span class='title'>([\\s\\S]*?)</span>"))
                val r = pick(x.groupValues[2], re("<span class='tuijian'>([\\s\\S]*?)</span>"))
                // 「推薦10」「海外推薦11」留著；只有數字的（意義不明）不顯示
                names[x.groupValues[1]] = listOf(t, r.takeIf { s -> s.any { !it.isDigit() } }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")
            }
            val out = mutableListOf<PlaySource>()
            for (i in 0 until raw.length()) {
                val v = raw.optJSONObject(i) ?: continue
                val type = v.optString("type").lowercase()
                val url = decodeUrl(v.optString("url"))
                if (url.isEmpty() || (type != "hls" && type != "mp4" && type != "")) continue
                val label = names[v.optString("source", i.toString())]?.takeIf { it.isNotEmpty() } ?: "${v.optString("qname")} 片源".trim()
                out += PlaySource("${i + 1}. $label", listOf(Episode("正片", url)))
            }
            return out
        }
        // 連續劇：videourls[線路][集] = { name, url }；線路名稱在 tables[i].ht（HTML）
        val tables = jsonAfter(html, "tables:") as? JSONArray
        val out = mutableListOf<PlaySource>()
        for (i in 0 until raw.length()) {
            val group = raw.optJSONArray(i) ?: continue
            val eps = (0 until group.length()).mapNotNull { j ->
                val e = group.optJSONObject(j) ?: return@mapNotNull null
                val url = decodeUrl(e.optString("url"))
                if (url.isEmpty()) null else Episode(text(e.optString("name")).ifEmpty { "播放" }, url)
            }
            if (eps.isEmpty()) continue
            val label = text(tables?.optJSONObject(i)?.optString("ht").orEmpty()).replace(Regex("\\s+\\d+$"), "").ifEmpty { "片源 ${i + 1}" }
            out += PlaySource(label, eps)
        }
        return out
    }

    private fun parseSeasons(html: String): List<Season> {
        val out = mutableListOf<Season>()
        for (x in Regex("<div class='se-q'>\\s*<a href=\"([^\"]+)\">([\\s\\S]*?)</a>").findAll(html)) {
            val id = idOf(unescape(x.groupValues[1]))
            if (id.isEmpty()) continue
            val t = x.groupValues[2]
            val num = pick(t, re("<span class='se-t[^']*'>([\\s\\S]*?)</span>"))
            val iList = Regex("<i>([\\s\\S]*?)</i>").findAll(t).map { text(it.groupValues[1]) }.toList()
            val title = text(t.replace(Regex("<span class='se-t[^']*'>[\\s\\S]*?</span>"), "").replace(Regex("<i>[\\s\\S]*?</i>"), ""))
            out += Season(id, title.ifEmpty { "第 $num 季" }, iList.firstOrNull { Regex("^\\d{4}$").matches(it) }.orEmpty(), iList.joinToString(" · "))
        }
        return out
    }

    /** 「猜你喜歡」（第一個分頁） */
    private fun parseRelated(html: String, self: String): List<Anime> {
        val i = html.indexOf("id=\"single_relacionados_b\"")
        if (i < 0) return emptyList()
        var box = html.substring(i, minOf(html.length, i + 40000))
        val second = box.indexOf("class=\"relacion_tab", 60)
        if (second > 0) box = box.substring(0, second)
        val out = mutableListOf<Anime>()
        for (x in Regex("<article>\\s*<a href=\"([^\"]+)\">([\\s\\S]*?)</a>\\s*</article>").findAll(box)) {
            val id = idOf(unescape(x.groupValues[1]))
            if (id.isEmpty() || id == self || out.any { it.id == id }) continue
            val tag = imgTagRe.find(x.groupValues[2])?.value.orEmpty()
            out += Anime(id = id, kind = kindOf(id), name = attr(tag, "alt"), cover = imgOf(x.groupValues[2]))
        }
        return out
    }
}

class ApiException(message: String) : Exception(message)

fun Throwable.friendly(): String = when (this) {
    is ApiException -> message ?: "載入失敗"
    is java.net.UnknownHostException, is java.net.ConnectException -> "網路錯誤，請檢查連線"
    is java.net.SocketTimeoutException -> "連線逾時，請稍後再試"
    is java.io.IOException -> "網路錯誤：${message ?: "請稍後再試"}"
    else -> message ?: "發生錯誤"
}
