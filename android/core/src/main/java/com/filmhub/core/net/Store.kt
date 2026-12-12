package com.filmhub.core.net

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject

/**
 * 觀看紀錄裡的一筆：看到哪個片源的哪一集。
 * finished＝最後一集已經看完、dismissed＝使用者從「繼續觀看」移除，兩種都不再出現在「繼續觀看」（觀看紀錄保留）
 */
data class HistoryItem(
    val anime: Anime,
    val source: Int,
    val episode: Int,
    val episodeName: String,
    val finished: Boolean = false,
    val dismissed: Boolean = false,
)

/** 本機的收藏、待看清單、觀看紀錄、播放進度（不登入網站帳號，全部存在裝置上） */
object Store {
    private const val MAX_HISTORY = 300
    private lateinit var sp: SharedPreferences

    val favorites = mutableStateListOf<Anime>()
    /** 待看清單：想看但還沒開始看的作品，新加的在前面 */
    val watchLater = mutableStateListOf<Anime>()
    val history = mutableStateListOf<HistoryItem>()
    val searchWords = mutableStateListOf<String>()

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.getSharedPreferences("store", Context.MODE_PRIVATE)
        favorites.addAll(loadAnimes(sp.getString("favorites", "[]")!!))
        watchLater.addAll(loadAnimes(sp.getString("watch_later", "[]")!!))
        history.addAll(loadHistory())
        searchWords.addAll(sp.getString("search_words", "").orEmpty().split('\n').filter { it.isNotBlank() })
        prunePositions()
    }

    // ---------- 搜尋紀錄 ----------

    fun addSearchWord(word: String) {
        searchWords.remove(word)
        searchWords.add(0, word)
        while (searchWords.size > 20) searchWords.removeAt(searchWords.lastIndex)
        sp.edit().putString("search_words", searchWords.joinToString("\n")).apply()
    }

    fun clearSearchWords() {
        searchWords.clear()
        sp.edit().remove("search_words").apply()
    }

    // ---------- 收藏 ----------

    fun isFavorite(id: String) = favorites.any { it.id == id }

    fun toggleFavorite(a: Anime) {
        if (!favorites.removeAll { it.id == a.id }) favorites.add(0, a)
        sp.edit().putString("favorites", saveAnimes(favorites)).apply()
    }

    // ---------- 待看清單 ----------

    fun isWatchLater(id: String) = watchLater.any { it.id == id }

    fun toggleWatchLater(a: Anime) {
        if (!watchLater.removeAll { it.id == a.id }) watchLater.add(0, a)
        sp.edit().putString("watch_later", saveAnimes(watchLater)).apply()
    }

    // ---------- 觀看紀錄 ----------

    fun lastWatched(id: String) = history.firstOrNull { it.anime.id == id }

    fun addHistory(item: HistoryItem) {
        history.removeAll { it.anime.id == item.anime.id }
        history.add(0, item)
        while (history.size > MAX_HISTORY) history.removeAt(history.lastIndex)
        saveHistory()
    }

    /** 看完最後一集時標記；重新播放任何一集（addHistory）就會變回未看完 */
    fun setFinished(id: String, finished: Boolean) {
        val i = history.indexOfFirst { it.anime.id == id }
        if (i < 0 || history[i].finished == finished) return
        history[i] = history[i].copy(finished = finished)
        saveHistory()
    }

    /** 從「繼續觀看」移除（觀看紀錄保留）；重新播放任何一集就會回來 */
    fun setDismissed(id: String) {
        val i = history.indexOfFirst { it.anime.id == id }
        if (i < 0 || history[i].dismissed) return
        history[i] = history[i].copy(dismissed = true)
        saveHistory()
    }

    /** 首頁「繼續觀看」要顯示的 */
    fun continueList() = history.filter { !it.finished && !it.dismissed }

    // ---------- 批量管理（收藏／待看／觀看紀錄的「多選」） ----------

    /** 一次加很多部到收藏，已經收藏的略過；回傳實際加了幾部 */
    fun addFavorites(list: List<Anime>): Int {
        val have = favorites.map { it.id }.toMutableSet()
        val add = list.filter { have.add(it.id) }
        if (add.isEmpty()) return 0
        favorites.addAll(0, add)
        sp.edit().putString("favorites", saveAnimes(favorites)).apply()
        return add.size
    }

    fun removeFavorites(ids: Set<String>) {
        if (!favorites.removeAll { it.id in ids }) return
        sp.edit().putString("favorites", saveAnimes(favorites)).apply()
    }

    fun removeWatchLater(ids: Set<String>) {
        if (!watchLater.removeAll { it.id in ids }) return
        sp.edit().putString("watch_later", saveAnimes(watchLater)).apply()
    }

    /** 觀看紀錄連播放進度一起刪 */
    fun removeHistory(ids: Set<String>) {
        if (!history.removeAll { it.anime.id in ids }) return
        saveHistory()
        sp.edit().apply { sp.all.keys.filter { isPosKey(it) && posId(it) in ids }.forEach(::remove) }.apply()
    }

    fun clearHistory() {
        history.clear()
        sp.edit().apply {
            sp.all.keys.filter(::isPosKey).forEach(::remove)
            remove("history")
        }.apply()
    }

    // ---------- 播放進度（毫秒，看完就清掉） ----------
    // key 用「作品 + 集數名稱」，不含片源：換片源可以接著看。posd| 是片長，顯示進度條用

    private fun posKey(id: String, ep: String) = "pos|$id|$ep"
    private fun isPosKey(k: String) = k.startsWith("pos|") || k.startsWith("posd|")
    private fun posId(k: String) = k.split('|').getOrElse(1) { "" }

    fun position(id: String, ep: String) = sp.getLong(posKey(id, ep), 0L)
    fun duration(id: String, ep: String) = sp.getLong("posd|$id|$ep", 0L)

    fun savePosition(id: String, ep: String, ms: Long, durationMs: Long = 0L) {
        val k = posKey(id, ep)
        val d = "posd|$id|$ep"
        sp.edit().apply {
            if (ms > 0) putLong(k, ms) else remove(k).remove(d)
            if (ms > 0 && durationMs > 0) putLong(d, durationMs)
        }.apply()
    }

    /** 被擠出觀看紀錄的作品，播放進度也一起刪掉 */
    private fun prunePositions() {
        val ids = history.mapTo(HashSet()) { it.anime.id }
        val drop = sp.all.keys.filter { isPosKey(it) && posId(it) !in ids }
        if (drop.isNotEmpty()) sp.edit().apply { drop.forEach(::remove) }.apply()
    }

    // ---------- JSON ----------

    private fun animeJson(a: Anime) = JSONObject()
        .put("id", a.id).put("kind", a.kind).put("name", a.name).put("cover", a.cover)
        .put("remarks", a.remarks).put("year", a.year).put("score", a.score).put("tag", a.tag)

    private fun parseAnime(o: JSONObject) = Anime(
        id = o.getString("id"),
        kind = o.optString("kind").ifEmpty { o.getString("id").substringBefore('/') },
        name = o.optString("name"),
        cover = o.optString("cover"),
        remarks = o.optString("remarks"),
        year = o.optString("year"),
        score = o.optString("score"),
        tag = o.optString("tag"),
    )

    private fun loadAnimes(s: String): List<Anime> = runCatching {
        val arr = JSONArray(s)
        List(arr.length()) { parseAnime(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun saveAnimes(list: List<Anime>) = JSONArray().apply { list.forEach { put(animeJson(it)) } }.toString()

    private fun loadHistory(): List<HistoryItem> = runCatching {
        val arr = JSONArray(sp.getString("history", "[]"))
        List(arr.length()) {
            val o = arr.getJSONObject(it)
            HistoryItem(parseAnime(o), o.optInt("source"), o.optInt("episode"), o.optString("episodeName"), o.optBoolean("finished"), o.optBoolean("dismissed"))
        }
    }.getOrDefault(emptyList())

    private fun saveHistory() {
        val arr = JSONArray()
        history.forEach {
            arr.put(
                animeJson(it.anime)
                    .put("source", it.source)
                    .put("episode", it.episode)
                    .put("episodeName", it.episodeName)
                    .put("finished", it.finished)
                    .put("dismissed", it.dismissed)
            )
        }
        sp.edit().putString("history", arr.toString()).apply()
    }
}
