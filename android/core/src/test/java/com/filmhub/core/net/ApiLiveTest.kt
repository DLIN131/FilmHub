package com.filmhub.core.net

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直接連網站檢查解析規則（和桌面版 desktop/test/site.test.js 對應）。
 * 網站改版時這裡會先壞。執行：gradlew :core:testDebugUnitTest
 */
class ApiLiveTest {
    private fun log(s: String) = println("[live] $s")

    @Test
    fun lists() = runBlocking {
        val m = Api.list(Query(kind = "movies"))
        log("movies ${m.items.size} items, page ${m.page}/${m.pages}, first=${m.items.firstOrNull()}")
        assertTrue(m.items.size >= 20 && m.pages > 10)
        assertTrue(m.items.all { it.id.startsWith("movies/") && it.cover.startsWith("http") })

        val d = Api.list(Query(kind = "drama", tvtype = "krdrama", orderby = "week"), 2)
        log("drama krdrama p2 ${d.items.size} items, page ${d.page}/${d.pages}, first=${d.items.firstOrNull()}")
        assertTrue(d.items.size >= 20 && d.page == 2)

        val t = Api.list(Query(kind = "tvshows"))
        log("tvshows ${t.items.size} items, first=${t.items.firstOrNull()}")
        assertTrue(t.items.isNotEmpty() && t.items.all { it.isSeries })
    }

    @Test
    fun search() = runBlocking {
        val r = Api.search("黑袍")
        log("search ${r.size}: ${r.take(3).map { it.id + " " + it.name }}")
        assertTrue(r.isNotEmpty())
        assertTrue(r.all { it.kind in setOf("movies", "drama", "tvshows") })
    }

    @Test
    fun details() = runBlocking {
        val movie = Api.list(Query(kind = "movies", orderby = "view")).items.first()
        val m = Api.detail(movie.id)
        log("movie ${m.anime.name} score=${m.anime.score} info=${m.info} tags=${m.tags.map { it.name }} sources=${m.sources.size} related=${m.related.size}")
        log("  first source ${m.sources.firstOrNull()?.name} -> ${m.sources.firstOrNull()?.episodes?.firstOrNull()?.url}")
        assertTrue(m.sources.isNotEmpty() && m.sources.all { s -> s.episodes.all { it.url.startsWith("http") } })

        val drama = Api.list(Query(kind = "drama", orderby = "view")).items.first()
        val d = Api.detail(drama.id)
        log("drama ${d.anime.name} lines=${d.sources.size} eps=${d.sources.firstOrNull()?.episodes?.size} first=${d.sources.firstOrNull()?.episodes?.firstOrNull()}")
        log("  director=${d.director.take(40)} actors=${d.actors.take(60)} blurb=${d.blurb.take(40)}")
        assertTrue(d.sources.isNotEmpty() && d.sources.first().episodes.isNotEmpty())

        val s = Api.detail("tvshows/the-boys")
        log("series ${s.anime.name} seasons=${s.seasons}")
        assertTrue(s.seasons.isNotEmpty() && s.seasons.all { it.id.startsWith("drama/") })

        // 片源的 m3u8 要真的抓得到（走 DoH）
        val url = m.sources.first().episodes.first().url
        Api.client.newCall(Request.Builder().url(url).header("User-Agent", Api.USER_AGENT).build()).execute().use {
            val body = it.body?.string().orEmpty()
            log("m3u8 HTTP ${it.code} ${body.take(30).replace("\n", " ")}")
            assertTrue(it.isSuccessful && body.startsWith("#EXTM3U"))
        }

        // 片源預先檢查：每個片源都有結果（毫秒或 -1），而且至少一個連得上
        val probed = m.sources.take(8).map { s -> Api.probe(s.episodes.first().url) }
        log("probe $probed")
        assertTrue(probed.all { it != null } && probed.any { (it ?: -1) >= 0 })
        assertTrue(Api.probe("https://example.com/not-a-playlist.m3u8") == -1L)
    }
}
