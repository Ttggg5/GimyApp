package app.gimy.tv.browse

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import app.gimy.tv.AppUa
import app.gimy.tv.MainActivity
import app.gimy.tv.R
import app.gimy.tv.UpdateManager
import org.json.JSONObject
import org.json.JSONTokener

/** Shared by the native screens: opening shows, Cloudflare check, voice input, web fallback. */
abstract class BaseBrowseActivity : AppCompatActivity(), BrowseHost {

    private var verifyDone: ((Boolean) -> Unit)? = null
    private var voiceDone: ((String) -> Unit)? = null

    private val detailLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val url = result.data?.getStringExtra(DetailActivity.EXTRA_URL) ?: return@registerForActivityResult
            when (result.resultCode) {
                DetailActivity.RESULT_WEB_PAGE -> openWeb(url, playback = false)
                DetailActivity.RESULT_WEB_PLAYBACK -> openWeb(url, playback = true)
            }
        }

    private val verifyLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = verifyDone
            verifyDone = null
            cb?.invoke(result.resultCode == RESULT_OK)
        }

    private val voiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            val cb = voiceDone
            voiceDone = null
            if (!text.isNullOrBlank()) cb?.invoke(text)
        }

    protected val isTv: Boolean by lazy {
        val ui = getSystemService(UI_MODE_SERVICE) as? UiModeManager
        ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    /** Edge-to-edge with padding for the system bars. */
    protected fun applyInsets(root: View) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    override fun openCard(card: Card) {
        detailLauncher.launch(DetailActivity.intent(this, card.url))
    }

    override fun openListing(title: String, url: String) {
        startActivity(ListingActivity.intent(this, title, url))
    }

    override fun verify(url: String, done: (Boolean) -> Unit) {
        verifyDone = done
        verifyLauncher.launch(Intent(this, VerifyActivity::class.java).putExtra(VerifyActivity.EXTRA_URL, url))
    }

    override fun voiceAvailable(): Boolean =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(packageManager) != null

    override fun startVoice(done: (String) -> Unit) {
        voiceDone = done
        try {
            voiceLauncher.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "說出想看的影片")
            )
        } catch (e: ActivityNotFoundException) {
            voiceDone = null
            Toast.makeText(this, "此裝置不支援語音輸入", Toast.LENGTH_SHORT).show()
        }
    }

    /** Opens [url] in the web version (optionally playing it with the site's player). */
    fun openWeb(url: String, playback: Boolean) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .setData(Uri.parse(url))
                .putExtra(MainActivity.EXTRA_WEB_PLAYBACK, playback)
        )
    }
}

/** The native home: tabs for home, categories, ranking, search, history. */
class BrowseActivity : BaseBrowseActivity() {

    companion object {
        private const val PREFS = "gimy"
        const val PREF_NATIVE = "native_player"
        private const val PREF_HELP = "browse_help_shown"

        fun nativeEnabled(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_NATIVE, true)
    }

    private data class Tab(val name: String, val make: (() -> Fragment)?, val action: (() -> Unit)? = null)

    private lateinit var tabsView: LinearLayout
    private lateinit var updater: UpdateManager
    private val handler = Handler(Looper.getMainLooper())
    private var current = -1
    private var lastBack = 0L

    private val tabs: List<Tab> by lazy {
        listOf(
            Tab("首頁", { RowsFragment.of(BrowseParser.SITE + "/", withHistory = true) }),
        ) + BrowseParser.CATEGORIES.map { (id, name) -> Tab(name, { GridFragment.of(BrowseParser.allUrl(id)) }) } + listOf(
            Tab("排行", { RowsFragment.of(BrowseParser.SITE + "/label/top.html", withHistory = false) }),
            Tab("搜尋", { SearchFragment() }),
            Tab("紀錄", { HistoryFragment() }),
            Tab("⋯", null) { showOptions() },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!nativeEnabled(this)) {
            // The user prefers the web version.
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_browse)
        applyInsets(findViewById(R.id.root))
        updater = UpdateManager(this)
        tabsView = findViewById(R.id.tabs)

        tabs.forEachIndexed { i, tab ->
            val v = layoutInflater.inflate(R.layout.item_tab, tabsView, false) as TextView
            v.text = tab.name
            v.setOnClickListener { if (tab.action != null) tab.action.invoke() else select(i) }
            tabsView.addView(v)
        }
        select(savedInstanceState?.getInt("tab") ?: 0)
        tabsView.getChildAt(current)?.requestFocus()

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (isTv && !prefs.getBoolean(PREF_HELP, false)) {
            prefs.edit().putBoolean(PREF_HELP, true).apply()
            handler.postDelayed({ showHelp() }, 800)
        } else if (savedInstanceState == null) {
            handler.postDelayed({ updater.checkAutomatically() }, 4000)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::updater.isInitialized) updater.onResume()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", current)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun select(index: Int) {
        if (index == current || tabs[index].make == null) return
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        fm.findFragmentByTag("tab$current")?.let { tx.hide(it) }
        val existing = fm.findFragmentByTag("tab$index")
        if (existing != null) tx.show(existing) else tx.add(R.id.content, tabs[index].make!!.invoke(), "tab$index")
        tx.commitNow()
        current = index
        for (i in 0 until tabsView.childCount) tabsView.getChildAt(i).isSelected = i == index
        (fm.findFragmentByTag("tab$index") as? SearchFragment)?.focusInput()
    }

