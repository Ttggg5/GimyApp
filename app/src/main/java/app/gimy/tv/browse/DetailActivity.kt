package app.gimy.tv.browse

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import app.gimy.tv.AppUa
import app.gimy.tv.R
import app.gimy.tv.download.Downloads
import app.gimy.tv.ui.OptionSheet
import androidx.media3.exoplayer.offline.Download
import app.gimy.tv.player.GmtvClient
import app.gimy.tv.player.PlaybackStore
import app.gimy.tv.player.PlayerActivity
import app.gimy.tv.player.WatchPage
import java.util.concurrent.Executors

/**
 * Native show page: poster, info, synopsis, "play / continue" and the episode
 * list. The data comes from an episode page (/watch/<code>), which on gmtv.app
 * is also the show's info page.
 *
 * Results for the caller: [RESULT_WEB_PAGE] (show [EXTRA_URL] in the web view)
 * or [RESULT_WEB_PLAYBACK] (play [EXTRA_URL] with the site's own player).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DetailActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "url"
        const val RESULT_WEB_PAGE = RESULT_FIRST_USER
        const val RESULT_WEB_PLAYBACK = RESULT_FIRST_USER + 1

        fun intent(context: Context, url: String): Intent =
            Intent(context, DetailActivity::class.java).putExtra(EXTRA_URL, url)
    }

    private lateinit var content: View
    private lateinit var scroll: NestedScrollView
    private lateinit var stateView: View
    private lateinit var progress: View
    private lateinit var stateText: TextView
    private lateinit var stateButtons: View

    private lateinit var store: PlaybackStore
    private lateinit var client: GmtvClient
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var url = ""
    private var page: WatchPage? = null
    private lateinit var views: DetailView

    private val playerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val played = result.data?.getStringExtra(PlayerActivity.EXTRA_URL)
            if (result.resultCode == PlayerActivity.RESULT_WEB_PLAYBACK && played != null) {
                finishWith(RESULT_WEB_PLAYBACK, played)
            } else {
                refreshProgress() // "continue" button and last-watched episode
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_detail)
        store = PlaybackStore(this)
        client = GmtvClient(AppUa.get(this))
        url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isBlank()) {
            finish()
            return
        }

        content = findViewById(R.id.content)
        scroll = findViewById(R.id.scroll)
        stateView = findViewById(R.id.state)
        progress = findViewById(R.id.progress)
        stateText = findViewById(R.id.stateText)
        stateButtons = findViewById(R.id.stateButtons)
        views = DetailView(findViewById(R.id.root), onRelated = { openRelated(it.url) }) { playEpisode(it.url) }

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        views.play.setOnClickListener { playEpisode(playTarget()) }
        views.onFavorite { toggleFavorite() }
        findViewById<View>(R.id.cast).apply {
            visibility = if (app.gimy.tv.GimyApplication.isTv(this@DetailActivity)) View.GONE else View.VISIBLE
            setOnClickListener {
                val target = playTarget()
                app.gimy.tv.cast.CastPicker.show(this@DetailActivity, target, store.position(target))
            }
        }
        findViewById<View>(R.id.download).apply {
            visibility = if (app.gimy.tv.GimyApplication.isTv(this@DetailActivity)) View.GONE else View.VISIBLE
            setOnClickListener { chooseDownload() }
        }
        findViewById<Button>(R.id.web).setOnClickListener { finishWith(RESULT_WEB_PAGE, page?.url ?: url) }
        findViewById<View>(R.id.webIcon).setOnClickListener { finishWith(RESULT_WEB_PAGE, page?.url ?: url) }
        findViewById<Button>(R.id.stateWeb).setOnClickListener { finishWith(RESULT_WEB_PAGE, url) }
        findViewById<Button>(R.id.retry).setOnClickListener { load() }
        load()
    }

    override fun onDestroy() {
        io.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun load() {
        content.visibility = View.INVISIBLE
        stateView.visibility = View.VISIBLE
        progress.visibility = View.VISIBLE
        stateButtons.visibility = View.GONE
        stateText.text = "載入中…"
        io.execute {
            val result = runCatching { client.fetchPage(url) }
            main.post {
                if (isFinishing || isDestroyed) return@post
                result.fold(onSuccess = { show(it) }, onFailure = { showError(it.message ?: "載入失敗") })
            }
        }
    }

    private fun showError(message: String) {
        progress.visibility = View.GONE
        stateText.text = "無法載入影片資訊\n$message"
        stateButtons.visibility = View.VISIBLE
        findViewById<View>(R.id.retry).requestFocus()
    }

    private fun show(p: WatchPage) {
        page = p
        stateView.visibility = View.GONE
        content.visibility = View.VISIBLE
        views.bind(p)
        views.bindFavorite(FavoriteStore(this).contains(Favorite.keyOf(p)))
        refreshProgress()
        scroll.scrollTo(0, 0)
        views.play.requestFocus()
    }

    private fun toggleFavorite() {
        val p = page ?: return
        val on = FavoriteStore(this).toggle(p)
        views.bindFavorite(on)
        Toast.makeText(this, if (on) "已加入我的最愛" else "已從我的最愛移除", Toast.LENGTH_SHORT).show()
    }

    /** Updates the play button and the last-watched mark from the history. */
    private fun refreshProgress() {
        val p = page ?: return
        val last = store.lastWatched(p.vodId)?.takeIf { h -> p.episodes.isEmpty() || p.episodes.any { it.url == h.episodeUrl } }
        views.bindProgress(p, last, last?.let { store.position(it.episodeUrl) } ?: 0L)
    }

    /** Continue the last watched episode, else start at the first one. */
    private fun playTarget(): String {
        val p = page ?: return url
        store.lastWatched(p.vodId)?.episodeUrl?.let { last ->
            if (p.episodes.isEmpty() || p.episodes.any { it.url == last }) return last
        }
        return p.episodes.firstOrNull()?.url ?: p.url
    }

    /** Download sheet: all episodes, or one; shows what is downloaded already. */
    private fun chooseDownload() {
        val p = page ?: return
        val eps = p.episodes.ifEmpty { listOf(app.gimy.tv.player.Episode(p.episodeName.ifBlank { "正片" }, url, true)) }
        Downloads.askNotificationPermission(this)
        io.execute {
            val states = eps.associate { it.url to Downloads.get(this, it.url) }
            main.post {
                if (isFinishing || isDestroyed) return@post
                val done = states.values.count { it?.state == Download.STATE_COMPLETED }
                val todo = eps.filter { states[it.url].let { d -> d == null || d.state == Download.STATE_FAILED } }
                val options = ArrayList<OptionSheet.Option>()
                if (eps.size > 1) {
                    options += OptionSheet.Option(
                        "下載全部 ${eps.size} 集", R.drawable.ic_download,
                        detail = if (done > 0) "已下載 $done 集" else null,
                        enabled = todo.isNotEmpty(),
                    ) { startDownload(todo.map { it.url }) }
                }
                eps.forEach { ep ->
                    val d = states[ep.url]
                    val busy = d != null && d.state != Download.STATE_FAILED
                    options += OptionSheet.Option(
                        ep.name.ifBlank { "正片" },
                        if (d?.state == Download.STATE_COMPLETED) R.drawable.ic_download_done else R.drawable.ic_download,
                        detail = d?.let { Downloads.statusText(this, it).substringBefore(" · ") },
                        enabled = !busy,
                    ) { startDownload(listOf(ep.url)) }
                }
                OptionSheet.show(this, "下載（離線觀看）", "${p.title}　·　下載的影片可在「下載」分頁找到", options)
            }
        }
    }

    private fun startDownload(urls: List<String>) {
        if (urls.isEmpty()) return
        if (urls.size > 1) Toast.makeText(this, "正在加入 ${urls.size} 集…", Toast.LENGTH_SHORT).show()
        Downloads.add(this, urls) { msg -> Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }

    /** Another show from "同類推薦"; its "web page / web playback" choice goes back to the home screen. */
    private val relatedLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val target = result.data?.getStringExtra(EXTRA_URL)
            if (target != null && (result.resultCode == RESULT_WEB_PAGE || result.resultCode == RESULT_WEB_PLAYBACK)) {
                finishWith(result.resultCode, target)
            }
        }

    private fun openRelated(showUrl: String) {
        relatedLauncher.launch(intent(this, showUrl))
    }

    private fun playEpisode(episodeUrl: String) {
        playerLauncher.launch(PlayerActivity.intent(this, episodeUrl, AppUa.get(this)))
    }

    private fun finishWith(code: Int, target: String) {
        setResult(code, Intent().putExtra(EXTRA_URL, target))
        finish()
    }
}
