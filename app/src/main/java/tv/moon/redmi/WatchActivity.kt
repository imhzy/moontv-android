package tv.moon.redmi

import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent.*
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class WatchActivity : TvActivity(), Player.Listener {
    private lateinit var queue: Queue
    private lateinit var film: Film
    private val live get() = queue.channels.isNotEmpty()
    private val channel get() = queue.channels[index]
    private var index = 0
    private var position = 0L
    private var resume = true
    private var player: ExoPlayer? = null
    private lateinit var sourceFactory: DefaultMediaSourceFactory
    private var ads: AdPlayback? = null
    private lateinit var surface: PlayerView
    private lateinit var danmaku: DanmakuView
    private lateinit var hud: FrameLayout
    private lateinit var top: TextView
    private lateinit var description: TextView
    private lateinit var status: TextView
    private lateinit var timer: TextView
    private lateinit var tech: TextView
    private lateinit var played: View
    private lateinit var buffer: View
    private lateinit var playButton: TextView
    private lateinit var seekBar: FrameLayout
    private lateinit var digits: TextView
    private var station: TextView? = null
    private val channelKeysLR by lazy { live && horizontalTuning }
    private val stepSeconds by lazy { seekInterval }
    private var stationJob: Job? = null
    private var digitJob: Job? = null
    private var buttonBeforeSeek: View? = null
    private var session: TvMediaSession? = null
    private val transportKeys = RepeatGate()
    private var dmButton: TextView? = null
    private var speedButton: TextView? = null
    private var hideJob: Job? = null
    private var updateJob: Job? = null
    private var seekJob: Job? = null
    private var danmakuJob: Job? = null
    private var target: Long? = null
    private var dmStatus = ""
    private var lastSave = 0L
    private var lastRecord: Triple<String, Int, Long>? = null
    private var canSave = false
    private var error = ""
    private val attempted = mutableSetOf<String>()
    private var skip = Skip()
    private var bypassIntro = false
    private var bypassOutro = false
    private var activeBufferMode = BufferMode.AGGRESSIVE
    private val savedBufferMode get() = BufferMode.from(settings.getString("vodBufferMode", null))
    private fun bufferTarget(mode: BufferMode) =
        mode.target(live, app.economy, (Runtime.getRuntime().maxMemory() / 1048576).toInt())

    private var speed = 1f
    private var selection: TrackSelection? = null
    private val total get() = (player?.duration ?: 0L).coerceAtLeast(0L)
    private val pos get() = target ?: player?.currentPosition?.coerceAtLeast(0) ?: position
    private val showDm get() = settings.getBoolean("show", true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        queue = app.queue ?: run { finish(); return }
        film = queue.current
        index = queue.index
        position = queue.startMs
        speed = if (live) 1f else settings.getFloat("speed", 1f)
        scene.setBackgroundColor(0xff000000.toInt())
        surface = scene.place(PlayerView(this).apply {
            useController = false
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            resizeMode = settings.getInt("fit", AspectRatioFrameLayout.RESIZE_MODE_FIT)
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        }, 0, 0, MATCH, MATCH)
        danmaku = scene.place(DanmakuView(this), 0, 0, MATCH, MATCH)
        danmaku.configure()
        status = scene.text("", 287, 300, 706, 107, 22, WHITE, true, 2, true)
        status.background = shape(0xd20b1521.toInt(), 20)
        status.visibility = View.GONE
        controls()
    }

    private fun controls() {
        hud = scene.box()
        hud.box(0, 0, MATCH, 186).background = gradient(0xdf02080e.toInt(), CLEAR, vertical = true)
        hud.box(0, 400, MATCH, 320).background = gradient(CLEAR, 0xda050a11.toInt(), 0xfe050b12.toInt(), vertical = true)
        top = hud.text("", 58, 38, 870, 56, 32, bold = true)
        description = hud.text("", 59, 95, 960, 38, 18, MINT)
        tech = hud.text("", 940, 44, 284, 46, 18, QUIET)
        tech.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        timer = hud.text("", 60, 489, 1165, 43, 22, bold = true)
        seekBar = hud.box(54, 531, 1171, 45).apply {
            isFocusable = !live
            background = null
            box(6, 18, 1158, 8).background = shape(0x4266788c, 4)
            buffer = box(6, 18, 1158, 8).apply { background = shape(0x8790a4ba.toInt(), 4); pivotX = 0f }
            played = box(6, 18, 1158, 8).apply { background = shape(MINT, 4); pivotX = 0f }
            setOnFocusChangeListener { _, focused ->
                val scale = if (focused) 1.55f else 1f
                for (i in 0 until childCount) getChildAt(i).scaleY = scale
                played.background = shape(if (focused) WHITE else MINT, 4)
            }
            if (!live) setOnClickListener { toggle() }
        }
        playButton = hud.action("暂停", 60, 592, 147, 55) { toggle() }
        playButton.setOnLongClickListener { fullScreenConfirm(true); true }
        if (live) {
            hud.action("上一台", 224, 592, 134, 55) { changeChannel(-1) }
            hud.action("下一台", 375, 592, 134, 55) { changeChannel(1) }
            hud.action("频道列表", 526, 592, 156, 55) { channelMenu() }
            hud.action("画面比例", 699, 592, 164, 55) { aspectMenu() }
        } else {
            hud.action("下一集", 221, 592, 128, 55) { step(1) }
            hud.action("选集", 363, 592, 112, 55) { episodeMenu() }
            hud.action("换源", 489, 592, 113, 55) { sourceMenu() }
            speedButton = hud.action("${speed}×", 616, 592, 108, 55) { speedMenu() }
            dmButton = hud.action("弹幕", 738, 592, 154, 55) { danmakuMenu() }
            hud.action("跳片头尾", 906, 592, 157, 55) { skipMenu() }
            hud.action("更多", 1077, 592, 141, 55) { moreMenu() }
        }
        val tip = when {
            channelKeysLR -> "左右选按钮     ·     下键选台     ·     返回收起后左右换台"
            live -> "上下换台     ·     左右选按钮     ·     全屏长按确定或菜单选台"
            else -> "上键到进度条     ·     左右跳 $stepSeconds 秒     ·     返回收起     ·     全屏长按确定调弹幕"
        }
        hud.text(tip,
            60, 661, 1160, 30, 16, QUIET)
        if (channelKeysLR) station = scene.text("", 54, 42, 529, 100, 21, WHITE, true, 2).apply {
            background = shape(0xda0b1521.toInt(), 14)
            setPadding(p(21), 0, p(17), 0)
            visibility = View.GONE
        }
        digits = scene.text("", 999, 65, 210, 76, 33, MINT, true, center = true)
        digits.background = shape(PANEL)
        digits.visibility = View.GONE
        seekBar.contentDescription = "播放进度，左右调整"
        hud.visibility = View.GONE
    }

    override fun onStart() {
        super.onStart()
        if (!::queue.isInitialized || player != null) return
        val small = app.economy
        activeBufferMode = savedBufferMode
        val bufferTarget = bufferTarget(activeBufferMode)
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(bufferTarget.refillSeconds * 1000, bufferTarget.maxSeconds * 1000,
                if (live) 900 else 1300, 2500)
            .setTargetBufferBytes(bufferTarget.targetMiB * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false).build()
        val client = publicHttp.newBuilder().callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(14, TimeUnit.SECONDS).build()
        val factory = OkHttpDataSource.Factory(client).setUserAgent("MoonTV/1.0 (Android TV)")
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        sourceFactory = DefaultMediaSourceFactory(factory)
        val exo = ExoPlayer.Builder(this, renderers).setLoadControl(load)
            .setMediaSourceFactory(sourceFactory)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true).build()
        player = exo
        surface.player = exo
        danmaku.player = exo
        exo.addListener(this)
        session = TvMediaSession(this, live, { code, repeat, time -> mediaKey(code, repeat, time) }) { ms ->
            if (!live && !modal && exo.isCurrentMediaItemSeekable && total > 0) previewSeek(ms)
        }
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages("zh", "cmn").setPreferredTextLanguage("zh")
            .setMaxVideoSize(if (small) 1920 else 3840, if (small) 1080 else 2160)
            .build()
        exo.setPlaybackSpeed(speed)
        begin(position, resume)
        updateJob = ui.launch {
            while (isActive) {
                tick()
                delay(if (hud.visibility == View.VISIBLE) 350L else 850L)
            }
        }
    }

    private fun begin(start: Long = 0L, autoplay: Boolean = true, reset: Boolean = true) {
        val p = player ?: return
        clearDigits()
        if (modal) dismiss()
        ads?.close()
        ads = null
        danmaku.adSession = null
        if (reset) attempted.clear()
        attempted.add(film.key)
        error = ""
        target = null
        seekJob?.cancel()
        canSave = false
        bypassIntro = false
        bypassOutro = false
        position = start
        skip = if (live) Skip() else Skip.parse(lib.item(Shelf.SKIP, film.key))
        val link = (if (live) channel.url else film.urls.getOrNull(index)).orEmpty()
        top.text = if (live) "${index + 1}    ${channel.name}" else "${film.title}    ${film.label(index)}"
        session?.title(top.text.toString())
        dmStatus = ""
        status.text = if (live) "正在切换频道…" else "正在缓冲   ·   ${film.sourceName}"
        status.visibility = View.VISIBLE
        val uri = link.toHttpUrlOrNull()
        if (uri == null) {
            p.stop()
            fail("无效的播放地址")
            return
        }
        val media = MediaItem.Builder().setUri(link)
        val hls = uri.encodedPath.endsWith(".m3u8", true)
        if (hls) media.setMimeType(MimeTypes.APPLICATION_M3U8)
        if (live) p.setMediaItem(media.build()) else {
            if (hls) {
                val options = adOptions
                val filter = AdPlayback(sourceFactory.createMediaSource(media.build()), p, start <= 0,
                    options, seeking = { target != null }) {
                    note("已跳过疑似广告  " + ((it.endMs - it.startMs + 500) / 1000) + " 秒")
                }
                ads = filter
                val useDefault = start <= 0 && options.enabled && options.start
                p.setMediaSource(filter.source, if (useDefault) C.TIME_UNSET else start.coerceAtLeast(0L))
            } else p.setMediaItem(media.build(), start.coerceAtLeast(0L))
            loadComments()
        }
        p.playWhenReady = autoplay
        p.prepare()
        lastSave = SystemClock.elapsedRealtime()
        if (channelKeysLR && hud.visibility != View.VISIBLE && autoplay) {
            station?.let { label ->
                label.text = "${top.text.toString().take(17)}\n左右换台    ·    下键选台    ·    上键控制栏"
                label.visibility = View.VISIBLE
                stationJob?.cancel()
                stationJob = ui.launch { delay(3200); label.visibility = View.GONE }
            }
        } else showHud()
        publishState()
    }

    private fun skipIntro(length: Long) {
        if (skip.enabled && !bypassIntro && skip.intro * 1000L in 1 until length && pos < skip.intro * 1000L) {
            bypassIntro = true
            player?.seekTo(skip.intro * 1000L)
            note("已跳过片头")
        }
    }

    private fun tick() {
        if (player == null) return
        if (hud.visibility == View.VISIBLE && !modal) redraw()
        if (live || !canSave || player?.isPlaying != true || target != null) return
        val length = total
        if (length <= 0) return
        skipIntro(length)
        ads?.checkPosition()
        if (skip.enabled && !bypassOutro && skip.outro * 1000L in 1 until length &&
            pos >= length - skip.outro * 1000L && film.guide.adjacent(index, 1) != null && settings.getBoolean("next", true)) {
            step(1)
            return
        }
        if (SystemClock.elapsedRealtime() - lastSave >= 12000) save()
    }

    private fun redraw() {
        val p = player ?: return
        playButton.text = when {
            error.isNotEmpty() -> "重试"
            p.playbackState == Player.STATE_ENDED -> "重播"
            p.playWhenReady -> "暂停"
            else -> "播放"
        }
        tech.text = p.videoFormat?.let {
            if (it.height > 0) "${it.width} × ${it.height}   ·   ${it.sampleMimeType?.substringAfter('/')?.uppercase().orEmpty()}" else ""
        }.orEmpty()
        dmButton?.text = if (showDm) "弹幕  开" else "弹幕  关"
        description.text = if (live) "直播    ·    ${channel.group}" else
            listOf(film.sourceName, dmStatus, if (skip.enabled) "已启用跳片头尾" else "").filter(String::isNotBlank).joinToString("     ·     ")
        val length = total
        timer.text = if (live) "●   正在直播" else "${clock(pos / 1000)}    /    ${clock(length / 1000)}"
        played.scaleX = if (live) 1f else if (length == 0L) 0f else (pos.toFloat() / length).coerceIn(0f, 1f)
        buffer.scaleX = if (length <= 0L) 0f else (p.bufferedPosition.toFloat() / length).coerceIn(0f, 1f)
    }

    private fun save() {
        val p = player ?: return
        if (live || !canSave || total < 1000 || p.currentPosition < 1000) return
        lastSave = SystemClock.elapsedRealtime()
        val time = p.currentPosition / 1000
        val current = Triple(film.key, index, time)
        if (current == lastRecord) return
        lastRecord = current
        val data = film.record(index, time, total / 1000)
        lib.put(Shelf.RECENT, film.key, data)
        val following = lib.item(Shelf.FOLLOW, film.key)
        if (following != null && following.optInt("watched_episodes") < index + 1)
            lib.put(Shelf.FOLLOW, film.key, film.record().put("watched_episodes", index + 1))
    }

    private fun showHud() {
        station?.visibility = View.GONE
        val appearing = hud.visibility != View.VISIBLE
        if (appearing) {
            hud.visibility = View.VISIBLE
            hud.alpha = 0f
            hud.animate().alpha(1f).setDuration(130).start()
        }
        // Android can give the first focusable child (the seek bar) focus immediately
        // on VISIBLE, before the first direction or confirmation can be handled.
        if (!modal && (appearing || !hud.hasFocus())) playButton.requestFocus()
        danmaku.controlsVisible = true
        redraw()
        hideJob?.cancel()
        hideJob = ui.launch {
            delay(4400)
            while (modal || target != null) delay(1500)
            if (player?.isPlaying == true && error.isEmpty()) hideHud()
        }
    }

    private fun hideHud() {
        hideJob?.cancel()
        buttonBeforeSeek = null
        hud.visibility = View.GONE
        danmaku.controlsVisible = false
    }

    private fun toggle() {
        val p = player ?: return
        applySeek()
        when {
            error.isNotEmpty() -> begin(position)
            p.playbackState == Player.STATE_ENDED -> begin()
            p.playWhenReady -> p.pause()
            else -> p.play()
        }
        showHud()
    }

    private fun toSeekBar() {
        if (!seekBar.hasFocus()) buttonBeforeSeek = currentFocus?.takeIf { it is TextView }
        seekBar.requestFocus()
    }

    private fun seek(direction: Int, repeat: Int, time: Long) {
        val p = player ?: return
        if (!transportKeys.allow(direction, repeat, time, 170)) return
        if (!p.isCurrentMediaItemSeekable || total <= 0L) {
            if (repeat == 0) note("当前内容暂不能定位")
            return
        }
        val jump = when {
            repeat >= 20 -> maxOf(stepSeconds, 30)
            repeat >= 8 -> maxOf(stepSeconds, 20)
            else -> stepSeconds
        } * 1000L
        previewSeek(pos + direction * jump)
    }

    private fun previewSeek(ms: Long) {
        target = ms.coerceIn(0, (total - 500).coerceAtLeast(0))
        bypassIntro = true
        bypassOutro = true
        showHud()
        toSeekBar()
        seekJob?.cancel()
        seekJob = ui.launch {
            delay(230)
            applySeek()
        }
    }

    private fun applySeek() {
        val ms = target ?: return
        target = null
        ads?.session?.manualSeek(ms)
        player?.seekTo(ms)
        danmaku.invalidate()
        publishState()
    }

    private fun step(delta: Int) {
        if (live) { changeChannel(delta); return }
        val next = film.guide.adjacent(index, delta)
        if (next == null) { note(if (delta < 0) "已经是第一集" else "已经是最后一集"); return }
        save()
        index = next
        begin()
    }

    private fun changeChannel(delta: Int) {
        index = (index + delta + queue.channels.size) % queue.channels.size
        begin()
    }

    private fun clearDigits() {
        digitJob?.cancel()
        digits.text = ""
        digits.visibility = View.GONE
    }

    private fun tune() {
        val number = digits.text.toString().toIntOrNull() ?: 0
        clearDigits()
        if (number !in 1..queue.channels.size) { note("当前分组没有这个频道"); return }
        index = number - 1
        begin()
    }

    private fun enterDigit(number: Int) {
        digitJob?.cancel()
        digits.text = (digits.text.toString() + number).takeLast(4)
        digits.visibility = View.VISIBLE
        digitJob = ui.launch { delay(1200); tune() }
    }

    private fun switchSource(to: Film, automatic: Boolean = false) {
        val time = if (error.isNotEmpty()) position else pos
        val keepPlaying = player?.playWhenReady == true || error.isNotEmpty()
        val matching = to.guide.corresponding(film, index)
        if (matching == null) { note("该片源缺少当前集"); return }
        save()
        film = to
        app.queue = queue.copy(current = to)
        index = matching
        note("已切换到 ${film.sourceName}")
        begin(time, autoplay = keepPlaying, reset = !automatic)
    }

    private fun fail(message: String) {
        position = maxOf(position.takeIf { !canSave } ?: 0, pos)
        error = message
        val alternative = if (live) null else queue.sources.firstOrNull {
            it.key !in attempted && it.guide.corresponding(film, index) != null
        }
        if (alternative != null && attempted.size < 3) {
            switchSource(alternative, true)
            return
        }
        status.text = "$message\n按确定重试，或选择其他${if (live) "频道" else "片源"}"
        status.visibility = View.VISIBLE
        showHud()
        playButton.requestFocus()
    }

    override fun onPlayerError(error: PlaybackException) {
        val msg = when (error.errorCode) {
            in 4000..4999 -> "设备无法解码这个视频"
            in 2000..2999 -> "网络或片源连接失败"
            else -> "播放失败（${error.errorCode}）"
        }
        fail(msg)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        danmaku.invalidate()
        publishState()
        when (playbackState) {
            Player.STATE_IDLE -> Unit
            Player.STATE_BUFFERING -> {
                status.text = "正在缓冲…"
                status.visibility = View.VISIBLE
            }
            Player.STATE_READY -> {
                canSave = true
                status.visibility = View.GONE
                ads?.ready()
                danmaku.adSession = ads?.session
                skipIntro(total)
                if (player?.playWhenReady == true) ads?.checkPosition()
                danmaku.invalidate()
            }
            Player.STATE_ENDED -> {
                if (!live && film.guide.adjacent(index, 1) != null && settings.getBoolean("next", true)) {
                    ui.launch { yield(); if (player?.playbackState == Player.STATE_ENDED) step(1) }
                } else showHud()
            }
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        publishState()
        surface.keepScreenOn = isPlaying || player?.playWhenReady == true
        danmaku.invalidate()
        if (isPlaying && hud.visibility == View.VISIBLE) showHud()
        if (!isPlaying && player?.playWhenReady == false) save()
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        danmaku.invalidate()
        publishState()
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = publishState()
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = publishState()

    private fun publishState() {
        player?.let { session?.publish(it) }
    }

    override fun onPause() {
        if (player != null) {
            resume = player!!.playWhenReady
            applySeek()
            clearDigits()
            player?.pause()
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (resume) player?.play()
    }

    override fun onStop() {
        if (player != null) {
            ads?.close()
            ads = null
            danmaku.adSession = null
            session?.close()
            session = null
            dismiss()
            position = pos
            save()
            updateJob?.cancel()
            stationJob?.cancel()
            seekJob?.cancel()
            hideJob?.cancel()
            danmakuJob?.cancel()
            surface.player = null
            danmaku.player = null
            player?.removeListener(this)
            player?.release()
            player = null
        }
        super.onStop()
    }

    private fun channelMenu() = choose("频道列表", queue.channels.map { it.name }, index) { index = it; begin() }

    private fun episodeMenu() {
        val order = film.guide.order
        choose("选集", order.map(film.guide::label), order.indexOf(index)) {
            save()
            index = order[it]
            begin()
        }
    }

    private fun sourceMenu() {
        sourcePicker(queue.sources, film, index) { switchSource(it) }
    }

    private fun speedMenu() {
        val steps = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        choose("播放速度", steps.map { "${it}×" }, steps.indexOf(speed)) {
            speed = steps[it]
            settings.edit().putFloat("speed", speed).apply()
            player?.setPlaybackSpeed(speed)
            speedButton?.text = "${speed}×"
        }
    }

    private fun aspectMenu() {
        val modes = listOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL)
        choose("画面比例", listOf("原始比例", "裁剪铺满", "拉伸全屏"), modes.indexOf(surface.resizeMode),
            back = if (live) null else ({ moreMenu(4) })) {
            surface.resizeMode = modes[it]
            settings.edit().putInt("fit", modes[it]).apply()
        }
    }

    private fun moreMenu(focus: Int = 0) {
        val next = settings.getBoolean("next", true)
        choose("播放设置", listOf("上一集", "从头播放", "自动连播    ${if (next) "开" else "关"}",
            "智能广告过滤    $adModeLabel", "画面比例", "视频清晰度", "音轨", "内嵌字幕", "播放信息",
            "点播缓冲    ${savedBufferMode.label}"), focusAt = focus) { i ->
            when (i) {
                0 -> step(-1)
                1 -> begin()
                2 -> { settings.edit().putBoolean("next", !next).apply(); moreMenu(i) }
                3 -> adMenu(back = { moreMenu(i) }, changed = {
                    ads?.session?.options = it
                    danmaku.invalidate()
                }, replay = ads?.session?.last?.let { part ->
                    {
                        previewSeek(part.startMs)
                        applySeek()
                        player?.play()
                        Unit
                    }
                })
                4 -> aspectMenu()
                5 -> trackMenu(C.TRACK_TYPE_VIDEO, "视频清晰度", i)
                6 -> trackMenu(C.TRACK_TYPE_AUDIO, "音轨", i)
                7 -> trackMenu(C.TRACK_TYPE_TEXT, "内嵌字幕", i)
                8 -> playbackInfo()
                9 -> bufferMenu(i)
            }
        }
    }

    private fun bufferMenu(row: Int) {
        val modes = BufferMode.entries
        val labels = modes.map { mode ->
            val target = bufferTarget(mode)
            "${mode.label}    预缓冲 ${target.maxSeconds} 秒    ${target.targetMiB} MiB"
        }
        choose("点播缓冲（重新进入播放页生效）", labels, modes.indexOf(savedBufferMode),
            back = { moreMenu(row) }) { index ->
            val mode = modes[index]
            settings.edit().putString("vodBufferMode", mode.name).apply()
            if (mode != activeBufferMode) note("已保存，重新进入播放页后生效")
            moreMenu(row)
        }
    }

    private fun adSummary(): String {
        if (!adOptions.enabled) return "智能广告过滤    已关闭"
        val parts = ads?.session?.breaks.orEmpty()
        if (parts.isEmpty()) return "未识别到高可信广告段"
        val seconds = (parts.sumOf { it.endMs - it.startMs } + 500) / 1000
        return "疑似广告    ${parts.size} 段  ·  $seconds 秒"
    }

    private fun playbackInfo() {
        val p = player ?: return
        val panel = sheet(back = { moreMenu(8) })
        panel.text("播放信息", 39, 51, 474, 55, 32, bold = true)
        val info = panel.text("", 40, 116, 485, 415, 20, WHITE, lines = 12)
        panel.action("关闭", 40, 572, 195) { dismiss(back = true) }.requestFocus()
        ui.launch {
            while (panel.isAttachedToWindow && player === p) {
                val stats = p.videoDecoderCounters
                val format = p.videoFormat
                val dimensions = if (format == null) "等待视频" else "${format.width} × ${format.height}"
                val rate = format?.frameRate?.takeIf { it > 0 }?.let { "    ${it} fps" }.orEmpty()
                info.text = listOf(android.os.Build.MODEL, "${dimensions}$rate",
                    format?.codecs ?: format?.sampleMimeType.orEmpty(),
                    "已渲染    ${stats?.renderedOutputBufferCount ?: 0} 帧",
                    "已丢弃    ${stats?.droppedBufferCount ?: 0} 帧",
                    "缓冲    ${p.totalBufferedDuration / 1000} 秒    当前档位    ${activeBufferMode.label}",
                    "弹幕    ${danmaku.comments.size} 条",
                    adSummary(),
                    if (app.economy) "低内存模式" else "标准内存模式").joinToString("\n")
                delay(1000)
            }
        }
    }

    private fun trackMenu(type: Int, title: String, row: Int) {
        val p = player ?: return
        val tracks = p.currentTracks.groups.filter { it.type == type }.flatMap { group ->
            (0 until group.length).filter(group::isTrackSupported).map { i -> group to i }
        }
        if (tracks.isEmpty()) { note("当前片源没有可选$title"); moreMenu(row); return }
        val labels = tracks.map { (group, i) ->
            val f = group.getTrackFormat(i)
            val info = if (type == C.TRACK_TYPE_VIDEO) "${f.height}p" else f.label ?: f.language ?: "轨道 ${i + 1}"
            "${if (group.isTrackSelected(i)) "正在使用   " else ""}$info    ${f.sampleMimeType?.substringAfter('/').orEmpty()}"
        }
        val off = type == C.TRACK_TYPE_TEXT
        choose(title, listOf(if (off) "关闭字幕" else "自动选择") + labels, back = { moreMenu(row) }) { i ->
            val builder = p.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
                .setTrackTypeDisabled(type, off && i == 0)
            if (i > 0) {
                val (group, idx) = tracks[i - 1]
                builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, idx))
            }
            p.trackSelectionParameters = builder.build()
        }
    }

    private fun skipMenu(focus: Int = 0) {
        val options = listOf("自动跳过    ${if (skip.enabled) "开" else "关"}",
            "片头结束于   ${clock(skip.intro.toLong())}", "片尾时长   ${clock(skip.outro.toLong())}",
            "用当前位置标记片头结束", "用当前位置标记片尾开始", "清除标记")
        fun apply(value: Skip, row: Int) {
            skip = value
            lib.put(Shelf.SKIP, film.key, skip.json())
            bypassIntro = false
            bypassOutro = true
            skipMenu(row)
        }
        choose("片头片尾", options, -1, focusAt = focus) { i ->
            when (i) {
                0 -> apply(skip.copy(enabled = !skip.enabled), i)
                1, 2 -> {
                    val values = listOf(0, 5, 10, 15, 20, 30, 45, 60, 75, 90, 105, 120, 150, 180)
                    val intro = i == 1
                    choose(if (intro) "片头时长" else "片尾时长", values.map { "$it 秒" },
                        values.indexOf(if (intro) skip.intro else skip.outro), back = { skipMenu(i) }) { k ->
                        apply(if (intro) skip.copy(enabled = true, intro = values[k]) else skip.copy(enabled = true, outro = values[k]), i)
                    }
                }
                3 -> apply(skip.copy(enabled = true, intro = (pos / 1000).toInt()), i)
                4 -> if (total > pos) apply(skip.copy(enabled = true, outro = ((total - pos) / 1000).toInt()), i)
                5 -> apply(Skip(), i)
            }
        }
    }

    private suspend fun commentService(): DanmakuApi {
        if (lib.api.discovered.isBlank() && lib.prefs.getString("danmaku", "").isNullOrBlank()) {
            withTimeoutOrNull(3800L) { runCatching { lib.api.discoverDanmaku() } }
        }
        return DanmakuApi(lib.danmakuBase, lib.api)
    }

    private fun loadComments(manual: Track? = null) {
        danmakuJob?.cancel()
        danmaku.comments = emptyList()
        if (!showDm) { dmStatus = "弹幕已关"; return }
        dmStatus = "匹配弹幕中…"
        val selected = selection?.resolve(trackNumber() + 1)
        if (manual == null && selected == null && EpisodeGuide.isSpecial(film.label(index))) {
            dmStatus = "附加内容，可手动匹配弹幕"
            return
        }
        danmakuJob = ui.launch {
            try {
                val api = commentService()
                val comments = if (manual != null) api.load(manual) else
                    api.automatic(film, index, settings.getString("platform", "bilibili1").orEmpty(), selected)
                ensureActive()
                if (comments == null) { dmStatus = "未匹配弹幕，可手动选择"; return@launch }
                danmaku.comments = comments
                dmStatus = if (comments.isEmpty()) "本集暂无弹幕" else "${comments.size} 条弹幕"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { dmStatus = "弹幕不可用，请检查服务或手动匹配" }
            finally { if (isActive) redraw() }
        }
    }

    private fun trackNumber() = Danmaku.episode(film.label(index), index) - 1

    private fun manual(query: String) {
        if (query.isBlank()) return
        danmakuJob?.cancel()
        val at = index
        dmStatus = "搜索弹幕中…"
        danmakuJob = ui.launch {
            try {
                val results = commentService().search(query)
                if (at != index) return@launch
                dmStatus = if (results.isEmpty()) "未找到相关弹幕" else "请选择弹幕来源"
                fun sources(row: Int) {
                    choose("弹幕来源", results.map { "${it.title}   ·   ${it.tracks.size} 集" },
                        back = { danmakuMenu(1) }, focusAt = row) { r ->
                        val series = results[r]
                        choose(series.title, series.tracks.map { it.title.ifBlank { it.id } }, trackNumber(),
                            back = { sources(r) }) { t ->
                            selection = TrackSelection(series, t, trackNumber() + 1)
                            settings.edit().putBoolean("show", true).apply()
                            danmaku.configure()
                            loadComments(series.tracks[t])
                        }
                    }
                }
                sources(0)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { dmStatus = "搜索失败"; note("请检查设置中的弹幕服务地址") }
        }
    }

    private fun danmakuMenu(focus: Int = 0) {
        fun select(row: Int, key: String, title: String, values: List<Int>, labels: List<String>, default: Int) {
            choose(title, labels, values.indexOf(settings.getInt(key, default)), back = { danmakuMenu(row) }) { i ->
                settings.edit().putInt(key, values[i]).apply()
                danmaku.configure()
                danmakuMenu(row)
            }
        }
        val offset = danmaku.offset
        val timeLabel = if (offset == 0) "同步" else if (offset < 0) "提前 ${-offset} 秒" else "延后 $offset 秒"
        choose("弹幕设置", listOf(if (showDm) "关闭弹幕" else "开启弹幕", "手动搜索与匹配", "重新自动匹配",
            "显示区域    ${settings.getInt("area", 50)}%", "字号    ${settings.getInt("size", 24)}",
            "不透明度    ${settings.getInt("opacity", 85)}%", "滚动速度", "时间校准    $timeLabel"), -1, focusAt = focus) { i ->
            when (i) {
                0 -> {
                    settings.edit().putBoolean("show", !showDm).apply()
                    danmaku.configure()
                    loadComments()
                }
                1 -> prompt("搜索弹幕", "片名", film.title, back = { danmakuMenu(i) }) { manual(it) }
                2 -> {
                    selection = null
                    settings.edit().putBoolean("show", true).apply()
                    danmaku.configure()
                    loadComments()
                }
                3 -> select(i, "area", "显示区域", listOf(20, 33, 50, 65, 80),
                    listOf("20%", "33%", "50%", "65%", "80%"), 50)
                4 -> select(i, "size", "弹幕字号", listOf(18, 21, 24, 28, 32, 36),
                    listOf("很小 18", "小 21", "标准 24", "中 28", "大 32", "特大 36"), 24)
                5 -> select(i, "opacity", "不透明度", listOf(30, 45, 60, 75, 85, 100),
                    listOf("30%", "45%", "60%", "75%", "85%", "100%"), 85)
                6 -> select(i, "crossing", "滚动速度", listOf(12000, 9500, 7500, 5500, 4000),
                    listOf("慢", "较慢", "标准", "较快", "快"), 9500)
                7 -> {
                    val times = (-30..30).toList()
                    choose("弹幕时间校准", times.map { if (it > 0) "延后 $it 秒" else if (it < 0) "提前 ${-it} 秒" else "同步" },
                        times.indexOf(offset), back = { danmakuMenu(i) }) { danmaku.offset = times[it]; danmaku.invalidate() }
                }
            }
        }
    }

    override val fullScreenKeys get() = player != null &&
        (hud.visibility != View.VISIBLE || digits.visibility == View.VISIBLE)

    override fun fullScreenConfirm(longPress: Boolean) {
        if (player == null || modal) return
        if (digits.visibility == View.VISIBLE) { tune(); return }
        if (!longPress) { toggle(); return }
        if (!channelKeysLR) showHud()
        if (live) channelMenu() else danmakuMenu()
    }

    override fun afterSheet() {
        if (player != null && hud.visibility == View.VISIBLE) showHud()
    }

    private fun mediaKey(code: Int, repeat: Int, time: Long): Boolean {
        val p = player ?: return false
        if (modal) when (code) {
            KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_MEDIA_PLAY, KEYCODE_MEDIA_PAUSE, KEYCODE_HEADSETHOOK, KEYCODE_MEDIA_STOP -> Unit
            else -> return false
        }
        when (code) {
            KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_HEADSETHOOK -> if (repeat == 0) toggle()
            KEYCODE_MEDIA_PLAY -> if (repeat == 0) {
                if (error.isNotEmpty() || p.playbackState == Player.STATE_ENDED) toggle() else p.play()
                showHud()
            }
            KEYCODE_MEDIA_PAUSE -> if (repeat == 0) { applySeek(); p.pause(); showHud() }
            KEYCODE_MEDIA_STOP -> if (repeat == 0) { applySeek(); save(); finish() }
            KEYCODE_MEDIA_PREVIOUS, KEYCODE_MEDIA_NEXT -> if (repeat == 0) step(if (code == KEYCODE_MEDIA_NEXT) 1 else -1)
            KEYCODE_MEDIA_REWIND, KEYCODE_MEDIA_FAST_FORWARD -> {
                val dir = if (code == KEYCODE_MEDIA_REWIND) -1 else 1
                if (live) {
                    if (transportKeys.allow(code, repeat, time, 450)) changeChannel(dir)
                } else seek(dir, repeat, time)
            }
            else -> return false
        }
        return true
    }

    override fun onRemoteDown(event: KeyEvent): Boolean {
        if (player == null) return false
        val code = event.keyCode
        val repeat = event.repeatCount
        if (mediaKey(code, repeat, event.eventTime)) return true
        if (modal) return false
        val hidden = hud.visibility != View.VISIBLE
        if (live && (code in KEYCODE_0..KEYCODE_9 || code in KEYCODE_NUMPAD_0..KEYCODE_NUMPAD_9)) {
            if (repeat == 0) enterDigit(code - if (code >= KEYCODE_NUMPAD_0) KEYCODE_NUMPAD_0 else KEYCODE_0)
            return true
        }
        when (code) {
            KEYCODE_MENU, in KEYCODE_DPAD_UP..KEYCODE_DPAD_RIGHT, KEYCODE_CHANNEL_UP, KEYCODE_CHANNEL_DOWN,
            KEYCODE_PAGE_UP, KEYCODE_PAGE_DOWN -> Unit
            else -> return false
        }
        clearDigits()
        if (!hidden) showHud()
        when (code) {
            KEYCODE_MENU -> if (repeat == 0) fullScreenConfirm(true)
            KEYCODE_CHANNEL_UP, KEYCODE_CHANNEL_DOWN, KEYCODE_PAGE_UP, KEYCODE_PAGE_DOWN -> {
                val dir = if (code == KEYCODE_CHANNEL_UP || code == KEYCODE_PAGE_DOWN) 1 else -1
                if (live && transportKeys.allow(code, repeat, event.eventTime, 450)) changeChannel(dir)
                else if (!live && repeat == 0) step(dir)
            }
            KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN -> {
                if (channelKeysLR) {
                    if (code == KEYCODE_DPAD_UP) showHud()
                    else if (repeat == 0) channelMenu()
                } else if (live) {
                    if (transportKeys.allow(code, repeat, event.eventTime, 450))
                        changeChannel(if (code == KEYCODE_DPAD_UP) -1 else 1)
                } else {
                    if (hidden) showHud()
                    if (code == KEYCODE_DPAD_UP) toSeekBar()
                    else if (seekBar.hasFocus()) (buttonBeforeSeek ?: playButton).requestFocus()
                }
            }
            KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT -> {
                if (live && hidden) {
                    if (!channelKeysLR) showHud()
                    else if (transportKeys.allow(code, repeat, event.eventTime, 450))
                        changeChannel(if (code == KEYCODE_DPAD_LEFT) -1 else 1)
                    return true
                }
                if (!hidden && !seekBar.hasFocus()) return false
                seek(if (code == KEYCODE_DPAD_RIGHT) 1 else -1, repeat, event.eventTime)
            }
        }
        return true
    }

    override fun navigateBack() {
        if (dismiss(back = true)) return
        if (digits.visibility == View.VISIBLE) { clearDigits(); return }
        applySeek()
        if (hud.visibility == View.VISIBLE && error.isEmpty()) hideHud() else {
            save()
            finish()
        }
    }
}