    private fun currentFragment() = supportFragmentManager.findFragmentByTag("tab$current")

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack()
                return true
            }

            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                if (event.action == KeyEvent.ACTION_UP) showOptions()
                return true
            }

            KeyEvent.KEYCODE_SEARCH -> {
                if (event.action == KeyEvent.ACTION_UP) select(tabs.indexOfFirst { it.name == "搜尋" })
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Back: content -> tab bar -> home tab -> exit (press twice). */
    private fun onBack() {
        val focus = currentFocus
        val inTabs = focus != null && focus.parent === tabsView
        when {
            isTv && !inTabs -> tabsView.getChildAt(current)?.requestFocus()
            current != 0 -> {
                select(0)
                tabsView.getChildAt(0)?.requestFocus()
            }
            else -> {
                val now = SystemClock.uptimeMillis()
                if (now - lastBack < 2000) finish()
                else {
                    lastBack = now
                    Toast.makeText(this, "再按一次返回鍵離開", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showOptions() {
        val items = listOf<Pair<String, () -> Unit>>(
            "🌐  網頁版" to { startActivity(Intent(this, MainActivity::class.java)) },
            "⬆  檢查更新（v${updater.currentVersion}）" to { updater.checkNow() },
            "❓  操作說明" to { showHelp() },
            "↩  改用網頁版介面（不用原生畫面）" to {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_NATIVE, false).apply()
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            },
            "✖  離開" to { finish() },
        )
        AlertDialog.Builder(this)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun showHelp() {
        val text = if (isTv) """
            • 上方是分頁：首頁、各分類、排行、搜尋、紀錄
            • 方向鍵移動，確認鍵打開影片；返回鍵回到上方分頁
            • 分類頁上方的按鈕可以篩選地區、年份、排序
            • 影片介紹頁按「播放」或任一集直接播放，會記住看到哪裡
            • 選單鍵或「⋯」：網頁版、檢查更新、改用網頁版介面

            播放時
            • 左 / 右：快退 / 快進（按住加速），確認鍵：暫停 / 播放
            • 上：換線路、選集；長按確認鍵：選單；返回鍵：離開
        """.trimIndent() else """
            • 上方分頁：首頁、各分類、排行、搜尋、紀錄
            • 點海報打開影片介紹，按「播放」或任一集直接播放
            • 分類頁上方的按鈕可以篩選
            • 「⋯」：網頁版、檢查更新、改用網頁版介面
        """.trimIndent()
        AlertDialog.Builder(this).setTitle("操作說明").setMessage(text).setPositiveButton("知道了", null).show()
    }
}

/** A full listing (a row's "more", a category), with filters and paging. */
class ListingActivity : BaseBrowseActivity() {
    companion object {
        fun intent(context: Context, title: String, url: String): Intent =
            Intent(context, ListingActivity::class.java).putExtra("title", title).putExtra("url", url)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_listing)
        applyInsets(findViewById(R.id.root))
        findViewById<TextView>(R.id.title).text = intent.getStringExtra("title").orEmpty()
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.content, GridFragment.of(intent.getStringExtra("url")!!), "grid")
                .commitNow()
        }
    }
}

/**
 * Shows the Cloudflare check for a search page in a visible WebView. It usually
 * passes by itself in ~10 s; if a "verify you are human" box appears, OK on the
 * remote (or a tap) ticks it. When the results page shows, its HTML is kept for
 * [takeHtml] and the WebView's cf_clearance cookie serves later searches.
 */
class VerifyActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "url"

        @Volatile private var html: String? = null
        @Volatile private var htmlUrl: String? = null

        /** The results page HTML captured for [url], once. */
        fun takeHtml(url: String): String? {
            if (htmlUrl != url) return null
            return html.also {
                html = null
                htmlUrl = null
            }
        }
    }

    private lateinit var webView: WebView
    private lateinit var status: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var url = ""
    private var finished = false
    private var navScript = ""
    private val started = SystemClock.uptimeMillis()

    private val poll = object : Runnable {
        override fun run() {
            check()
            handler.postDelayed(this, 1000)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isBlank()) {
            finish()
            return
        }
        navScript = assets.open("tv_nav.js").bufferedReader().use { it.readText() }
        val d = resources.displayMetrics.density
        status = TextView(this).apply {
            text = "安全驗證中，通常約 10 秒會自動完成…\n若出現「確認您是真人」的方塊，請按確認鍵（或點一下）勾選。"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            setBackgroundColor(0xFF101418.toInt())
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
        }
        webView = WebView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101418.toInt())
            addView(status)
            addView(webView, LinearLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            // Must be exactly the UA of the app's HTTP requests: cf_clearance is bound to it.
            userAgentString = AppUa.get(this@VerifyActivity)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host.orEmpty()
                return request.isForMainFrame && !(host.contains("gmtv") || host.contains("gimy") || host.contains("cloudflare"))
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = Unit

            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(navScript, null)
                handler.postDelayed({ view.evaluateJavascript("window.__gimyNav&&__gimyNav.focusPlayer()", null) }, 800)
                check()
            }
        }
        webView.loadUrl(url)
        handler.postDelayed(poll, 1500)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webView.destroy()
        super.onDestroy()
    }

    /** Done when the page is the search results page (not the challenge). */
    private fun check() {
        if (finished) return
        val js = "(function(){return JSON.stringify({" +
            "ok:!!document.querySelector('.search-list,.search-summary')," +
            "limited:document.title.indexOf('請不要頻繁操作')>=0})})()"
        webView.evaluateJavascript(js) { raw ->
            val o = try {
                JSONObject(JSONTokener(raw).nextValue() as? String ?: return@evaluateJavascript)
            } catch (e: Exception) {
                return@evaluateJavascript
            }
            when {
                o.optBoolean("ok") -> capture()
                o.optBoolean("limited") -> {
                    status.text = "搜尋太頻繁，5 秒後重試…"
                    handler.postDelayed({ webView.loadUrl(url) }, 5500)
                }
                SystemClock.uptimeMillis() - started > 60_000 ->
                    status.text = "驗證比平常久。若畫面上有勾選框，請按確認鍵勾選；或按返回鍵取消。"
            }
        }
    }

    private fun capture() {
        if (finished) return
        finished = true
        webView.evaluateJavascript("document.documentElement.outerHTML") { raw ->
            html = try {
                JSONTokener(raw).nextValue() as? String
            } catch (e: Exception) {
                null
            }
            htmlUrl = url
            CookieManager.getInstance().flush()
            setResult(RESULT_OK)
            finish()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val center = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER
        if (center) {
            if (event.action == KeyEvent.ACTION_UP) clickFocused()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** OK on the remote: tap the "verify you are human" box (found by tv_nav.js). */
    private fun clickFocused() {
        webView.evaluateJavascript(
            "(function(){if(!window.__gimyNav)return null;__gimyNav.focusPlayer();return __gimyNav.click();})()"
        ) { raw ->
            val o = try {
                JSONObject(JSONTokener(raw).nextValue() as? String ?: return@evaluateJavascript)
            } catch (e: Exception) {
                return@evaluateJavascript
            }
            if (o.optString("k") != "tap") return@evaluateJavascript
            val scale = webView.width / o.optDouble("vw", 1.0).coerceAtLeast(1.0)
            val x = (o.optDouble("x") * scale).toFloat()
            val y = (o.optDouble("y") * scale).toFloat()
            val t = SystemClock.uptimeMillis()
            MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
                webView.dispatchTouchEvent(this)
                recycle()
            }
            handler.postDelayed({
                MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                    webView.dispatchTouchEvent(this)
                    recycle()
                }
            }, 60)
        }
    }
}
