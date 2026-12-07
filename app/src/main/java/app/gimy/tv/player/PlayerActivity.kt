package app.gimy.tv.player

import android.app.AlertDialog
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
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
import androidx.media3.ui.PlayerView
import app.gimy.tv.R
import java.util.concurrent.Executors

/**
 * Native (ExoPlayer) playback of a gmtv.app episode page.
 *
 * Input: the /watch/<code> URL. The page and its lines are fetched with plain
 * HTTP (see [GmtvClient]); the m3u8 is played directly. On failure it switches
 * line automatically (like the site, at most 3 times) and finally offers to
 * play the page in the WebView instead ([RESULT_WEB_PLAYBACK]).
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_USER_AGENT = "user_agent"

        /** The user asked to play [EXTRA_URL] in the web page instead. */
        const val RESULT_WEB_PLAYBACK = RESULT_FIRST_USER

        private const val MAX_AUTO_SWITCH = 3

        fun intent(context: Context, url: String, userAgent: String): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_USER_AGENT, userAgent)
    }

    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var loading: View
    private lateinit var loadingText: TextView
    private lateinit var player: ExoPlayer
    private lateinit var client: GmtvClient
    private lateinit var store: PlaybackStore

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var isTv = false

    private var page: WatchPage? = null
    private var lines: List<Line> = emptyList()
    private var lineIndex = -1
    private var currentUrl = ""
    private var generation = 0          // ignores results of superseded loads
    private var autoSwitches = 0
    private var reResolved = false      // a parse line already re-resolved after an error
    private var centerDown = false
    private var centerLong = false
    private var dialog: AlertDialog? = null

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

        isTv = detectTv()
        val ua = intent.getStringExtra(EXTRA_USER_AGENT).orEmpty()
            .ifBlank { System.getProperty("http.agent").orEmpty() }
            .ifBlank { "Mozilla/5.0" } // some hosts reject requests without a User-Agent
        client = GmtvClient(ua)
        store = PlaybackStore(this)

        playerView = findViewById(R.id.playerView)
        topBar = findViewById(R.id.topBar)
        titleView = findViewById(R.id.title)
        subtitleView = findViewById(R.id.subtitle)
        loading = findViewById(R.id.loading)
        loadingText = findViewById(R.id.loadingText)
        findViewById<ImageButton>(R.id.menuButton).setOnClickListener { showOptions() }

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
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
        playerView.setShowNextButton(false)
        playerView.setShowPreviousButton(false)
        playerView.controllerShowTimeoutMs = 4000
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            topBar.visibility = if (v == View.VISIBLE || page == null) View.VISIBLE else View.GONE
        })

        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) {
            finish()
            return
        }
        load(url)
    }

    override fun onStop() {
        savePosition()
        player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        dialog?.dismiss()
        player.release()
        io.shutdownNow()
        super.onDestroy()
    }

    override fun finish() {
        savePosition()
        if (currentUrl.isNotEmpty()) setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, currentUrl))
        super.finish()
    }

    private fun detectTv(): Boolean {
        val ui = getSystemService(UI_MODE_SERVICE) as? UiModeManager
        if (ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
        return !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    // ---------------------------------------------------------------------
    // Loading
    // ---------------------------------------------------------------------

    /** Loads an episode page (first start, next episode, episode list). */
    private fun load(url: String) {
        savePosition()
        val gen = ++generation
        currentUrl = url
        page = null
        lines = emptyList()
        lineIndex = -1
        autoSwitches = 0
        player.stop()
        showLoading("正在取得影片…")
        io.execute {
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

    private fun onPageLoaded(p: WatchPage, l: List<Line>) {
        page = p
        lines = l
        currentUrl = p.url
        store.recordWatch(p)
        titleView.text = p.displayTitle
        val preferred = store.preferredSid(p.vodId)
        val start = l.indexOfFirst { it.sid == preferred && it.supported }.takeIf { it >= 0 }
            ?: l.indexOfFirst { it.supported }
        if (start < 0) {
            showLoadFailure("這一集沒有 App 支援的線路")
            return
        }
        val resume = store.position(p.url)
        if (resume > 0) toast("從 ${fmt(resume)} 繼續播放")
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

    private fun startStream(p: WatchPage, streamUrl: String, positionMs: Long) {
        val item = MediaItem.Builder()
            .setUri(streamUrl)
            .setMimeType(MimeTypes.APPLICATION_M3U8) // every line is HLS; some segments have no extension
            .setMediaMetadata(MediaMetadata.Builder().setTitle(p.displayTitle).build())
            .build()
        player.setMediaItem(item, positionMs.coerceAtLeast(0))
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
                }
                Player.STATE_ENDED -> onEnded()
                else -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val pos = player.currentPosition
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
            onLineFailed("${error.errorCodeName}", pos)
        }
    }

    /** The current line does not work: try the next one, like the site does. */
    private fun onLineFailed(reason: String, positionMs: Long) {
        val failed = lines.getOrNull(lineIndex)
        val next = (lineIndex + 1 until lines.size).firstOrNull { lines[it].supported }
            ?: (0 until lineIndex).firstOrNull { lines[it].supported }
        if (next != null && autoSwitches < MAX_AUTO_SWITCH) {
            autoSwitches++
            toast("${failed?.name ?: "線路"} 無法播放，改用 ${lines[next].name}")
            playLine(next, positionMs)
            return
        }
        hideLoading()
        showDialog(
            AlertDialog.Builder(this)
                .setTitle("無法播放")
                .setMessage("${failed?.name ?: "這條線路"} 無法播放（$reason）。")
                .setPositiveButton("換線路") { _, _ -> chooseLine() }
                .setNeutralButton("用網頁播放") { _, _ -> webPlayback() }
                .setNegativeButton("離開") { _, _ -> finish() }
                .setCancelable(false)
        )
    }

    private fun showLoadFailure(message: String) {
        hideLoading()
        showDialog(
            AlertDialog.Builder(this)
                .setTitle("無法取得影片")
                .setMessage(message)
                .setPositiveButton("重試") { _, _ -> load(currentUrl) }
                .setNeutralButton("用網頁播放") { _, _ -> webPlayback() }
                .setNegativeButton("離開") { _, _ -> finish() }
                .setCancelable(false)
        )
    }

    private fun onEnded() {
        val p = page ?: return
        store.clearPosition(p.url)
        val next = p.nextUrl
        if (next != null) {
            toast("播放下一集")
            load(next)
        } else {
            toast("已經是最後一集")
            playerView.showController()
        }
    }

    private fun savePosition() {
        val p = page ?: return
        if (!::player.isInitialized || player.playbackState == Player.STATE_IDLE) return
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        store.savePosition(p.url, player.currentPosition, dur)
    }

    private fun webPlayback() {
        savePosition()
        setResult(RESULT_WEB_PLAYBACK, Intent().putExtra(EXTRA_URL, currentUrl))
        currentUrl = "" // keep the result set above
        super.finish()
    }

    // ---------------------------------------------------------------------
    // Menus
    // ---------------------------------------------------------------------

    private fun showOptions() {
        val p = page ?: return
        val items = ArrayList<Pair<String, () -> Unit>>()
        lines.getOrNull(lineIndex)?.let { cur -> items += "換線路（目前：${cur.name}）" to { chooseLine() } }
        if (p.episodes.size > 1) {
            items += "選集（目前：${p.episodeName.ifBlank { "—" }}）" to { chooseEpisode() }
        }
        p.nextUrl?.let { items += "下一集" to { load(it) } }
        p.prevUrl?.let { items += "上一集" to { load(it) } }
        items += "從頭播放" to { player.seekTo(0); player.play() }
        items += "用網頁播放" to { webPlayback() }
        showDialog(
            AlertDialog.Builder(this)
                .setTitle(p.displayTitle)
                .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
        )
    }

    private fun chooseLine() {
        val names = lines.map { if (it.supported) it.name else "${it.name}（不支援）" }.toTypedArray()
        showDialog(
            AlertDialog.Builder(this)
                .setTitle("換線路")
                .setSingleChoiceItems(names, lineIndex) { d, i ->
                    d.dismiss()
                    if (!lines[i].supported) {
                        toast("${lines[i].name} 目前不支援")
                        return@setSingleChoiceItems
                    }
                    store.savePreferredSid(page?.vodId, lines[i].sid)
                    autoSwitches = MAX_AUTO_SWITCH // the user chose: no automatic switching away
                    val pos = player.currentPosition.takeIf { player.playbackState != Player.STATE_IDLE } ?: 0L
                    playLine(i, pos)
                }
        )
    }

    private fun chooseEpisode() {
        val p = page ?: return
        val names = p.episodes.map { it.name }.toTypedArray()
        showDialog(
            AlertDialog.Builder(this)
                .setTitle("選集")
                .setSingleChoiceItems(names, p.episodes.indexOfFirst { it.active }) { d, i ->
                    d.dismiss()
                    if (!p.episodes[i].active) load(p.episodes[i].url)
                }
        )
    }

    private fun showDialog(builder: AlertDialog.Builder) {
        dialog?.dismiss()
        dialog = builder.create().also { it.show() }
    }

    // ---------------------------------------------------------------------
    // Keys (TV remote)
    // ---------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (up && !event.isCanceled) {
                    if (isTv && playerView.isControllerFullyVisible && page != null) playerView.hideController()
                    else finish()
                }
                return true
            }

            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_INFO -> {
                if (up) showOptions()
                return true
            }

            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> {
                if (down && event.repeatCount == 0) {
                    centerDown = true
                    centerLong = false
                    main.postDelayed(centerLongPress, 650)
                } else if (up) {
                    centerDown = false
                    main.removeCallbacks(centerLongPress)
                    if (!centerLong) togglePlay()
                }
                return true
            }

            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (down) seekBy(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1, event.repeatCount)
                return true
            }

            KeyEvent.KEYCODE_DPAD_UP -> {
                if (down && event.repeatCount == 0) showOptions()
                return true
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down && event.repeatCount == 0) playerView.showController()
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
                if (down && event.repeatCount == 0) page?.nextUrl?.let { load(it) } ?: toast("已經是最後一集")
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down && event.repeatCount == 0) page?.prevUrl?.let { load(it) }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun togglePlay() {
        if (page == null) return
        if (player.isPlaying) player.pause() else player.play()
        playerView.showController()
    }

    /** Hold to seek faster: 10 s steps, 30 s after ~1.5 s, 60 s after ~4 s. */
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
        playerView.showController()
    }

    // ---------------------------------------------------------------------
    // UI helpers
    // ---------------------------------------------------------------------

    private fun updateSubtitle() {
        val line = lines.getOrNull(lineIndex) ?: return
        val hint = if (isTv) "　↑ 線路／選集　← → 快退快進　OK 暫停" else ""
        subtitleView.text = "${line.name}／共 ${lines.size} 條$hint"
    }

    private fun showLoading(text: String) {
        loadingText.text = text
        loading.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
    }

    private fun hideLoading() {
        loading.visibility = View.GONE
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format("%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
        else String.format("%02d:%02d", s / 60, s % 60)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
