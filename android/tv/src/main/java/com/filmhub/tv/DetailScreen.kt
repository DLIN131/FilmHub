package com.filmhub.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.filmhub.core.net.Anime
import com.filmhub.core.net.AnimeDetail
import com.filmhub.core.net.Api
import com.filmhub.core.net.Store
import com.filmhub.core.player.PlayerActivity
import com.filmhub.core.ui.DetailViewModel
import kotlinx.coroutines.delay

@Composable
fun DetailScreen(anime: Anime) {
    val vm: DetailViewModel = viewModel(key = "detail:${anime.id}") { DetailViewModel(anime.id) }
    LaunchedEffect(Unit) { if (vm.detail == null) vm.load() }
    val d = vm.detail
    val err = vm.error
    when {
        d != null -> DetailBody(d)
        err != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ErrorBox(err, onRetry = vm::load) }
        else -> Loading(Modifier.fillMaxSize())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailBody(d: AnimeDetail) {
    val context = LocalContext.current
    val nav = LocalNav.current
    val a = d.anime
    val last = Store.lastWatched(a.id)
    var source by rememberSaveable { mutableIntStateOf(last?.source?.coerceIn(0, (d.sources.size - 1).coerceAtLeast(0)) ?: 0) }
    val playFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(100)
        runCatching { playFocus.requestFocus() }
    }

    fun play(src: Int, ep: Int) = PlayerActivity.start(context, a, src, ep)

    /** 上次看到的那一集在這個片源的第幾集（各片源集數不一定對得上，用集數名稱找） */
    fun resumeIndex(src: Int): Int? {
        val l = last ?: return null
        val eps = d.sources.getOrNull(src)?.episodes ?: return null
        val byName = eps.indexOfFirst { it.name == l.episodeName }
        return if (byName >= 0) byName else l.episode.takeIf { l.source == src && it < eps.size }
    }

    Box(Modifier.fillMaxSize()) {
        AsyncImage(
            model = a.cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .matchParentSize()
                .blur(40.dp),
        )
        Box(
            Modifier
                .matchParentSize()
                .background(Brush.horizontalGradient(listOf(Bg.copy(alpha = 0.92f), Bg.copy(alpha = 0.75f))))
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 48.dp, vertical = 32.dp)
        ) {
            Row {
                AsyncImage(
                    model = a.cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(200.dp)
                        .height(280.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(CardBg),
                )
                Spacer(Modifier.width(32.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(a.name, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (d.aka.isNotEmpty()) Text(d.aka, color = Gray, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val info = (listOf(Api.kindName(a.kind), a.year) + d.info + listOf(a.remarks))
                        .filter { it.isNotEmpty() }.joinToString("  ·  ")
                    if (info.isNotEmpty()) Text(info, color = Gray, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val score = a.score.takeIf { it.isNotEmpty() && it != "0" && it != "0.0" }
                    val tagLine = listOfNotNull(score?.let { "★ $it" }, d.tags.joinToString(" / ") { it.name }.takeIf { it.isNotEmpty() })
                    if (tagLine.isNotEmpty()) Text(tagLine.joinToString("   "), color = Accent, fontSize = 15.sp)
                    if (d.director.isNotEmpty()) Text("導演：${d.director}", color = Gray, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (d.actors.isNotEmpty()) Text("演員：${d.actors}", color = Gray, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (d.blurb.isNotEmpty()) {
                        Text(
                            d.blurb,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (d.sources.isNotEmpty()) {
                            val resume = resumeIndex(source)
                            val label = when {
                                resume == null -> "▶ 開始播放"
                                a.isMovie -> "▶ 繼續播放"
                                else -> "▶ 繼續看${Api.epLabel(d.sources[source].episodes[resume].name)}"
                            }
                            TvButton(
                                onClick = { play(source, resume ?: 0) },
                                modifier = Modifier.focusRequester(playFocus),
                            ) { Text(label) }
                        }
                        val fav = Store.isFavorite(a.id)
                        TvButton(
                            onClick = { Store.toggleFavorite(a) },
                            modifier = if (d.sources.isEmpty()) Modifier.focusRequester(playFocus) else Modifier,
                        ) { Text(if (fav) "♥ 已收藏" else "♡ 收藏") }
                        val later = Store.isWatchLater(a.id)
                        TvButton(onClick = { Store.toggleWatchLater(a) }) { Text(if (later) "✓ 已在待看" else "＋ 待看") }
                        d.tags.firstOrNull()?.let { t ->
                            TvButton(onClick = { nav.openListing(t.name, t.query) }) { Text("更多${t.name}") }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            when {
                // 電視劇系列：列出各季
                a.isSeries -> {
                    Text("各季（共 ${d.seasons.size} 季）", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    if (d.seasons.isEmpty()) Text("這個系列暫時沒有內容", color = Gray, fontSize = 18.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        d.seasons.forEach { s ->
                            TvButton(onClick = {
                                nav.openAnime(Anime(s.id, "drama", "${a.name} ${s.name}".trim(), a.cover, s.sub, s.year))
                            }) {
                                Text(listOf(s.name, s.sub.ifEmpty { s.year }).filter(String::isNotEmpty).joinToString(" · "), maxLines = 1)
                            }
                        }
                    }
                }
                d.sources.isEmpty() -> Text("這部作品暫時沒有播放來源", color = Gray, fontSize = 18.sp)
                // 電影：每個片源只有一個正片
                a.isMovie -> {
                    Text("片源（共 ${d.sources.size} 個，播不動會自動換下一個）", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        d.sources.forEachIndexed { i, s ->
                            TvButton(
                                onClick = { source = i; play(i, 0) },
                                selected = last != null && last.source == i,
                                modifier = Modifier.width(220.dp),
                            ) { Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
                // 連續劇：片源（橫向捲動）＋選集
                else -> {
                    if (d.sources.size > 1) {
                        Text("片源", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        ChipRow(
                            d.sources.mapIndexed { i, s -> i.toString() to s.name },
                            source.toString(),
                            // ChipRow 自帶 28dp 左右邊距，這頁本身已經有 48dp，往左拉回來對齊
                            modifier = Modifier.offset(x = (-28).dp),
                        ) { source = it.toInt() }
                        Spacer(Modifier.height(6.dp))
                    }
                    val eps = d.sources[source].episodes
                    val cur = resumeIndex(source)
                    Text("選集（共 ${eps.size} 集）", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        eps.forEachIndexed { i, e ->
                            TvButton(
                                onClick = { play(source, i) },
                                selected = cur == i,
                                modifier = Modifier.width(96.dp),
                            ) { Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
            if (d.related.isNotEmpty()) {
                Spacer(Modifier.height(28.dp))
                AnimeRow(
                    "猜你喜歡",
                    d.related,
                    onClick = nav.openAnime,
                    modifier = Modifier.offset(x = (-28).dp),
                )
            }
        }
    }
}
