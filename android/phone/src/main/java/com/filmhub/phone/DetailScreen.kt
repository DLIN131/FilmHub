package com.filmhub.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.filmhub.core.net.Anime
import com.filmhub.core.net.AnimeDetail
import com.filmhub.core.net.Query
import com.filmhub.core.net.Api
import com.filmhub.core.net.Store
import com.filmhub.core.player.PlayerActivity
import com.filmhub.core.ui.DetailViewModel

@Composable
fun DetailScreen(anime: Anime) {
    val nav = LocalNav.current
    val vm: DetailViewModel = viewModel(key = "detail:${anime.id}") { DetailViewModel(anime.id) }
    LaunchedEffect(Unit) { if (vm.detail == null) vm.load() }

    Surface(Modifier.fillMaxSize(), color = Bg) {
        Column(Modifier.fillMaxSize()) {
            TopTitle(vm.detail?.anime?.name ?: anime.name, onBack = nav.back)
            val d = vm.detail
            val err = vm.error
            when {
                d != null -> DetailBody(d)
                err != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ErrorBox(err, onRetry = vm::load)
                }
                else -> Loading(Modifier.fillMaxSize())
            }
        }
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
    var expanded by rememberSaveable { mutableStateOf(false) }

    fun play(src: Int, ep: Int) = PlayerActivity.start(context, a, src, ep)

    /** 上次看到的那一集在這個片源的第幾集（各片源集數不一定對得上，用集數名稱找） */
    fun resumeIndex(src: Int): Int? {
        val l = last ?: return null
        val eps = d.sources.getOrNull(src)?.episodes ?: return null
        val byName = eps.indexOfFirst { it.name == l.episodeName }
        return if (byName >= 0) byName else l.episode.takeIf { l.source == src && it < eps.size }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
    ) {
        // 頂部：模糊背景＋封面＋基本資料
        Box(Modifier.fillMaxWidth()) {
            AsyncImage(
                model = a.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .blur(24.dp),
            )
            Box(
                Modifier
                    .matchParentSize()
                    .background(Brush.verticalGradient(listOf(Bg.copy(alpha = 0.55f), Bg)))
            )
            Row(Modifier.padding(16.dp)) {
                AsyncImage(
                    model = a.cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(120.dp)
                        .height(168.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(CardBg),
                )
                Spacer(Modifier.width(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(a.name, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    if (d.aka.isNotEmpty()) Text(d.aka, fontSize = 12.sp, color = Gray, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val head = listOf(Api.kindName(a.kind), a.year).filter { it.isNotEmpty() }.joinToString(" · ")
                    if (head.isNotEmpty()) Text(head, fontSize = 12.sp, color = Gray)
                    d.info.forEach { Text(it, fontSize = 12.sp, color = Gray, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (a.remarks.isNotEmpty()) Text(a.remarks, fontSize = 12.sp, color = Accent)
                    if (a.score.isNotEmpty() && a.score != "0.0" && a.score != "0") Text("評分 ${a.score}", fontSize = 12.sp, color = Accent)
                }
            }
        }

        // 播放、收藏
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (d.sources.isNotEmpty()) {
                val resume = resumeIndex(source)
                Button(
                    onClick = { play(source, resume ?: 0) },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    val label = when {
                        resume == null -> "開始播放"
                        a.isMovie -> "繼續播放"
                        else -> "繼續看${Api.epLabel(d.sources[source].episodes[resume].name)}"
                    }
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else Spacer(Modifier.weight(1f))
            val fav = Store.isFavorite(a.id)
            OutlinedButton(onClick = { Store.toggleFavorite(a) }) {
                Icon(
                    if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    contentDescription = null,
                    tint = Accent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(if (fav) "已收藏" else "收藏", color = Color.White)
            }
            val later = Store.isWatchLater(a.id)
            OutlinedButton(onClick = { Store.toggleWatchLater(a) }) {
                Icon(
                    if (later) Icons.Filled.Check else Icons.Filled.Add,
                    contentDescription = null,
                    tint = Accent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("待看", color = Color.White)
            }
        }

        // 類型、地區標籤（點了開對應的列表）
        if (d.tags.isNotEmpty()) {
            FlowRow(
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                d.tags.forEach { t ->
                    Text(
                        t.name,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(CardBg)
                            .clickable { nav.openListing(t.name, t.query) }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        } else Spacer(Modifier.height(10.dp))

        // 簡介
        if (d.blurb.isNotEmpty()) {
            Text(
                d.blurb,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = Color.White.copy(alpha = 0.85f),
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .clickable { expanded = !expanded },
            )
        }
        val staff = listOfNotNull(
            d.director.takeIf { it.isNotEmpty() }?.let { "導演：$it" },
            d.actors.takeIf { it.isNotEmpty() }?.let { "演員：$it" },
        )
        staff.forEach {
            Text(
                it,
                fontSize = 12.sp,
                color = Gray,
                maxLines = if (expanded) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .clickable { expanded = !expanded },
            )
        }

        when {
            // 電視劇系列：列出各季，點了進那一季
            a.isSeries -> {
                SectionTitle("各季（共 ${d.seasons.size} 季）")
                if (d.seasons.isEmpty()) Text("這個系列暫時沒有內容", color = Gray, modifier = Modifier.padding(horizontal = 16.dp))
                Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    d.seasons.forEach { s ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(CardBg)
                                .clickable { nav.openAnime(Anime(s.id, "drama", "${a.name} ${s.name}".trim(), a.cover, s.sub, s.year)) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(s.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text(s.sub.ifEmpty { s.year }, fontSize = 12.sp, color = Gray)
                        }
                    }
                }
            }
            d.sources.isEmpty() -> Text("這部作品暫時沒有播放來源", color = Gray, modifier = Modifier.padding(16.dp))
            // 電影：每個片源只有一個正片，直接列片源按鈕
            a.isMovie -> {
                SectionTitle("片源（共 ${d.sources.size} 個，播不動會自動換下一個）")
                FlowRow(
                    Modifier.padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    d.sources.forEachIndexed { i, s ->
                        val current = last != null && last.source == i
                        Text(
                            s.name,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(160.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (current) Accent else CardBg)
                                .clickable { source = i; play(i, 0) }
                                .padding(vertical = 10.dp, horizontal = 6.dp),
                        )
                    }
                }
            }
            // 連續劇：片源＋選集
            else -> {
                Spacer(Modifier.height(12.dp))
                if (d.sources.size > 1) {
                    ChipRow(d.sources.mapIndexed { i, s -> i.toString() to s.name }, source.toString()) { source = it.toInt() }
                }
                val eps = d.sources[source].episodes
                val cur = resumeIndex(source)
                Text("選集（共 ${eps.size} 集）", fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp))
                FlowRow(
                    Modifier.padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    eps.forEachIndexed { i, e ->
                        val current = cur == i
                        Text(
                            e.name,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = Color.White,
                            modifier = Modifier
                                .width(76.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (current) Accent else CardBg)
                                .clickable { play(source, i) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                        )
                    }
                }
            }
        }

        if (d.related.isNotEmpty()) {
            SectionTitle("猜你喜歡")
            AnimeRow(d.related, onClick = nav.openAnime)
        }
        Spacer(Modifier.height(24.dp))
    }
}
