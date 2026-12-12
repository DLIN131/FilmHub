package com.filmhub.tv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Text
import com.filmhub.core.net.Anime
import com.filmhub.core.net.Api
import com.filmhub.core.net.Query
import com.filmhub.core.net.Store
import com.filmhub.core.ui.FeedViewModel
import com.filmhub.core.ui.HomeViewModel
import com.filmhub.core.ui.RANK_KINDS
import com.filmhub.core.ui.RANK_ORDERS
import com.filmhub.core.ui.SearchViewModel

/** 觀看紀錄、繼續觀看卡片下面的「看到哪」 */
fun watchedLabel(a: Anime, ep: String): String =
    if (a.isMovie || ep == "正片") "看到一半" else "看到${Api.epLabel(ep)}"

/** 選項清單的「全部」改成比較清楚的字 */
fun List<Pair<String, String>>.allLabel(all: String) = map { (v, l) -> v to if (v.isEmpty()) all else l }

@Composable
fun HomeScreen() {
    val nav = LocalNav.current
    val vm: HomeViewModel = viewModel()
    LaunchedEffect(Unit) { if (vm.rows.isEmpty()) vm.load() }

    val err = vm.error
    if (err != null && !vm.loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ErrorBox(err, onRetry = vm::load) }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 20.dp)) {
        val later = Store.watchLater.take(15)
        if (later.isNotEmpty()) {
            item(key = "later") { AnimeRow("待看清單", later, onClick = nav.openAnime) }
        }
        // 最後一集已經看完的、自己移除的不顯示
        val cont = Store.continueList().take(15)
        if (cont.isNotEmpty()) {
            item(key = "continue") {
                var removing by remember { mutableStateOf<Anime?>(null) }
                AnimeRow(
                    "繼續觀看（長按 OK 可移除）",
                    cont.map { it.anime.copy(remarks = "") },
                    onClick = nav.openAnime,
                    subtitles = cont.associate { it.anime.id to watchedLabel(it.anime, it.episodeName) },
                    onLongClick = { removing = it },
                )
                removing?.let { a ->
                    RemoveContinueDialog(a, onConfirm = { Store.setDismissed(a.id); removing = null }, onDismiss = { removing = null })
                }
            }
        }
        items(vm.rows, key = { it.title }) { row ->
            val list = row.items
            if (list.isNullOrEmpty()) {
                Column(Modifier.padding(bottom = 12.dp)) {
                    Text(row.title, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 28.dp, bottom = 2.dp))
                    if (list == null) Loading(Modifier.fillMaxWidth().height(200.dp), size = 32)
                    else Text(row.error ?: "沒有內容", color = Gray, modifier = Modifier.padding(start = 28.dp, top = 8.dp))
                }
            } else {
                AnimeRow(row.title, list, onClick = nav.openAnime, onMore = { nav.openListing(row.title, row.query) })
            }
        }
    }
}

@Composable
fun BrowseScreen() {
    val nav = LocalNav.current
    var kind by rememberSaveable { mutableStateOf("movies") }
    var tvtype by rememberSaveable { mutableStateOf("") }
    var genres by rememberSaveable { mutableStateOf("") }
    var region by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf("") }
    fun query() = when (kind) {
        "tvshows" -> Query(kind = kind)
        "drama" -> Query(kind = kind, tvtype = tvtype, dtyear = year, orderby = order)
        else -> Query(kind = kind, genres = genres, region = region, dtyear = year, orderby = order)
    }
    val vm: FeedViewModel = viewModel(key = "browse") { FeedViewModel(query()) }
    fun reload() = vm.refresh(query())

    Column(Modifier.fillMaxSize()) {
        ScreenTitle("分類")
        ChipRow(Api.kinds, kind) { kind = it; reload() }
        when (kind) {
            "drama" -> ChipRow(Api.tvtypes.allLabel("全部地區"), tvtype) { tvtype = it; reload() }
            "movies" -> {
                ChipRow(Api.genres.allLabel("全部類型"), genres) { genres = it; reload() }
                ChipRow(Api.regions.allLabel("全部地區"), region) { region = it; reload() }
            }
        }
        if (kind != "tvshows") {
            ChipRow(Api.years.allLabel("全部年份"), year) { year = it; reload() }
            ChipRow(Api.orders, order) { order = it; reload() }
        }
        AnimeGrid(vm, onClick = nav.openAnime)
    }
}

