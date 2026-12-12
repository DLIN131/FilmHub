package com.filmhub.core.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.filmhub.core.net.Anime
import com.filmhub.core.net.AnimeDetail
import com.filmhub.core.net.Api
import com.filmhub.core.net.Query
import com.filmhub.core.net.friendly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** 首頁的一列；items＝null 代表還在載入 */
data class HomeRow(val title: String, val query: Query, val items: List<Anime>?, val error: String? = null)

/** 首頁各列（固定順序，各自載入，先好的先顯示） */
val HOME_SECTIONS = listOf(
    "熱門電影" to Query(kind = "movies", cats = "popular-movies"),
    "本月熱門電影" to Query(kind = "movies", orderby = "month"),
    "最新上架電影" to Query(kind = "movies"),
    "最近更新連續劇" to Query(kind = "drama", orderby = "modified"),
    "本週熱門韓劇" to Query(kind = "drama", tvtype = "krdrama", orderby = "week"),
    "本週熱門美劇" to Query(kind = "drama", tvtype = "usdrama", orderby = "week"),
    "本週熱門陸劇" to Query(kind = "drama", tvtype = "cndrama", orderby = "week"),
    "本週熱門日劇" to Query(kind = "drama", tvtype = "jpdrama", orderby = "week"),
    "本週熱門動漫" to Query(kind = "drama", tvtype = "anime", orderby = "week"),
    "電視劇系列" to Query(kind = "tvshows"),
)

/** 排行榜的類別、時間 */
val RANK_KINDS = listOf(
    "電影" to Query(kind = "movies"),
    "連續劇" to Query(kind = "drama"),
    "韓劇" to Query(kind = "drama", tvtype = "krdrama"),
    "美劇" to Query(kind = "drama", tvtype = "usdrama"),
    "陸劇" to Query(kind = "drama", tvtype = "cndrama"),
    "日劇" to Query(kind = "drama", tvtype = "jpdrama"),
    "動漫" to Query(kind = "drama", tvtype = "anime"),
)
val RANK_ORDERS = listOf("day" to "今日", "week" to "本週", "month" to "本月", "view" to "總排行", "rating" to "評分")

class HomeViewModel : ViewModel() {
    val rows = mutableStateListOf<HomeRow>()
    var loading by mutableStateOf(false)
        private set

    /** 全部都失敗才算錯誤（顯示重試） */
    val error: String? get() = if (rows.isNotEmpty() && rows.all { it.error != null }) rows.first().error else null

    fun load() {
        if (loading) return
        loading = true
        rows.clear()
        rows.addAll(HOME_SECTIONS.map { (t, q) -> HomeRow(t, q, null) })
        val gate = Semaphore(4)
        var left = HOME_SECTIONS.size
        HOME_SECTIONS.forEachIndexed { i, (title, q) ->
            viewModelScope.launch {
                gate.withPermit {
                    val r = try {
                        HomeRow(title, q, Api.list(q).items.take(20))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        HomeRow(title, q, emptyList(), e.friendly())
                    }
                    if (i < rows.size) rows[i] = r
                }
                if (--left == 0) loading = false
            }
        }
    }
}

/** 分頁載入的作品列表（分類、排行、查看更多） */
class FeedViewModel(query: Query) : ViewModel() {
    var query by mutableStateOf(query)
        private set
    val items = mutableStateListOf<Anime>()
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var end by mutableStateOf(false)
        private set

    val gridState = LazyGridState()

    /** 點進詳情頁前聚焦的位置，返回時還原（電視版用） */
    var focusIndex = -1
    var restoreFocus = false

    private var page = 0
    private var generation = 0

    fun ensureLoaded() {
        if (items.isEmpty() && !loading && error == null && !end) loadMore()
    }

    fun loadMore() {
        if (loading || end) return
        val gen = ++generation
        loading = true
        error = null
        viewModelScope.launch {
            try {
                val p = Api.list(query, page + 1)
                if (gen != generation) return@launch
                page = p.page.coerceAtLeast(page + 1)
                val seen = items.mapTo(HashSet()) { it.id }
                items.addAll(p.items.filter { seen.add(it.id) })
                if (p.items.isEmpty() || page >= p.pages) end = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) error = e.friendly()
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    fun refresh(newQuery: Query = query) {
        query = newQuery
        generation++
        page = 0
        items.clear()
        loading = false
        error = null
        end = false
        focusIndex = -1
        restoreFocus = false
        viewModelScope.launch { runCatching { gridState.scrollToItem(0) } }
        loadMore()
    }
}

/** 搜尋（網站一次回傳全部結果） */
class SearchViewModel : ViewModel() {
    var word by mutableStateOf("")
        private set
    var results by mutableStateOf<List<Anime>?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var generation = 0

    fun search(w: String) {
        val q = w.trim()
        if (q.isEmpty()) return
        word = q
        val gen = ++generation
        loading = true
        error = null
        results = null
        viewModelScope.launch {
            try {
                val r = Api.search(q)
                if (gen == generation) results = r
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) error = e.friendly()
            } finally {
                if (gen == generation) loading = false
            }
        }
    }

    fun clear() {
        generation++
        word = ""
        results = null
        error = null
        loading = false
    }
}

class DetailViewModel(private val id: String) : ViewModel() {
    var detail by mutableStateOf<AnimeDetail?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun load() {
        error = null
        viewModelScope.launch {
            try {
                detail = Api.detail(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.friendly()
            }
        }
    }
}

/** 更新紀錄（GitHub Releases 的說明） */
class ChangelogViewModel : ViewModel() {
    var notes by mutableStateOf<List<com.filmhub.core.util.Updater.Note>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun load() {
        if (loading) return
        loading = true
        error = null
        viewModelScope.launch {
            try {
                notes = com.filmhub.core.util.Updater.fetchChangelog()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.friendly()
            } finally {
                loading = false
            }
        }
    }
}
