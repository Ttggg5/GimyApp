package app.gimy.tv.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.gimy.tv.GimyApplication
import app.gimy.tv.R
import app.gimy.tv.cast.CastPicker
import app.gimy.tv.cast.CastServer
import app.gimy.tv.cast.RemotePlayer
import app.gimy.tv.download.DownloadInfo
import app.gimy.tv.download.Downloads
import androidx.media3.exoplayer.offline.Download
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Native (ExoPlayer) playback of a gmtv.app episode page.
 *
 * Input: the /watch/<code> URL. The page and its lines are fetched with plain
 * HTTP (see [GmtvClient]); the m3u8 is played directly. On failure it switches
 * line automatically (like the site, at most 3 times) and finally offers to
 * play the page in the WebView instead ([RESULT_WEB_PLAYBACK]).
 *
 * UI: own controls (top bar, progress, buttons), a side panel for lines /
 * episodes / speed, a next-episode countdown, and remote / touch gestures.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity(), RemotePlayer {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_USER_AGENT = "user_agent"

        /** Start here (ms) instead of the saved position, e.g. when sent from a phone. */
        const val EXTRA_START_MS = "start_ms"

        /** TV: a phone that streams its downloaded copy (see PhoneStream), tried before the site. */
        const val EXTRA_SOURCE = "phone_source"

        /** The user asked to play [EXTRA_URL] in the web page instead. */
        const val RESULT_WEB_PLAYBACK = RESULT_FIRST_USER

        private const val MAX_AUTO_SWITCH = 3
        private const val HIDE_AFTER_MS = 4_000L
        private const val NEXT_UP_MS = 15_000L
        private val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

        fun intent(context: Context, url: String, userAgent: String): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_USER_AGENT, userAgent)
    }

    // Views
    private lateinit var playerView: PlayerView
    private lateinit var controls: View
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var timeBar: DefaultTimeBar
    private lateinit var positionView: TextView
    private lateinit var durationView: TextView
    // Phone layout: round buttons + captioned actions; TV layout: flat icon + text buttons.
    private lateinit var btnPlay: View
    private lateinit var btnNext: View
    private var btnPrev: View? = null
    private lateinit var btnEpisodes: View
    private lateinit var btnSpeed: View
    private lateinit var seekBubble: TextView
    private lateinit var nextUp: View
    private lateinit var nextUpTitle: TextView
    private lateinit var nextUpCount: TextView
    private lateinit var loading: View
    private lateinit var loadingText: TextView
    private lateinit var message: View
    private lateinit var panel: View
    private lateinit var panelTitle: TextView
    private lateinit var panelList: RecyclerView

    private lateinit var player: ExoPlayer
    private lateinit var client: GmtvClient
    private lateinit var store: PlaybackStore

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var isTv = false

    // State
    private var page: WatchPage? = null
    private var lines: List<Line> = emptyList()
    private var lineIndex = -1
    private var currentUrl = ""
    private var generation = 0          // ignores results of superseded loads
    private var autoSwitches = 0
    private var reResolved = false      // a parse line already re-resolved after an error
    private var centerDown = false
    private var centerLong = false
    private var scrubbing = false
    private var nextUpCancelled = false
    private var shownOnce = false
    private var seekDelta = 0L
    private var speed = 1f
    private var startOverrideMs = -1L
    private var offline = false          // playing a downloaded episode (here, or from a phone)
    private var fromPhone = false        // TV: the phone streams its downloaded copy
    private var phoneSource: String? = null
    private var currentStream: String? = null
    private var onlineOnly: String? = null // play this page online even if downloaded
    private var btnDownload: View? = null
    private val volumeBoost = VolumeBoost()
    private val prefs by lazy { getSharedPreferences("gimy", MODE_PRIVATE) }

    /** "過濾影片廣告": prefer lines without ads and cut inserted ad segments. */
    private fun adFilterOn() = prefs.getBoolean(AdFilter.PREF, true)

    private val hideControlsTask = Runnable { hideControls() }
    private val hideBubbleTask = Runnable {
        seekBubble.visibility = View.GONE
        seekDelta = 0
    }
    private val progressTask = object : Runnable {
        override fun run() {
            updateProgress()
            main.postDelayed(this, 500)
        }
    }
    private val savePositionTask = object : Runnable {
        override fun run() {
            savePosition()
            main.postDelayed(this, 10_000)
        }
    }
    private val centerLongPress = Runnable {
        if (centerDown) {
            centerLong = true
            showOptions()
        }
    }

    // ---------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        isTv = GimyApplication.isTv(this)
        val ua = intent.getStringExtra(EXTRA_USER_AGENT).orEmpty()
            .ifBlank { System.getProperty("http.agent").orEmpty() }
            .ifBlank { "Mozilla/5.0" } // some hosts reject requests without a User-Agent
        client = GmtvClient(ua)
        store = PlaybackStore(this)

        bindViews()

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val upstream = AdSkippingDataSource.Factory(http, ::adFilterOn) { n, secs ->
            main.post { showBubble(R.drawable.ic_block, "已跳過 $n 段廣告（約 ${secs.toInt()} 秒）", 2500) }
        }
        // Phones: downloaded episodes (and downloaded parts) come from the download cache.
        val dataSource = if (isTv) upstream else Downloads.playerDataSource(this, upstream)
        volumeBoost.gainDb = VolumeBoost.savedDb(this)
        // Volume boost: our processor in the audio path (before speed change and output).
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioProcessors(arrayOf(volumeBoost))
                    .build()
        }
        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.setAudioAttributes(
            androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        player.addListener(playerListener)
        playerView.player = player
        playerView.keepScreenOn = true

        startOverrideMs = intent.getLongExtra(EXTRA_START_MS, -1L)
        phoneSource = intent.getStringExtra(EXTRA_SOURCE)
        // Phones: send this episode to a TV (TVs receive; they do not send).
        findViewById<View>(R.id.cast).apply {
            visibility = if (isTv) View.GONE else View.VISIBLE
            setOnClickListener { castToDevice() }
        }
        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) {
            finish()
            return
        }
        load(url)
    }

    override fun onStart() {
        super.onStart()
        CastServer.player = this
        main.post(progressTask)
    }

    override fun onStop() {
        if (CastServer.player === this) CastServer.player = null
        savePosition()
        player.pause()
        main.removeCallbacks(progressTask)
        super.onStop()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        player.release()
        io.shutdownNow()
        super.onDestroy()
    }

    override fun finish() {
        savePosition()
        if (currentUrl.isNotEmpty()) setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, currentUrl))
        super.finish()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindViews() {
        playerView = findViewById(R.id.playerView)
        controls = findViewById(R.id.controls)
        titleView = findViewById(R.id.title)
        subtitleView = findViewById(R.id.subtitle)
        timeBar = findViewById(R.id.timeBar)
        positionView = findViewById(R.id.position)
        durationView = findViewById(R.id.duration)
        btnPlay = findViewById(R.id.btnPlay)
        btnNext = findViewById(R.id.btnNext)
        btnEpisodes = findViewById(R.id.btnEpisodes)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnPrev = findViewById(R.id.btnPrev)
        btnDownload = findViewById(R.id.btnDownload)
        seekBubble = findViewById(R.id.seekBubble)
        nextUp = findViewById(R.id.nextUp)
        nextUpTitle = findViewById(R.id.nextUpTitle)
        nextUpCount = findViewById(R.id.nextUpCount)
        loading = findViewById(R.id.loading)
        loadingText = findViewById(R.id.loadingText)
        message = findViewById(R.id.message)
        panel = findViewById(R.id.panel)
        panelTitle = findViewById(R.id.panelTitle)
        panelList = findViewById(R.id.panelList)
        panelList.layoutManager = LinearLayoutManager(this)
        panelList.itemAnimator = null

        // TV uses the button row; the big centre buttons are for touch.

        findViewById<View>(R.id.back).setOnClickListener { finish() }
        btnPlay.setOnClickListener { togglePlay() }
        findViewById<View>(R.id.btnRew).setOnClickListener { seekMs(-10_000) }
        findViewById<View>(R.id.btnFwd).setOnClickListener { seekMs(10_000) }
        btnPrev?.setOnClickListener { playPrevious() }
        btnNext.setOnClickListener { playNext() }
        btnEpisodes.setOnClickListener { chooseEpisode() }
        findViewById<View>(R.id.btnLines).setOnClickListener { chooseLine() }
        btnSpeed.setOnClickListener { chooseSpeed() }
        findViewById<View>(R.id.btnWeb).setOnClickListener { webPlayback() }
        btnDownload?.setOnClickListener { downloadCurrent() }
        findViewById<View>(R.id.btnVolume).setOnClickListener { chooseVolume() }
        updateVolumeLabel()
        findViewById<View>(R.id.nextUpPlay).setOnClickListener { playNext() }
        findViewById<View>(R.id.nextUpCancel).setOnClickListener { cancelNextUp() }

        timeBar.setKeyTimeIncrement(10_000)
        timeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                scrubbing = true
                main.removeCallbacks(hideControlsTask)
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                positionView.text = formatTime(position)
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                scrubbing = false
                if (!canceled) player.seekTo(position)
                scheduleHide()
            }
        })

        // Touch: tap = show / hide controls; double tap on the sides = seek 10 s.
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                when {
                    panel.visibility == View.VISIBLE -> closePanel()
                    controls.visibility == View.VISIBLE -> hideControls()
                    else -> showControls()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = findViewById<View>(R.id.touchLayer).width
                when {
                    e.x < w / 3f -> seekMs(-10_000)
                    e.x > w * 2 / 3f -> seekMs(10_000)
                    else -> togglePlay()
                }
                return true
            }
        })
        findViewById<View>(R.id.touchLayer).setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }
    }

    // ---------------------------------------------------------------------
    // Loading
    // ---------------------------------------------------------------------

    /** Loads an episode page (first start, next episode, episode list). */
    private fun load(requested: String) {
        app.gimy.tv.SiteAliases.load(this)
        val url = app.gimy.tv.SiteAliases.current(requested) // saved before the site moved
        savePosition()
        val gen = ++generation
        currentUrl = url
        page = null
        lines = emptyList()
        lineIndex = -1
        autoSwitches = 0
        nextUpCancelled = false
        nextUp.visibility = View.GONE
        hideMessage()
        closePanel()
        player.stop()
        offline = false
        fromPhone = false
        currentStream = null
        showLoading("正在取得影片…")
        val tryOffline = !isTv && url != onlineOnly
        val source = phoneSource?.takeIf { url != onlineOnly }
        io.execute {
            // TV: the phone that cast this has the episode downloaded: play its copy.
            if (source != null) {
                val remote = runCatching { app.gimy.tv.cast.PhoneStream.lookup(source, url) }.getOrNull()
                if (remote != null) {
                    main.post { if (gen == generation && !isFinishing) playFromPhone(remote) }
                    return@execute
                }
            }
            // Downloaded: play from the device, no network needed.
            val download = if (tryOffline) runCatching { Downloads.completed(this, url) }.getOrNull() else null
            val info = download?.let(Downloads::info)
            if (download != null && info != null) {
                val online = Downloads.isOnline(this)
                val page = info.toWatchPage { u -> online || Downloads.completed(this, u) != null }
                main.post { if (gen == generation && !isFinishing) playOffline(page, download) }
                return@execute
            }
            val result = runCatching { client.load(url) }
            main.post {
                if (gen != generation || isFinishing) return@post
                result.fold(
                    onSuccess = { (p, l) -> onPageLoaded(p, l) },
                    onFailure = { e -> showLoadFailure(e.message ?: e.javaClass.simpleName) },
                )
            }
        }
    }

    /** Title, buttons and history for a newly loaded episode (online or offline). */
    private fun bindPage(p: WatchPage) {
        page = p
        currentUrl = p.url
        store.recordWatch(p)
        titleView.text = p.title
        if (btnPrev != null) {
            // Phone: keep the centred group symmetric; dim what is not available.
            setAvailable(btnNext, p.nextUrl != null)
            setAvailable(btnPrev!!, p.prevUrl != null)
        } else {
            btnNext.visibility = if (p.nextUrl != null) View.VISIBLE else View.GONE
        }
        btnEpisodes.visibility = if (p.episodes.size > 1) View.VISIBLE else View.GONE
        setAvailable(findViewById(R.id.btnLines), !offline)
        setAvailable(findViewById(R.id.btnWeb), !offline)
        updateDownloadButton()
    }

    private fun onPageLoaded(p: WatchPage, l: List<Line>) {
        lines = l
        bindPage(p)
        val preferred = store.preferredSid(p.vodId)
        val start = l.indexOfFirst { it.sid == preferred && it.supported }.takeIf { it >= 0 }
            ?: lineOrder().firstOrNull { l[it].supported }
            ?: -1
        if (start < 0) {
            showLoadFailure("這一集沒有 App 支援的線路")
            return
        }
        val resume = startOverrideMs.takeIf { it >= 0 }?.also { startOverrideMs = -1 } ?: store.position(p.url)
        if (resume > 0) showBubble(R.drawable.ic_play, "從 ${formatTime(resume)} 繼續播放", 2500)
        playLine(start, resume)
    }

    /** Resolves and plays line [index], starting at [positionMs]. */
    private fun playLine(index: Int, positionMs: Long) {
        val line = lines.getOrNull(index) ?: return
        val p = page ?: return
        lineIndex = index
        reResolved = false
        updateSubtitle()
        showLoading("正在連線 ${line.name}…")
        val gen = ++generation
        io.execute {
            val result = runCatching { client.resolve(line) }
            main.post {
                if (gen != generation || isFinishing) return@post
                result.fold(
                    onSuccess = { stream -> startStream(p, stream, positionMs) },
                    onFailure = { e -> onLineFailed(e.message ?: "無法連線", positionMs) },
                )
            }
        }
    }

    /** A downloaded episode: no page or line lookup, the stream comes from the download cache. */
    private fun playOffline(p: WatchPage, download: Download) {
        offline = true
        lines = emptyList()
        lineIndex = -1
        bindPage(p)
        subtitleView.text = listOf(p.episodeName, "離線播放").filter { it.isNotBlank() }.joinToString(" · ")
        val resume = startOverrideMs.takeIf { it >= 0 }?.also { startOverrideMs = -1 } ?: store.position(p.url)
        if (resume > 0) showBubble(R.drawable.ic_play, "從 ${formatTime(resume)} 繼續播放", 2500)
        playItem(download.request.toMediaItem().buildUpon(), p, resume)
    }

    /** TV: the episode comes from the phone's downloads over the local network. */
    private fun playFromPhone(remote: app.gimy.tv.cast.PhoneStream.Remote) {
        offline = true
        fromPhone = true
        lines = emptyList()
        lineIndex = -1
        val p = remote.info.toWatchPage { true } // other episodes: from the phone if it has them, else online
        bindPage(p)
        subtitleView.text = listOf(p.episodeName, "從手機播放").filter { it.isNotBlank() }.joinToString(" · ")
        val resume = startOverrideMs.takeIf { it >= 0 }?.also { startOverrideMs = -1 } ?: store.position(p.url)
        if (resume > 0) showBubble(R.drawable.ic_play, "從 ${formatTime(resume)} 繼續播放", 2500)
        playItem(MediaItem.Builder().setUri(remote.streamUrl).setMimeType(MimeTypes.APPLICATION_M3U8), p, resume)
    }

    private fun startStream(p: WatchPage, streamUrl: String, positionMs: Long) {
        currentStream = streamUrl
        playItem(
            MediaItem.Builder()
                .setUri(streamUrl)
                .setMimeType(MimeTypes.APPLICATION_M3U8), // every line is HLS; some segments have no extension
            p, positionMs,
        )
    }

    private fun playItem(builder: MediaItem.Builder, p: WatchPage, positionMs: Long) {
        val item = builder.setMediaMetadata(MediaMetadata.Builder().setTitle(p.displayTitle).build()).build()
        player.setMediaItem(item, positionMs.coerceAtLeast(0))
        player.setPlaybackSpeed(speed)
        player.prepare()
        player.playWhenReady = true
        main.removeCallbacks(savePositionTask)
        main.postDelayed(savePositionTask, 10_000)
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            when (state) {
                Player.STATE_READY -> {
                    hideLoading()
                    autoSwitches = 0
                    if (!shownOnce) {
                        shownOnce = true
                        showControls()
                    }
                }
                Player.STATE_ENDED -> onEnded()
                else -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = updatePlayButtons()

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updatePlayButtons()

        override fun onPlayerError(error: PlaybackException) {
            val pos = player.currentPosition
            if (fromPhone) {
                hideLoading()
                showMessage(
                    "手機的影片無法播放",
                    "請確認手機和電視連在同一個 Wi‑Fi，手機上的串流沒有停止（${error.errorCodeName}）。",
                    listOf(
                        "重試" to { startOverrideMs = pos; load(currentUrl) },
                        "改用線上播放" to { playOnline(pos) },
                        "離開" to { finish() },
                    ),
                )
                return
            }
            if (offline) {
                hideLoading()
                showMessage(
                    "無法播放已下載的影片",
                    "下載的檔案可能不完整（${error.errorCodeName}）。",
                    listOf("線上播放" to { playOnline(pos) }, "離開" to { finish() }),
                )
                return
            }
            val line = lines.getOrNull(lineIndex) ?: return
            // Signed parse-line URLs can expire: resolve once more before switching.
            if (line.mode != "yt" && !reResolved) {
                reResolved = true
                val p = page ?: return
                val gen = ++generation
                showLoading("重新連線 ${line.name}…")
                io.execute {
                    val r = runCatching { client.resolve(line) }
                    main.post {
                        if (gen != generation || isFinishing) return@post
                        r.fold(
                            onSuccess = { startStream(p, it, pos) },
                            onFailure = { onLineFailed(error.errorCodeName, pos) },
                        )
                    }
                }
                return
            }
            onLineFailed(error.errorCodeName, pos)
        }
    }

    /** The current line does not work: try the next one, like the site does. */
    private fun onLineFailed(reason: String, positionMs: Long) {
        val failed = lines.getOrNull(lineIndex)
        // Next line in preference order (ad-free first when filtering), wrapping around.
        val order = lineOrder()
        val at = order.indexOf(lineIndex)
        val next = (order.drop(at + 1) + order.take(at.coerceAtLeast(0))).firstOrNull { lines[it].supported }
        if (next != null && autoSwitches < MAX_AUTO_SWITCH) {
            autoSwitches++
            showBubble(R.drawable.ic_swap, "${failed?.name ?: "線路"} 無法播放，改用 ${lines[next].name}", 2500)
            playLine(next, positionMs)
            return
        }
        hideLoading()
        showMessage(
            "無法播放",
            "${failed?.name ?: "這條線路"} 無法播放（$reason）。",
            listOf("換線路" to { chooseLine() }, "用網頁播放" to { webPlayback() }, "離開" to { finish() }),
        )
    }

    private fun showLoadFailure(text: String) {
        hideLoading()
        showMessage(
            "無法取得影片",
            text,
            listOf("重試" to { load(currentUrl) }, "用網頁播放" to { webPlayback() }, "離開" to { finish() }),
        )
    }

    private fun onEnded() {
        val p = page ?: return
        store.clearPosition(p.url)
        nextUp.visibility = View.GONE
        if (p.nextUrl != null && !nextUpCancelled) {
            playNext()
        } else {
            showControls()
            if (p.nextUrl == null) showBubble(R.drawable.ic_check, "已經是最後一集", 2500)
        }
    }

    // ---------------------------------------------------------------------
    // Play on another device
    // ---------------------------------------------------------------------

    private fun castToDevice() {
        val url = page?.url ?: currentUrl.ifBlank { return }
        CastPicker.show(this, url, player.currentPosition.coerceAtLeast(0)) {
            player.pause()
            savePosition()
            finish() // the phone becomes the remote
        }
    }

    override fun remoteStatus(): JSONObject {
        val p = page
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        return JSONObject()
            .put("active", true)
            .put("url", p?.url ?: currentUrl)
            .put("title", p?.title.orEmpty())
            .put("episode", p?.episodeName.orEmpty())
            .put("line", lines.getOrNull(lineIndex)?.name.orEmpty())
            .put("position", player.currentPosition)
            .put("duration", dur)
            .put("playing", player.isPlaying)
            .put("loading", loading.visibility == View.VISIBLE)
            .put("hasNext", p?.nextUrl != null)
            .put("hasPrev", p?.prevUrl != null)
    }

    override fun remoteControl(action: String, value: Long) {
        when (action) {
            "toggle" -> togglePlay()
            "play" -> player.play()
            "pause" -> player.pause()
            "seek" -> seekMs(value)
            "seekTo" -> { player.seekTo(value.coerceAtLeast(0)); showControls() }
            "next" -> playNext()
            "prev" -> playPrevious()
            "stop" -> finish()
        }
    }

    override fun remoteLoad(url: String, positionMs: Long, source: String?) {
        startOverrideMs = positionMs
        phoneSource = source
        onlineOnly = null
        showBubble(R.drawable.ic_cast, "收到其他裝置的播放", 2000)
        load(url)
    }

    /** Plays the current episode from the network instead of the download. */
    private fun playOnline(positionMs: Long) {
        onlineOnly = currentUrl
        startOverrideMs = positionMs
        load(currentUrl)
    }

    // ---------------------------------------------------------------------
    // Download (phones)
    // ---------------------------------------------------------------------

    private fun downloadCurrent() {
        val p = page ?: return
        if (offline) {
            showBubble(R.drawable.ic_download_done, "這一集已下載，正在離線播放", 2000)
            return
        }
        Downloads.askNotificationPermission(this)
        io.execute {
            val d = Downloads.get(this, p.url)
            main.post {
                if (isFinishing) return@post
                when {
                    d?.state == Download.STATE_COMPLETED -> showBubble(R.drawable.ic_download_done, "這一集已下載", 2000)
                    d != null && d.state != Download.STATE_FAILED ->
                        showBubble(R.drawable.ic_download, Downloads.statusText(this, d), 2000)
                    else -> {
                        val line = lines.getOrNull(lineIndex)
                        val stream = currentStream
                        if (line != null && stream != null && line.mode == "yt" && player.playbackState != Player.STATE_IDLE) {
                            // The line that is playing works: download it.
                            Downloads.enqueue(this, DownloadInfo.of(p, line.sid, emptyList()), stream)
                            showBubble(R.drawable.ic_download, "已加入下載：${p.episodeName.ifBlank { p.title }}", 2500)
                            main.postDelayed({ updateDownloadButton() }, 500)
                        } else {
                            showBubble(R.drawable.ic_download, "正在加入下載…", 1500)
                            Downloads.add(this, listOf(p.url)) { msg ->
                                if (!isFinishing) {
                                    showBubble(R.drawable.ic_download, msg, 2500)
                                    updateDownloadButton()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** "下載" / "下載中" / "已下載" on the phone's action. */
    private fun updateDownloadButton() {
        val b = btnDownload ?: return
        val url = page?.url ?: return
        io.execute {
            val d = runCatching { Downloads.get(this, url) }.getOrNull()
            main.post {
                if (page?.url != url) return@post
                val (icon, label) = when {
                    offline || d?.state == Download.STATE_COMPLETED -> R.drawable.ic_download_done to "已下載"
                    d != null && d.state != Download.STATE_FAILED -> R.drawable.ic_download to "下載中"
                    else -> R.drawable.ic_download to "下載"
                }
                b.findViewById<android.widget.ImageView>(R.id.downloadIcon)?.setImageResource(icon)
                b.findViewById<TextView>(R.id.downloadLabel)?.text = label
            }
        }
    }

    private fun playNext() {
        val next = page?.nextUrl ?: return
        load(next)
    }

    private fun playPrevious() {
        page?.prevUrl?.let { load(it) }
    }

    private fun savePosition() {
        val p = page ?: return
        if (!::player.isInitialized || player.playbackState == Player.STATE_IDLE) return
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        store.savePosition(p.url, player.currentPosition, dur)
    }

    private fun webPlayback() {
        if (offline) {
            showBubble(R.drawable.ic_download_done, if (fromPhone) "從手機播放中，無法用網頁播放" else "離線播放中，無法用網頁播放", 2000)
            return
        }
        savePosition()
        setResult(RESULT_WEB_PLAYBACK, Intent().putExtra(EXTRA_URL, currentUrl))
        currentUrl = "" // keep the result set above
        super.finish()
    }

    // ---------------------------------------------------------------------
    // Controls
    // ---------------------------------------------------------------------

    private fun controlsVisible() = controls.visibility == View.VISIBLE

    /** Shows the controls; on TV the focus goes to [focus] (play button by default). */
    private fun showControls(focus: View? = null) {
        if (panel.visibility == View.VISIBLE || message.visibility == View.VISIBLE) return
        if (!controlsVisible()) {
            controls.alpha = 0f
            controls.visibility = View.VISIBLE
            controls.animate().alpha(1f).setDuration(150).start()
        }
        updateProgress()
        if (isTv && (currentFocus == null || !isInside(currentFocus, controls))) (focus ?: btnPlay).requestFocus()
        scheduleHide()
    }

    private fun hideControls() {
        main.removeCallbacks(hideControlsTask)
        if (!controlsVisible()) return
        if (isInside(currentFocus, controls)) findViewById<View>(R.id.root).requestFocus()
        controls.animate().alpha(0f).setDuration(150).withEndAction { controls.visibility = View.GONE }.start()
    }

    /** Hide again after a while, unless paused or scrubbing. */
    private fun scheduleHide() {
        main.removeCallbacks(hideControlsTask)
        if (player.isPlaying && !scrubbing) main.postDelayed(hideControlsTask, HIDE_AFTER_MS)
    }

    private fun isInside(v: View?, parent: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === parent) return true
            p = p.parent as? View
        }
        return false
    }

    private fun togglePlay() {
        if (page == null) return
        if (player.isPlaying) player.pause() else player.play()
        if (!controlsVisible()) showControls() else scheduleHide()
    }

    private fun updatePlayButtons() {
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        val icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        when (val b = btnPlay) {
            is android.widget.ImageView -> b.setImageResource(icon)
            is TextView -> {
                b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
                b.text = if (playing) "暫停" else "播放"
            }
        }
        if (playing) scheduleHide() else main.removeCallbacks(hideControlsTask)
    }

    private fun updateProgress() {
        if (!::player.isInitialized) return
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val pos = player.currentPosition
        if (controlsVisible() && !scrubbing) {
            timeBar.setDuration(dur)
            timeBar.setPosition(pos)
            timeBar.setBufferedPosition(player.bufferedPosition)
            positionView.text = formatTime(pos)
            durationView.text = if (dur > 0) formatTime(dur) else "--:--"
        }
        updateNextUp(pos, dur)
    }

    /** "下一集 · N 秒後播放" during the last seconds of an episode. */
    private fun updateNextUp(pos: Long, dur: Long) {
        val p = page
        val left = dur - pos
        val show = p?.nextUrl != null && !nextUpCancelled && dur > 60_000 && left in 1..NEXT_UP_MS &&
            player.isPlaying && panel.visibility != View.VISIBLE
        if (show) {
            val name = p!!.episodes.firstOrNull { it.url == p.nextUrl }?.name ?: "下一集"
            nextUpTitle.text = "下一集：$name"
            nextUpCount.text = "${(left + 999) / 1000} 秒後播放"
            if (nextUp.visibility != View.VISIBLE) nextUp.visibility = View.VISIBLE
        } else if (nextUp.visibility == View.VISIBLE && (left > NEXT_UP_MS || nextUpCancelled)) {
            nextUp.visibility = View.GONE
        }
    }

    private fun setAvailable(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.35f
    }

    private fun cancelNextUp() {
        nextUpCancelled = true
        nextUp.visibility = View.GONE
    }

    private fun updateSubtitle() {
        if (offline) return
        val p = page ?: return
        val line = lines.getOrNull(lineIndex) ?: return
        subtitleView.text = listOf(p.episodeName, "${line.name}（共 ${lines.size} 條）")
            .filter { it.isNotBlank() }.joinToString(" · ")
    }

    // ---------------------------------------------------------------------
    // Seeking
    // ---------------------------------------------------------------------

    /** Remote: hold to seek faster (10 s steps, 30 s after ~1.5 s, 60 s after ~4 s). */
    private fun seekBy(direction: Int, repeat: Int) {
        if (repeat > 0 && repeat % 3 != 0) return
        val step = when {
            repeat > 40 -> 60_000L
            repeat > 15 -> 30_000L
            else -> 10_000L
        }
        seekMs(direction * step)
    }

    private fun seekMs(delta: Long) {
        if (page == null || player.playbackState == Player.STATE_IDLE) return
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        var target = (player.currentPosition + delta).coerceAtLeast(0)
        if (dur != null) target = target.coerceAtMost(dur - 1_000)
        player.seekTo(target)
        // One bubble for a burst of presses: "+30 秒  12:34".
        seekDelta = if (seekBubble.visibility == View.VISIBLE && (seekDelta > 0) == (delta > 0)) seekDelta + delta else delta
        val sign = if (seekDelta > 0) "+" else "−"
        showBubble(
            if (seekDelta > 0) R.drawable.ic_forward else R.drawable.ic_replay,
            "$sign${abs(seekDelta) / 1000} 秒　${formatTime(target)}",
            900,
        )
        if (controlsVisible()) updateProgress()
    }

    private fun showBubble(icon: Int, text: String, ms: Long) {
        seekBubble.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
        seekBubble.text = text
        seekBubble.visibility = View.VISIBLE
        main.removeCallbacks(hideBubbleTask)
        main.postDelayed(hideBubbleTask, ms)
    }

    // ---------------------------------------------------------------------
    // Panel (lines, episodes, speed, options) and message card
    // ---------------------------------------------------------------------

    private data class PanelItem(val label: String, val selected: Boolean = false, val enabled: Boolean = true)

    private fun showPanel(title: String, items: List<PanelItem>, onPick: (Int) -> Unit) {
        hideControls()
        panelList.visibility = View.VISIBLE
        findViewById<android.widget.FrameLayout>(R.id.panelSlider).apply { removeAllViews(); visibility = View.GONE }
        panelTitle.text = title
        panelList.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = items.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.item_panel, parent, false)
            ) {}

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val it = items[position]
                val v = holder.itemView as TextView
                v.text = it.label
                v.isSelected = it.selected
                v.alpha = if (it.enabled) 1f else 0.45f
                v.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (it.selected) R.drawable.ic_check else 0, 0)
                v.setOnClickListener {
                    closePanel()
                    onPick(position)
                }
            }
        }
        panel.visibility = View.VISIBLE
        panel.translationX = panel.width.toFloat().coerceAtLeast(300f)
        panel.animate().translationX(0f).setDuration(180).start()
        val sel = items.indexOfFirst { it.selected }.coerceAtLeast(0)
        panelList.scrollToPosition(sel)
        if (isTv) panelList.post { panelList.findViewHolderForAdapterPosition(sel)?.itemView?.requestFocus() }
    }

    private fun closePanel() {
        if (panel.visibility != View.VISIBLE) return
        panel.visibility = View.GONE
        panelList.visibility = View.VISIBLE
        findViewById<android.widget.FrameLayout>(R.id.panelSlider).apply { removeAllViews(); visibility = View.GONE }
        findViewById<View>(R.id.root).requestFocus()
    }

    private fun showOptions() {
        val p = page ?: return
        val actions = ArrayList<Pair<String, () -> Unit>>()
        lines.getOrNull(lineIndex)?.let { actions += "換線路（目前 ${it.name}）" to { chooseLine() } }
        if (p.episodes.size > 1) actions += "選集（目前 ${p.episodeName.ifBlank { "—" }}）" to { chooseEpisode() }
        p.nextUrl?.let { actions += "下一集" to { playNext() } }
        p.prevUrl?.let { actions += "上一集" to { playPrevious() } }
        actions += "播放速度（${speedLabel(speed)}）" to { chooseSpeed() }
        actions += "音量增強（${VolumeBoost.label(volumeBoost.gainDb)}）" to { chooseVolume() }
        actions += "過濾影片廣告（${if (adFilterOn()) "開" else "關"}）" to { toggleAdFilter() }
        actions += "從頭播放" to { player.seekTo(0); player.play() }
        if (offline) actions += "改用線上播放" to { playOnline(player.currentPosition) }
        else actions += "用網頁播放" to { webPlayback() }
        if (!isTv && !offline) actions += "下載這一集（離線觀看）" to { downloadCurrent() }
        showPanel(p.displayTitle, actions.map { PanelItem(it.first) }) { actions[it].second() }
    }

    private fun chooseLine() {
        if (offline) {
            showBubble(R.drawable.ic_download_done, if (fromPhone) "從手機播放：使用手機下載的線路" else "離線播放中：使用下載的線路", 2000)
            return
        }
        if (lines.isEmpty()) return
        val items = lines.mapIndexed { i, l ->
            val tag = when {
                !l.supported -> "（不支援）"
                AdFilter.rank(l) == 0 -> "（無廣告）"
                AdFilter.rank(l) == 2 -> "（有廣告）"
                else -> ""
            }
            PanelItem(l.name + tag, selected = i == lineIndex, enabled = l.supported)
        }
        showPanel("換線路", items) { i ->
            if (!lines[i].supported || i == lineIndex) return@showPanel
            store.savePreferredSid(page?.vodId, lines[i].sid)
            autoSwitches = MAX_AUTO_SWITCH // the user chose: no automatic switching away
            hideMessage()
            val pos = player.currentPosition.takeIf { player.playbackState != Player.STATE_IDLE } ?: 0L
            playLine(i, pos)
        }
    }

    private fun chooseEpisode() {
        val p = page ?: return
        showPanel("選集", p.episodes.map { PanelItem(it.name, selected = it.active) }) { i ->
            if (!p.episodes[i].active) load(p.episodes[i].url)
        }
    }

    private fun lineOrder(): List<Int> = if (adFilterOn()) AdFilter.order(lines) else lines.indices.toList()

    /** Applies at once: the current line restarts where it was, with or without ads. */
    private fun toggleAdFilter() {
        val on = !adFilterOn()
        prefs.edit().putBoolean(AdFilter.PREF, on).apply()
        showBubble(R.drawable.ic_block, if (on) "過濾影片廣告：開" else "過濾影片廣告：關", 1500)
        if (lineIndex >= 0 && player.playbackState != Player.STATE_IDLE) playLine(lineIndex, player.currentPosition)
    }

    private fun speedLabel(s: Float) = if (s == 1f) "1.0x" else "${s}x"

    private fun chooseSpeed() {
        showPanel("播放速度", SPEEDS.map { PanelItem(if (it == 1f) "正常（1.0x）" else speedLabel(it), selected = it == speed) }) { i ->
            speed = SPEEDS[i]
            player.setPlaybackSpeed(speed)
            (btnSpeed as? TextView ?: findViewById(R.id.speedLabel))?.text = speedLabel(speed)
            showBubble(R.drawable.ic_speed, "播放速度 ${speedLabel(speed)}", 1200)
        }
    }

    /** "音量增強": a slider, off … +15 dB in 1 dB steps; applies while sliding and is remembered. */
    private fun chooseVolume() {
        hideControls()
        panelTitle.text = "音量增強"
        panelList.visibility = View.GONE
        val holder = findViewById<android.widget.FrameLayout>(R.id.panelSlider)
        holder.removeAllViews()
        val slider = LayoutInflater.from(this).inflate(R.layout.view_volume_slider, holder, false)
        holder.addView(slider)
        holder.visibility = View.VISIBLE
        VolumeBoost.bindSlider(slider, volumeBoost.gainDb, 0xFFFFFFFF.toInt()) { db ->
            volumeBoost.gainDb = db
            VolumeBoost.save(this, db)
            updateVolumeLabel()
        }
        panel.visibility = View.VISIBLE
        panel.translationX = panel.width.toFloat().coerceAtLeast(300f)
        panel.animate().translationX(0f).setDuration(180).start()
        slider.findViewById<View>(R.id.volumeSeek).requestFocus()
    }

    private fun updateVolumeLabel() {
        val db = volumeBoost.gainDb
        (findViewById<View>(R.id.btnVolume) as? TextView ?: findViewById(R.id.volumeLabel))?.text =
            if (db == 0) "音量" else "+$db dB"
    }

    private fun showMessage(title: String, text: String, buttons: List<Pair<String, () -> Unit>>) {
        hideControls()
        closePanel()
        findViewById<TextView>(R.id.messageTitle).text = title
        findViewById<TextView>(R.id.messageText).text = text
        val row = findViewById<LinearLayout>(R.id.messageButtons)
        row.removeAllViews()
        buttons.forEach { (label, action) ->
            val b = LayoutInflater.from(this).inflate(R.layout.item_player_chip, row, false) as TextView
            b.text = label
            b.setOnClickListener {
                hideMessage()
                action()
            }
            row.addView(b)
        }
        message.visibility = View.VISIBLE
        row.getChildAt(0)?.requestFocus()
    }

    private fun hideMessage() {
        message.visibility = View.GONE
    }

    private fun showLoading(text: String) {
        loadingText.text = text
        loading.visibility = View.VISIBLE
    }

    private fun hideLoading() {
        loading.visibility = View.GONE
    }

    // ---------------------------------------------------------------------
    // Keys (TV remote)
    // ---------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        val back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE

        // Panel and message card: normal focus navigation; Back closes the panel.
        if (panel.visibility == View.VISIBLE) {
            if (back) {
                if (up) closePanel()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (message.visibility == View.VISIBLE) {
            if (back) {
                if (up) finish()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        when (code) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (up && !event.isCanceled) when {
                    nextUp.visibility == View.VISIBLE && !controlsVisible() -> cancelNextUp()
                    controlsVisible() -> hideControls()
                    else -> finish()
                }
                return true
            }

            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_INFO -> {
                if (up) showOptions()
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                if (down && event.repeatCount == 0) togglePlay()
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (down && event.repeatCount == 0) player.play()
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> {
                if (down && event.repeatCount == 0) player.pause()
                return true
            }

            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down) seekMs(30_000)
                return true
            }

            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (down) seekMs(-30_000)
                return true
            }

            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (down && event.repeatCount == 0) {
                    if (page?.nextUrl != null) playNext() else showBubble(R.drawable.ic_check, "已經是最後一集", 1500)
                }
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down && event.repeatCount == 0) playPrevious()
                return true
            }
        }

        val isCenter = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A
        val isDpad = isCenter || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
            code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
        if (!isDpad) return super.dispatchKeyEvent(event)

        // Controls shown: the remote moves between the buttons and the progress bar.
        if (controlsVisible()) {
            scheduleHide()
            if (down && !isInside(currentFocus, controls)) {
                btnPlay.requestFocus()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        // Controls hidden: OK = pause / play, left / right = seek, up / down = controls.
        if (isCenter) {
            if (down && event.repeatCount == 0) {
                centerDown = true
                centerLong = false
                main.postDelayed(centerLongPress, 650)
            } else if (up) {
                centerDown = false
                main.removeCallbacks(centerLongPress)
                if (!centerLong) {
                    if (nextUp.visibility == View.VISIBLE) playNext() else togglePlay()
                }
            }
            return true
        }
        if (down) when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> seekBy(-1, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_RIGHT -> seekBy(1, event.repeatCount)
            else -> if (event.repeatCount == 0) showControls()
        }
        return true
    }
}

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) String.format("%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
    else String.format("%02d:%02d", s / 60, s % 60)
}