@Composable
fun ListingScreen(title: String, query: Query) {
    val nav = LocalNav.current
    val vm: FeedViewModel = viewModel(key = "list:$query") { FeedViewModel(query) }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle(title)
        AnimeGrid(vm, onClick = nav.openAnime)
    }
}

@Composable
fun RankScreen() {
    val nav = LocalNav.current
    var kind by rememberSaveable { mutableIntStateOf(0) }
    var order by rememberSaveable { mutableStateOf("week") }
    fun query() = RANK_KINDS[kind].second.copy(orderby = order)
    val vm: FeedViewModel = viewModel(key = "rank") { FeedViewModel(query()) }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("排行榜")
        ChipRow(RANK_KINDS.mapIndexed { i, (n, _) -> i.toString() to n }, kind.toString()) { kind = it.toInt(); vm.refresh(query()) }
        ChipRow(RANK_ORDERS, order) { order = it; vm.refresh(query()) }
        AnimeGrid(vm, onClick = nav.openAnime)
    }
}

@Composable
fun SearchScreen() {
    val nav = LocalNav.current
    var text by rememberSaveable { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    val vm: SearchViewModel = viewModel()

    fun submit(word: String) {
        val w = word.trim()
        if (w.isEmpty()) return
        text = w
        Store.addSearchWord(w)
        vm.search(w)
    }

    Column(Modifier.fillMaxSize()) {
        ScreenTitle("搜尋")
        Row(Modifier.padding(horizontal = 28.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 18.sp),
                cursorBrush = SolidColor(Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit(text) }),
                modifier = Modifier
                    .width(520.dp)
                    .onFocusChanged { focused = it.isFocused }
                    .background(CardBg, RoundedCornerShape(24.dp))
                    .border(BorderStroke(2.dp, if (focused) Color.White else Color.Transparent), RoundedCornerShape(24.dp))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                decorationBox = { inner ->
                    if (text.isEmpty()) Text("輸入電影、劇集名稱，按 OK 開啟鍵盤", color = Gray, fontSize = 18.sp)
                    inner()
                },
            )
            Spacer(Modifier.width(12.dp))
            TvButton(onClick = { submit(text) }) { Text("搜尋") }
        }
        val results = vm.results
        val err = vm.error
        when {
            vm.loading -> Loading(Modifier.fillMaxSize())
            err != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ErrorBox(err, onRetry = { vm.search(vm.word) }) }
            results != null -> if (results.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("找不到「${vm.word}」", color = Gray, fontSize = 18.sp) }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(7),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 28.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(results, key = { it.id }) { a ->
                        AnimeCard(a, onClick = { nav.openAnime(a) }, subtitle = listOf(Api.kindName(a.kind), a.year).filter(String::isNotEmpty).joinToString(" · "))
                    }
                }
            }
            Store.searchWords.isNotEmpty() -> {
                Row(Modifier.padding(horizontal = 28.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("搜尋紀錄", color = Gray)
                    Spacer(Modifier.width(12.dp))
                    TvButton(onClick = Store::clearSearchWords) { Text("清除") }
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 28.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(Store.searchWords.toList()) { w -> TvButton(onClick = { submit(w) }) { Text(w) } }
                }
            }
        }
    }
}

enum class LocalList(val title: String, val empty: String) {
    Favorites("收藏", "還沒有收藏，在作品頁按「收藏」加入"),
    WatchLater("待看清單", "待看清單是空的，在作品頁按「＋ 待看」加入"),
    History("觀看紀錄", "還沒有觀看紀錄"),
}

