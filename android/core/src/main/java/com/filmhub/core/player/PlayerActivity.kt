package com.filmhub.core.player

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.filmhub.core.net.Anime
import com.filmhub.core.Prefs
import com.filmhub.core.net.Api
import com.filmhub.core.net.AnimeDetail
import com.filmhub.core.net.PlaySource
import com.filmhub.core.net.friendly
import com.filmhub.core.net.HistoryItem
import com.filmhub.core.net.Store
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 全螢幕播放器，手機和電視共用。影片是 HLS（m3u8）。
 *
 * 觸控：點一下顯示／隱藏控制列，雙擊左右半邊快退／快進 10 秒，控制列有上一集、下一集、選集、片源、倍速。
 * 遙控器：左右 = 快退／快進（長按加速），OK = 暫停／播放，長按 OK = 按住期間 2 倍速，
 * 上鍵或選單鍵 = 選項（選集、片源、倍速），下鍵 = 顯示進度列，返回 = 離開。看完自動播下一集。
 * 片源：一部作品有很多個片源，播放失敗或 25 秒都載不出來就自動換下一個（同一集、接著原本的時間）。
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_COVER = "cover"
        private const val EXTRA_REMARKS = "remarks"
        private const val EXTRA_YEAR = "year"
        private const val EXTRA_TAG = "tag"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_EPISODE = "episode"
        private const val STALL_MS = 25_000L
        private const val SEEK_STEP_MS = 10_000L
        private const val BOOST_SPEED = 2f
        private const val AUTO_REPEAT_GAP_MS = 200L
        private const val OVERLAY_TIMEOUT_MS = 4_000L
        private const val ACCENT = 0xFFF5A524.toInt()

        fun start(context: Context, anime: Anime, source: Int, episode: Int) {
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_ID, anime.id)
                    .putExtra(EXTRA_KIND, anime.kind)
                    .putExtra(EXTRA_NAME, anime.name)
                    .putExtra(EXTRA_COVER, anime.cover)
                    .putExtra(EXTRA_REMARKS, anime.remarks)
                    .putExtra(EXTRA_YEAR, anime.year)
                    .putExtra(EXTRA_TAG, anime.tag)
                    .putExtra(EXTRA_SOURCE, source)
                    .putExtra(EXTRA_EPISODE, episode)
            )
        }
    }

    private lateinit var player: ExoPlayer
    private lateinit var anime: Anime
    private var sources: List<PlaySource> = emptyList()
    private var source = 0
    private var names: List<String> = emptyList()
    private var urls: List<String> = emptyList()
    private var episode = 0
    private var ended = false
    /** 開始播放了沒（有畫面）；還沒開始就失敗＝片源壞了，自動換 */
    private var started = false
    private var stallJob: Job? = null
    /** 這一集自動換片源時試過哪些（全部失敗就停，不要無限輪迴） */
    private val tried = HashSet<Int>()
    /** 片源預先檢查：片源 → 播放清單花了幾毫秒（-1＝連不上）；只對 [probeFor] 這一集有效 */
    private val probe = HashMap<Int, Long>()
    private var probeFor = ""
    private var probeJob: Job? = null

    private lateinit var controls: View
    private lateinit var sourceBtn: TextView
    private lateinit var titleView: TextView
    private lateinit var status: TextView
    private lateinit var timeText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var hint: TextView
    private lateinit var playBtn: TextView
    private lateinit var prevBtn: TextView
    private lateinit var nextBtn: TextView
    private lateinit var speedBtn: TextView
    private var hintJob: Job? = null
    private var overlayJob: Job? = null
    private var dragging = false
    private var speed = 1f

    private var seekTarget: Long? = null
    private var okDown = false
    private var boosting = false
    private var lastOkUp = 0L
    private var boostRelease: Job? = null

    private val mediaSourceFactory by lazy {
        val http = OkHttpDataSource.Factory(Api.client).setUserAgent(Api.USER_AGENT)
        DefaultMediaSourceFactory(this).setDataSourceFactory(http)
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && !started) {
                started = true
                stallJob?.cancel()
                tried.clear()
                tried += source
            }
            if (!isPlaying) showOverlay() else updateOverlay()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                ended = true
                Store.savePosition(anime.id, epName(episode), 0L)
                if (episode < urls.lastIndex) {
                    showHint("自動播放下一集")
                    playEpisode(episode + 1, 0L)
                } else {
                    Store.setFinished(anime.id, true)
                    showHint("已經是最後一集")
                    showOverlay()
                }
            }
            updateOverlay()
        }

        override fun onPlayerError(error: PlaybackException) {
            // 播到一半斷線：先原地重試一次；一開始就失敗：片源壞了，換下一個
            if (started && !retried) {
                retried = true
                showHint("網路錯誤，重新連線中…")
                player.prepare()
                return
            }
            sourceFailed("播放失敗（${error.errorCodeName}）")
        }
    }

    private var retried = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val id = intent.getStringExtra(EXTRA_ID).orEmpty()
        anime = Anime(
            id = id,
            kind = intent.getStringExtra(EXTRA_KIND) ?: id.substringBefore('/'),
            name = intent.getStringExtra(EXTRA_NAME).orEmpty(),
            cover = intent.getStringExtra(EXTRA_COVER).orEmpty(),
            remarks = intent.getStringExtra(EXTRA_REMARKS).orEmpty(),
            year = intent.getStringExtra(EXTRA_YEAR).orEmpty(),
            tag = intent.getStringExtra(EXTRA_TAG).orEmpty(),
        )
        source = intent.getIntExtra(EXTRA_SOURCE, 0)
        episode = intent.getIntExtra(EXTRA_EPISODE, 0)
        if (id.isEmpty()) {
            finish()
            return
        }
        speed = Prefs.speed

        player = ExoPlayer.Builder(this).setMediaSourceFactory(mediaSourceFactory).build()
            .also { it.addListener(listener) }

        val playerView = PlayerView(this).apply {
            player = this@PlayerActivity.player
            useController = false
            isFocusable = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
        }
        hint = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            setBackgroundColor(0xAA000000.toInt())
            setPadding(28, 14, 28, 14)
            visibility = View.GONE
        }
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (controls.visibility == View.VISIBLE) controls.visibility = View.GONE else showOverlay()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = window.decorView.width
                when {
                    e.x < w / 3f -> seekRelative(-SEEK_STEP_MS)
                    e.x > w * 2 / 3f -> seekRelative(SEEK_STEP_MS)
                    else -> togglePlay()
                }
                return true
            }
        })
        val touchLayer = View(this).apply {
            setOnTouchListener { _, ev -> gestures.onTouchEvent(ev); true }
        }

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(playerView)
            addView(touchLayer, FrameLayout.LayoutParams(-1, -1))
            controls = buildOverlay()
            addView(controls, FrameLayout.LayoutParams(-1, -1))
            addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                topMargin = 40
                rightMargin = 40
            })
        })

        onBackPressedDispatcher.addCallback(this) { finish() }

        startTicker()
        titleView.text = anime.name
        showHint("載入中…", long = true)
        showOverlay()
        lifecycleScope.launch {
            val d: AnimeDetail = try {
                Api.detail(anime.id)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                showHint("載入失敗：${e.friendly()}", long = true)
                return@launch
            }
            sources = d.sources
            if (sources.isEmpty()) {
                showHint("這部作品暫時沒有播放來源", long = true)
                return@launch
            }
            if (d.anime.name.isNotEmpty()) anime = d.anime
            useSource(source.coerceIn(0, sources.lastIndex))
            sourceBtn.visibility = if (sources.size > 1) View.VISIBLE else View.GONE
            episode = episode.coerceIn(0, urls.lastIndex)
            val startMs = Store.position(anime.id, epName(episode))
            playEpisode(episode, startMs)
            if (startMs > 0) showHint("從 ${fmtTime(startMs)} 繼續播放")
        }
    }

    private fun useSource(k: Int) {
        source = k
        names = sources[k].episodes.map { it.name }
        urls = sources[k].episodes.map { it.url }
    }

    private fun epName(ep: Int) = names.getOrElse(ep) { "${ep + 1}" }

    /** 在另一個片源找同一集：先比集數名稱，找不到就用同樣的位置 */
    private fun sameEpisode(k: Int, name: String, idx: Int): Int {
        val eps = sources[k].episodes
        val i = eps.indexOfFirst { it.name == name }
        return if (i >= 0) i else if (idx < eps.size) idx else -1
    }

    /** 換片源，同一集、接著目前的時間 */
    private fun switchSource(k: Int, auto: Boolean = false) {
        if (k == source || k !in sources.indices) return
        val name = epName(episode)
        val i = sameEpisode(k, name, episode)
        if (i < 0) {
            showHint("「${sources[k].name}」沒有這一集")
            return
        }
        val pos = if (started) player.currentPosition else Store.position(anime.id, name)
        if (started) saveProgress()
        useSource(k)
        if (!auto) tried.clear()
        playEpisode(i, pos, keepTried = true)
        showHint(if (auto) "自動換到「${sources[k].name}」" else "已換到「${sources[k].name}」", long = auto)
    }

    /**
     * 目前片源播不了：換還沒試過、有這一集的片源——預先檢查過的先換快的，確定連不上的跳過；
     * 都沒有了就提示手動換
     */
    private fun sourceFailed(why: String) {
        stallJob?.cancel()
        tried += source
        val name = epName(episode)
        val known = if (probeFor == name) probe else emptyMap()
        val next = (1 until sources.size).map { (source + it) % sources.size }
            .filter { it !in tried && sameEpisode(it, name, episode) >= 0 && (known[it] ?: 0L) >= 0 }
            .sortedBy { known[it] ?: Long.MAX_VALUE } // 測過的照速度在前，還沒測完的照原本順序在後
            .firstOrNull()
        if (next != null) {
            showHint("$why，換下一個片源…", long = true)
            switchSource(next, auto = true)
            return
        }
        showHint("$why，請換其他片源試試", long = true)
        showOverlay()
    }

    /** 同時測這一集所有片源的播放清單（同一集換片源不重測）；正在播的確定連不上、又還沒開始播，就不用等，直接換 */
    private fun startProbe() {
        val name = epName(episode)
        if (probeFor == name) return
        probeFor = name
        probe.clear()
        probeJob?.cancel()
        val ep = episode
        probeJob = lifecycleScope.launch {
            val gate = Semaphore(8)
            sources.indices.forEach { k ->
                val i = sameEpisode(k, name, ep)
                if (i < 0) return@forEach
                launch {
                    val v = gate.withPermit { Api.probe(sources[k].episodes[i].url) } ?: return@launch
                    if (probeFor != name) return@launch
                    probe[k] = v
                    if (k == source && v < 0 && !started && epName(episode) == name) sourceFailed("片源連不上")
                }
            }
        }
    }

    private fun probeLabel(k: Int): String = when (val v = if (probeFor == epName(episode)) probe[k] else null) {
        null -> ""
        in Long.MIN_VALUE..-1L -> "　✗ 連不上"
        else -> "　%.1f 秒".format(v / 1000f)
    }

    private fun button(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(26, 14, 26, 14)
        isFocusable = false
        background = GradientDrawable().apply {
            cornerRadius = 40f
            setColor(0x33FFFFFF)
        }
        setOnClickListener {
            onClick()
            showOverlay()
        }
    }

    private fun buildOverlay(): View {
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            maxLines = 1
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
        }
        val back = button("‹ 返回") { finish() }
        val episodes = button("選集") { chooseEpisode() }
        sourceBtn = button("片源") { chooseSource() }.apply { visibility = View.GONE }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 32, 40, 24)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xAA000000.toInt(), 0x00000000)
            )
            addView(back)
            addView(titleView, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 24; rightMargin = 24 })
            addView(sourceBtn)
            addView(View(context), LinearLayout.LayoutParams(16, 1))
            addView(episodes)
        }

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            minWidth = 80
        }
        timeText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(16, 0, 0, 0)
        }
        seekBar = SeekBar(this).apply {
            max = 1000
            isFocusable = false
            progressTintList = ColorStateList.valueOf(ACCENT)
            thumbTintList = ColorStateList.valueOf(ACCENT)
            secondaryProgressTintList = ColorStateList.valueOf(0x66FFFFFF)
            progressBackgroundTintList = ColorStateList.valueOf(0x33FFFFFF)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = duration() ?: return
                        timeText.text = "${fmtTime(dur * p / 1000)} / ${fmtTime(dur)}"
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar) {
                    dragging = true
                    showOverlay()
                }

                override fun onStopTrackingTouch(sb: SeekBar) {
                    dragging = false
                    duration()?.let { player.seekTo(it * sb.progress / 1000) }
                    showOverlay()
                }
            })
        }
        val seekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(status)
            addView(seekBar, LinearLayout.LayoutParams(0, -2, 1f))
            addView(timeText)
        }

        prevBtn = button("⏮ 上一集") { if (episode > 0) playEpisode(episode - 1, positionFor(episode - 1)) }
        playBtn = button("❚❚") { togglePlay() }
        nextBtn = button("下一集 ⏭") { if (episode < urls.lastIndex) playEpisode(episode + 1, positionFor(episode + 1)) }
        speedBtn = button("1.0x") { chooseSpeed() }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 12, 0, 0)
            fun gap() = View(context).also { addView(it, LinearLayout.LayoutParams(20, 1)) }
            addView(button("-10s") { seekRelative(-SEEK_STEP_MS) }); gap()
            addView(playBtn); gap()
            addView(button("+10s") { seekRelative(SEEK_STEP_MS) })
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(prevBtn); gap()
            addView(nextBtn); gap()
            addView(speedBtn)
        }

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 32)
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000)
            )
            addView(seekRow)
            addView(btnRow)
        }

        return FrameLayout(this).apply {
            addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            visibility = View.GONE
        }
    }

    private fun positionFor(ep: Int) = Store.position(anime.id, epName(ep))

    private fun playEpisode(ep: Int, positionMs: Long, keepTried: Boolean = false) {
        if (urls.isEmpty()) return
        if (started && ep != episode) saveProgress()
        episode = ep
        ended = false
        started = false
        retried = false
        if (!keepTried) tried.clear()
        val name = epName(ep)
        titleView.text = if (anime.isMovie) "${anime.name}　${sources[source].name}" else "${anime.name}　${Api.epLabel(name)}"
        prevBtn.alpha = if (ep > 0) 1f else 0.35f
        nextBtn.alpha = if (ep < urls.lastIndex) 1f else 0.35f
        val url = urls[ep]
        val item = MediaItem.Builder().setUri(url).apply {
            if (url.contains(".m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        player.setMediaItem(item, positionMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = true
        player.setPlaybackSpeed(speed)
        speedBtn.text = "${speed}x"
        Store.addHistory(HistoryItem(anime, source, ep, name))
        armStall()
        startProbe()
        showOverlay()
    }

    /** 太久都沒開始播：多半是片源卡住，換下一個（App 在背景時不算） */
    private fun armStall() {
        stallJob?.cancel()
        if (started || urls.isEmpty()) return
        stallJob = lifecycleScope.launch {
            delay(STALL_MS)
            if (!started) sourceFailed("片源載入太久")
        }
    }

    private fun duration(): Long? = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }

    // ---------- 控制列 ----------

    private fun showOverlay() {
        controls.visibility = View.VISIBLE
        updateOverlay()
        overlayJob?.cancel()
        overlayJob = lifecycleScope.launch {
            delay(OVERLAY_TIMEOUT_MS)
            while (isActive && (!player.isPlaying || seekTarget != null || boosting || dragging)) delay(500)
            controls.visibility = View.GONE
        }
    }

    private fun updateOverlay() {
        if (controls.visibility != View.VISIBLE) return
        playBtn.text = if (player.playWhenReady && !ended) "❚❚" else "▶"
        status.text = when {
            boosting -> "▶▶ 2x"
            seekTarget != null -> if (seekTarget!! >= player.currentPosition) "▶▶" else "◀◀"
            player.playbackState == Player.STATE_BUFFERING -> "…"
            else -> ""
        }
        if (dragging) return
        val dur = duration() ?: 0L
        val pos = seekTarget ?: player.currentPosition
        timeText.text = "${fmtTime(pos)} / ${if (dur > 0) fmtTime(dur) else "--:--"}"
        if (dur > 0) {
            seekBar.progress = (pos * 1000 / dur).toInt()
            seekBar.secondaryProgress = (player.bufferedPosition * 1000 / dur).toInt()
        }
    }

    private fun startTicker() {
        lifecycleScope.launch {
            var n = 0
            while (isActive) {
                updateOverlay()
                // 每 10 秒存一次進度：App 閃退、被系統關掉、電視直接關機也不會整段進度不見
                if (++n % 20 == 0 && started && player.isPlaying) saveProgress()
                delay(500)
            }
        }
    }

    // ---------- 動作 ----------

    private fun seekRelative(delta: Long) {
        val dur = duration() ?: return
        player.seekTo((player.currentPosition + delta).coerceIn(0L, dur))
        showHint(if (delta > 0) "快進 ${delta / 1000} 秒" else "快退 ${-delta / 1000} 秒")
        showOverlay()
    }

    private fun seekBy(forward: Boolean, repeat: Int) {
        val dur = duration() ?: return
        val base = seekTarget ?: player.currentPosition
        val step = if (repeat == 0) SEEK_STEP_MS else (dur / 150).coerceIn(2_000L, 30_000L)
        seekTarget = (base + if (forward) step else -step).coerceIn(0L, dur)
        showOverlay()
    }

    private fun commitSeek() {
        val target = seekTarget ?: return
        seekTarget = null
        player.seekTo(target)
        if (ended) {
            ended = false
            player.play()
        }
        showOverlay()
    }

    private fun startBoost() {
        boosting = true
        seekTarget = null
        if (!player.isPlaying) player.play()
        player.setPlaybackSpeed(BOOST_SPEED)
        showOverlay()
    }

    private fun stopBoost() {
        boosting = false
        player.setPlaybackSpeed(speed)
        showOverlay()
    }

    private fun togglePlay() {
        if (ended) {
            ended = false
            player.seekTo(0)
            player.play()
        } else {
            player.playWhenReady = !player.playWhenReady
        }
        showOverlay()
    }

    private fun chooseEpisode() {
        if (names.size <= 1) {
            showHint(if (anime.isMovie) "電影只有一集，可以換片源" else "只有一集")
            return
        }
        val labels = names.mapIndexed { i, n -> Api.epLabel(n) + if (i == episode) "（播放中）" else "" }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("選集")
            .setSingleChoiceItems(labels, episode) { d, i ->
                d.dismiss()
                if (i != episode) playEpisode(i, positionFor(i))
            }
            .show()
    }

    private fun chooseSpeed() {
        val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        val labels = speeds.map { "${it}x" }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("播放速度")
            .setSingleChoiceItems(labels, speeds.indexOf(speed).coerceAtLeast(0)) { d, i ->
                d.dismiss()
                speed = speeds[i]
                Prefs.speed = speed
                player.setPlaybackSpeed(speed)
                speedBtn.text = "${speed}x"
            }
            .show()
    }

    // ---------- 選項、片源 ----------

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    /** 遙控器上鍵：所有選項集中在一個選單 */
    private fun showOptions() {
        if (urls.isEmpty()) return
        val items = buildList {
            if (names.size > 1) add("選集（${Api.epLabel(epName(episode))}）" to { chooseEpisode() })
            if (sources.size > 1) add("片源（${sources[source].name}）" to { chooseSource() })
            add("播放速度：${speed}x" to { chooseSpeed() })
        }
        dialog().setTitle("選項").setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    /** 換片源：沒有這一集的片源標成灰色、不能選 */
    private fun chooseSource() {
        if (sources.size <= 1) return
        val name = epName(episode)
        val labels = sources.mapIndexed { k, s ->
            s.name + when {
                k == source -> "（播放中）"
                sameEpisode(k, name, episode) < 0 -> "（沒有這一集）"
                else -> ""
            } + probeLabel(k)
        }.toTypedArray()
        dialog()
            .setTitle("片源（看不了或很卡就換一個）")
            .setSingleChoiceItems(labels, source) { d, k ->
                d.dismiss()
                switchSource(k)
            }
            .show()
    }

    // ---------- 遙控器 ----------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0

        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (down) seekBy(false, event.repeatCount) else commitSeek()
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down) seekBy(true, event.repeatCount) else commitSeek()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_SPACE -> {
                // 短按：暫停／播放；長按：放開前以 2 倍速播放。
                // 部分紅外線遙控器長按是連續送很密的「按下＋放開」，所以用間隔判斷。
                val now = SystemClock.uptimeMillis()
                if (down) {
                    if (event.repeatCount == 0) {
                        okDown = true
                        if (now - lastOkUp < AUTO_REPEAT_GAP_MS) {
                            boostRelease?.cancel()
                            if (!boosting) startBoost()
                        }
                    } else if (okDown && !boosting) {
                        startBoost()
                    }
                } else {
                    lastOkUp = now
                    if (boosting) {
                        boostRelease?.cancel()
                        boostRelease = lifecycleScope.launch {
                            delay(AUTO_REPEAT_GAP_MS)
                            stopBoost()
                        }
                    } else if (okDown) {
                        togglePlay()
                    }
                    okDown = false
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (first) togglePlay()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (first) { player.play(); showOverlay() }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (first) { player.pause(); showOverlay() }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (first && episode < urls.lastIndex) playEpisode(episode + 1, positionFor(episode + 1))
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (first && episode > 0) playEpisode(episode - 1, positionFor(episode - 1))
                return true
            }
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_BOOKMARK -> {
                if (first) chooseSource()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                if (first) showOptions()
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (first) {
                    if (controls.visibility == View.VISIBLE && player.isPlaying) controls.visibility = View.GONE
                    else showOverlay()
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showHint(text: String, long: Boolean = false) {
        hint.text = text
        hint.visibility = View.VISIBLE
        hintJob?.cancel()
        hintJob = lifecycleScope.launch {
            delay(if (long) 6_000 else 1_800)
            hint.visibility = View.GONE
        }
    }

    /** 看到最後 30 秒內就當作看完，下次從頭開始 */
    private fun saveProgress() {
        if (urls.isEmpty() || !started) return
        val pos = player.currentPosition
        val dur = player.duration
        val done = ended || (dur > 0 && dur - pos < 30_000)
        Store.savePosition(anime.id, epName(episode), if (done) 0L else pos, dur.coerceAtLeast(0L))
        // 最後一集看完就不再出現在「繼續觀看」
        if (done && episode == urls.lastIndex) Store.setFinished(anime.id, true)
    }

    override fun onPause() {
        super.onPause()
        if (!::player.isInitialized) return
        boostRelease?.cancel()
        if (boosting) stopBoost()
        okDown = false
        stallJob?.cancel()
        saveProgress()
        player.pause()
    }

    override fun onResume() {
        super.onResume()
        if (::player.isInitialized && !started && urls.isNotEmpty()) {
            player.playWhenReady = true
            armStall()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stallJob?.cancel()
        if (::player.isInitialized) player.release()
    }
}

/** 毫秒 → 1:23:45 或 12:34 */
fun fmtTime(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