@Composable
fun LocalListScreen(kind: LocalList) {
    val nav = LocalNav.current
    val list: List<Pair<com.filmhub.core.net.Anime, String?>> = when (kind) {
        LocalList.Favorites -> Store.favorites.map { it to null }
        LocalList.WatchLater -> Store.watchLater.map { it to null }
        LocalList.History -> Store.history.map { it.anime.copy(remarks = "") to if (it.finished) "已看完" else watchedLabel(it.anime, it.episodeName) }
    }
    // 多選：按「批量管理」或長按 OK 進入，按 OK 勾選，一次移除。移除要按兩次確認
    var selecting by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    var confirming by remember { mutableStateOf(false) }
    val ids = list.map { it.first.id }
    LaunchedEffect(ids) {
        selected.retainAll(ids.toSet())
        if (ids.isEmpty()) selecting = false
    }
    LaunchedEffect(selected.size) { confirming = false }
    BackHandler(enabled = selecting) {
        selecting = false
        selected.clear()
    }
    val verb = if (kind == LocalList.History) "刪除" else "移除"
    var note by remember { mutableStateOf("") }
    LaunchedEffect(selected.size) { if (selected.isNotEmpty()) note = "" }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle(
            when {
                !selecting -> kind.title
                selected.isEmpty() && note.isNotEmpty() -> "${kind.title}・$note"
                else -> "${kind.title}・已選 ${selected.size} 部"
            },
        ) {
            if (selecting) {
                TvButton(onClick = {
                    if (selected.size == ids.size) selected.clear() else { selected.clear(); selected.addAll(ids) }
                }) { Text(if (selected.size == ids.size) "全部取消" else "全選") }
                // 待看、觀看紀錄：把選的加到收藏
                if (kind != LocalList.Favorites && selected.isNotEmpty()) {
                    TvButton(onClick = {
                        val set = selected.toSet()
                        val pick = if (kind == LocalList.WatchLater) Store.watchLater.filter { it.id in set }
                        else Store.history.filter { it.anime.id in set }.map { it.anime }
                        val added = Store.addFavorites(pick)
                        selected.clear()
                        note = if (added == 0) "選的作品都已經在收藏裡" else "已加入收藏 $added 部"
                    }) { Text("加到收藏 ${selected.size} 部") }
                }
                if (selected.isNotEmpty()) {
                    TvButton(onClick = {
                        if (!confirming) {
                            confirming = true
                        } else {
                            val set = selected.toSet()
                            when (kind) {
                                LocalList.Favorites -> Store.removeFavorites(set)
                                LocalList.WatchLater -> Store.removeWatchLater(set)
                                LocalList.History -> Store.removeHistory(set)
                            }
                            selected.clear()
                            confirming = false
                        }
                    }, selected = confirming) { Text(if (confirming) "再按一次確定$verb" else "$verb ${selected.size} 部") }
                }
                TvButton(onClick = { selecting = false; selected.clear() }) { Text("完成") }
            } else if (list.isNotEmpty()) {
                TvButton(onClick = { selecting = true }) { Text("批量管理") }
                if (kind == LocalList.History) TvButton(onClick = Store::clearHistory) { Text("清除全部紀錄") }
            }
        }
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(kind.empty, color = Gray, fontSize = 18.sp)
            }
            return
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(7),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(list, key = { it.first.id }) { (a, sub) ->
                val toggle = { if (a.id in selected) selected.remove(a.id) else selected.add(a.id) }
                AnimeCard(
                    a,
                    onClick = { if (selecting) toggle() else nav.openAnime(a) },
                    subtitle = sub,
                    onLongClick = {
                        if (!selecting) selecting = true
                        toggle()
                    },
                    selected = if (selecting) a.id in selected else null,
                    favMark = selecting && kind != LocalList.Favorites && Store.isFavorite(a.id),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth())
    }
}
