package app.gimy.tv.browse

import android.annotation.SuppressLint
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
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
import app.gimy.tv.GimyApplication
import app.gimy.tv.MainActivity
import app.gimy.tv.R
import app.gimy.tv.UpdateManager
import app.gimy.tv.cast.CastClient
import app.gimy.tv.cast.CastDevice
import app.gimy.tv.sync.SyncClient
import app.gimy.tv.sync.SyncHost
import app.gimy.tv.player.AdFilter
import app.gimy.tv.ui.OptionSheet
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

    private val playerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val url = result.data?.getStringExtra(app.gimy.tv.player.PlayerActivity.EXTRA_URL) ?: return@registerForActivityResult
            if (result.resultCode == app.gimy.tv.player.PlayerActivity.RESULT_WEB_PLAYBACK) openWeb(url, playback = true)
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

    protected val isTv: Boolean by lazy { GimyApplication.isTv(this) }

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

    override fun openPlayer(url: String) {
        playerLauncher.launch(app.gimy.tv.player.PlayerActivity.intent(this, url, AppUa.get(this)))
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

/**
 * The native home. Phone: app bar (search, menu), content and bottom navigation.
 * TV: a navigation rail on the left that expands while it has focus.
 */
class BrowseActivity : BaseBrowseActivity() {

    companion object {
        private const val PREFS = "gimy"
        const val PREF_NATIVE = "native_player"

        /** Open the downloads tab (from the download notification). */
        const val EXTRA_DOWNLOADS = "open_downloads"
        private const val PREF_HELP = "browse_help_shown"
        private const val WEB_LABEL = "網頁版"
        private const val LIBRARY_LABEL = "我的"

        fun nativeEnabled(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREF_NATIVE, true)

        /** "劇迷 Gimy" with the brand part in the accent colour. */
        fun brandText(context: Context): CharSequence =
            SpannableString("劇迷 Gimy").apply {
                setSpan(ForegroundColorSpan(context.getColor(R.color.accent)), 3, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
    }

    private data class Dest(val label: String, val icon: Int, val make: (() -> Fragment)?, val action: (() -> Unit)? = null)

    private lateinit var nav: LinearLayout
    private val navItems = ArrayList<View>()
    private lateinit var brand: TextView
    private lateinit var updater: UpdateManager
    private lateinit var dests: List<Dest>
    private val handler = Handler(Looper.getMainLooper())
    private var current = -1
    private var home = 0
    private var lastBack = 0L
    private var railExpanded = false
    private var railLayout = false
    private var pendingSelect: Runnable? = null

    private fun phoneDests() = listOf(
        Dest("首頁", R.drawable.ic_home, { HomeFragment() }),
        Dest("分類", R.drawable.ic_category, { GridFragment.of(BrowseParser.allUrl(BrowseParser.CATEGORIES[0].first), categories = true) }),
        Dest("排行", R.drawable.ic_rank, { RankingFragment() }),
        Dest(LIBRARY_LABEL, R.drawable.ic_person, { LibraryFragment.of(null) }),
    )

    private fun tvDests(): List<Dest> {
        val icons = mapOf(2 to R.drawable.ic_tv, 1 to R.drawable.ic_movie, 4 to R.drawable.ic_anime, 29 to R.drawable.ic_variety)
        return listOf(
            Dest("搜尋", R.drawable.ic_search, { SearchFragment.of() }),
            Dest("首頁", R.drawable.ic_home, { HomeFragment() }),
        ) + BrowseParser.CATEGORIES.map { (id, name) ->
            Dest(name, icons[id] ?: R.drawable.ic_category, { GridFragment.of(BrowseParser.allUrl(id)) })
        } + listOf(
            Dest("排行", R.drawable.ic_rank, { RowsFragment.of(BrowseParser.SITE + "/label/top.html") }),
            Dest("最愛", R.drawable.ic_favorite, { FavoritesFragment() }),
            Dest("紀錄", R.drawable.ic_history, { HistoryFragment() }),
            Dest("更多", R.drawable.ic_more_horiz, null) { showOptions() },
            Dest(WEB_LABEL, R.drawable.ic_web, null) { switchToWeb() },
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
        // TV layout (layout-television) has a rail and no app bar. Decide by the
        // layout that was actually loaded, so code and layout always agree.
        railLayout = findViewById<View>(R.id.appBar) == null
        applyInsets(findViewById(R.id.root))
        updater = UpdateManager(this)
        nav = findViewById(R.id.nav)
        brand = findViewById(R.id.brand)
        brand.text = brandText(this)
        dests = if (railLayout) tvDests() else phoneDests()
        home = dests.indexOfFirst { it.label == "首頁" }

        dests.forEachIndexed { i, d ->
            val v = layoutInflater.inflate(if (railLayout) R.layout.item_nav_rail else R.layout.item_nav_bottom, nav, false)
            v.findViewById<ImageView>(R.id.navIcon).setImageResource(d.icon)
            v.findViewById<TextView>(R.id.navLabel).text = d.label
            v.contentDescription = d.label
            if (d.label == WEB_LABEL) {
                // Set apart from the sections above.
                (v.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (20 * resources.displayMetrics.density).toInt()
            }
            v.setOnClickListener {
                if (d.action != null) d.action.invoke() else {
                    select(i)
                    if (railLayout) (currentFragment() as? ListFragment)?.focusContent()
                }
            }
            nav.addView(v)
            navItems += v
        }

        if (railLayout) setupRail() else {
            // Unfolded / tablet: navigation rail on the left; folded: bottom bar.
            app.gimy.tv.ui.Adaptive.onWidth(findViewById(R.id.root)) { w -> setTabletNav(w >= app.gimy.tv.ui.Adaptive.WIDE_DP) }
            findViewById<View>(R.id.refreshButton).setOnClickListener { refreshCurrent() }
            findViewById<View>(R.id.searchButton).setOnClickListener { startActivity(Intent(this, SearchActivity::class.java)) }
            findViewById<View>(R.id.webSwitch).setOnClickListener { switchToWeb() }
            findViewById<View>(R.id.moreButton).setOnClickListener { showOptions() }
        }

        select(savedInstanceState?.getInt("dest") ?: home)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_DOWNLOADS, false)) openDownloads()
        // History, favourites and downloads saved on the old domain.
        if (savedInstanceState == null) app.gimy.tv.SiteMigration.start(this)
        // Downloads that were waiting (e.g. the service could not start in the background).
        if (!railLayout && java.io.File(filesDir, "downloads").exists()) {
            handler.postDelayed({ app.gimy.tv.download.Downloads.startService(this) }, 1500)
        }
        if (railLayout) nav.getChildAt(current)?.requestFocus()

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (isTv && !prefs.getBoolean(PREF_HELP, false)) {
            prefs.edit().putBoolean(PREF_HELP, true).apply()
            handler.postDelayed({ showHelp() }, 800)
        } else if (savedInstanceState == null) {
            handler.postDelayed({ updater.checkAutomatically() }, 4000)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::dests.isInitialized || !intent.getBooleanExtra(EXTRA_DOWNLOADS, false)) return
        openDownloads()
    }

    /** From the download notification: "我的" -> 下載 (phones only). */
    private fun openDownloads() {
        val i = dests.indexOfFirst { it.label == LIBRARY_LABEL }
        if (i < 0) return
        select(i)
        (currentFragment() as? LibraryFragment)?.select(LibraryFragment.Tab.DOWNLOADS)
    }

    override fun onResume() {
        super.onResume()
        if (::updater.isInitialized) updater.onResume()
        if (::dests.isInitialized) {
            // TV: a phone may send favourites / history while this screen is open.
            if (isTv) SyncHost.onChanged = { showSynced() }
            else SyncClient.auto(this) { _, changed -> if (changed) showSynced() }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("dest", current)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun select(index: Int) {
        if (index == current || dests[index].make == null) return
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        fm.findFragmentByTag("dest$current")?.let { tx.hide(it) }
        val existing = fm.findFragmentByTag("dest$index")
        if (existing != null) tx.show(existing) else tx.add(R.id.content, dests[index].make!!.invoke(), "dest$index")
        tx.commitNow()
        current = index
        navItems.forEachIndexed { i, v -> v.isSelected = i == index }
    }

    private fun currentFragment() = supportFragmentManager.findFragmentByTag("dest$current")

    override fun onPause() {
        if (isTv) SyncHost.onChanged = null
        super.onPause()
    }

    /** Favourites / history changed by a sync: update what is on screen. */
    private fun showSynced() {
        if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved) return
        supportFragmentManager.fragments.forEach {
            when (it) {
                is FavoritesFragment, is HistoryFragment -> (it as ListFragment).refresh()
                is HomeFragment -> it.historyChanged()
                is LibraryFragment -> it.refresh()
            }
        }
        app.gimy.tv.SiteMigration.start(this) // entries from a device still on the old domain
    }

    /** Phone: "與電視同步". */
    fun openSync() {
        val tv = SyncClient.savedTv(this) ?: return chooseSyncTv()
        val at = SyncClient.lastSyncAt(this)
        val when_ = if (at > 0) "上次同步：" + java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.TAIWAN).format(java.util.Date(at)) else ""
        OptionSheet.show(
            this, "與電視同步", "已配對「${tv.name}」。打開 App 時會自動同步（電視上的 App 要開著）。\n$when_",
            listOf(
                OptionSheet.Option("立即同步", R.drawable.ic_refresh) {
                    Toast.makeText(this, "同步中…", Toast.LENGTH_SHORT).show()
                    SyncClient.auto(this, force = true) { result, changed ->
                        if (changed) showSynced()
                        if (result == SyncClient.Result.NOT_PAIRED || result == SyncClient.Result.DENIED) pairWith(tv)
                        else syncMessage(result)
                    }
                },
                OptionSheet.Option("換一台電視…", R.drawable.ic_tv) { chooseSyncTv() },
                OptionSheet.Option("停止自動同步", R.drawable.ic_close) {
                    SyncClient.forget(this)
                    Toast.makeText(this, "已停止同步", Toast.LENGTH_SHORT).show()
                },
            ),
        )
    }

    private fun chooseSyncTv() {
        var searching: android.app.Dialog? = null
        val cancel = CastClient.discover(this) { found ->
            searching?.dismiss()
            if (isFinishing) return@discover
            val options = found.map { d -> OptionSheet.Option(d.name, R.drawable.ic_tv, detail = d.host) { pairWith(d) } } +
                OptionSheet.Option("輸入電視的 IP 位址…", R.drawable.ic_text_size) { askSyncAddress() }
            OptionSheet.show(
                this, "選擇要同步的電視",
                if (found.isEmpty()) "找不到電視。請在電視上打開 Gimy TV，並確認和手機連在同一個 Wi-Fi。" else null,
                options,
            )
        }
        searching = OptionSheet.show(this, "與電視同步", "正在尋找同一個 Wi-Fi 上的 Gimy TV…",
            listOf(OptionSheet.Option("取消", R.drawable.ic_close) { cancel() }))
    }

    private fun askSyncAddress() {
        OptionSheet.input(
            this, "電視的 IP 位址", "例如 192.168.1.20（電視：更多 → 在其他裝置播放）",
            imeAction = android.view.inputmethod.EditorInfo.IME_ACTION_GO,
            actions = listOf(
                OptionSheet.InputAction("取消") {},
                OptionSheet.InputAction("連線", R.drawable.ic_tv, primary = true) { text ->
                    val d = CastClient.parseAddress(text)
                    if (d == null) Toast.makeText(this, "位址格式不正確", Toast.LENGTH_SHORT).show() else pairWith(d)
                },
            ),
        )
    }

    private fun pairWith(tv: CastDevice) {
        Toast.makeText(this, "正在連線 ${tv.name}…", Toast.LENGTH_SHORT).show()
        SyncClient.pair(this, tv, waiting = {
            Toast.makeText(this, "請在電視上按「允許」", Toast.LENGTH_LONG).show()
        }) { result, changed ->
            if (changed) showSynced()
            syncMessage(result)
        }
    }

    private fun syncMessage(result: SyncClient.Result) {
        val text = when (result) {
            SyncClient.Result.DONE -> "同步完成"
            SyncClient.Result.DENIED -> "電視拒絕了同步"
            SyncClient.Result.NOT_PAIRED -> "電視上沒有按「允許」，請再試一次"
            SyncClient.Result.OLD_TV -> "請先更新電視上的 Gimy TV"
            SyncClient.Result.UNREACHABLE -> "連不上電視。請確認電視上的 Gimy TV 開著、在同一個 Wi-Fi"
        }
        Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
    }

    /** "重新整理": the section on screen loads again from the site. */
    private fun refreshCurrent() {
        (currentFragment() as? ListFragment)?.refresh()
        (currentFragment() as? LibraryFragment)?.refresh()
    }

    /** Phone layout: the navigation items in a rail on the left ([wide]) or in the bottom bar. */
    private fun setTabletNav(wide: Boolean) {
        val side = findViewById<LinearLayout>(R.id.sideNav) ?: return
        val target = if (wide) side else nav
        if (navItems.isEmpty() || navItems[0].parent === target) return
        val d = resources.displayMetrics.density
        // A short window (phone held sideways) has less room: tighter items so all of them fit.
        val short = resources.configuration.screenHeightDp < 560
        val top = if (short) 8 else 72
        val gap = if (short) 0 else 8
        val height = if (short) ((resources.configuration.screenHeightDp - top) / navItems.size.coerceAtLeast(1)).coerceIn(44, 64) else 64
        side.setPadding(0, (top * d).toInt(), 0, 0)
        navItems.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        navItems.forEach { v ->
            val lp = if (wide) LinearLayout.LayoutParams((72 * d).toInt(), (height * d).toInt()).apply { bottomMargin = (gap * d).toInt() }
            else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            target.addView(v, lp)
        }
        side.visibility = if (wide) View.VISIBLE else View.GONE
        findViewById<View>(R.id.sideDivider).visibility = side.visibility
        nav.visibility = if (wide) View.GONE else View.VISIBLE
        findViewById<View>(R.id.navDivider).visibility = nav.visibility
    }

    private fun inRail(v: View?): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === nav) return true
            p = p.parent as? View
        }
        return false
    }

    /** TV rail: expands while focused, enters at the current item, switches content as focus moves. */
    private fun setupRail() {
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            val nowIn = inRail(new)
            // Rail -> search screen: start in the search box, not on a result.
            if (!nowIn && new != null && inRail(old)) {
                val search = currentFragment() as? SearchFragment
                if (search != null && !search.isInput(new) && search.focusContent()) return@addOnGlobalFocusChangeListener
            }
            if (nowIn && !inRail(old) && old != null) {
                // Coming from the content: land on the current section, not the nearest item.
                val cur = nav.getChildAt(current)
                if (new !== cur) {
                    cur?.requestFocus()
                    return@addOnGlobalFocusChangeListener
                }
            }
            if (nowIn != railExpanded) setRailExpanded(nowIn)
            pendingSelect?.let { handler.removeCallbacks(it) }
            if (nowIn) {
                val i = nav.indexOfChild(new)
                if (i >= 0 && i != current && dests[i].make != null) {
                    pendingSelect = Runnable { if (nav.getChildAt(i)?.isFocused == true) select(i) }
                    handler.postDelayed(pendingSelect!!, 400)
                }
            }
        }
        setRailExpanded(false)
    }

    private fun setRailExpanded(expanded: Boolean) {
        railExpanded = expanded
        nav.layoutParams = nav.layoutParams.apply {
            width = resources.getDimensionPixelSize(if (expanded) R.dimen.rail_expanded else R.dimen.rail_collapsed)
        }
        nav.setBackgroundColor(if (expanded) getColor(R.color.surface) else 0)
        for (i in 0 until nav.childCount) {
            nav.getChildAt(i).findViewById<View>(R.id.navLabel).visibility = if (expanded) View.VISIBLE else View.GONE
        }
    }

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
                if (event.action == KeyEvent.ACTION_UP) openSearch()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun openSearch() {
        if (!railLayout) {
            startActivity(Intent(this, SearchActivity::class.java))
            return
        }
        val i = dests.indexOfFirst { it.label == "搜尋" }
        select(i)
        (currentFragment() as? SearchFragment)?.focusInput(showKeyboard = true)
    }

    /** Back: content -> navigation (TV) -> home -> exit (press twice). */
    private fun onBack() {
        when {
            railLayout && !inRail(currentFocus) -> nav.getChildAt(current)?.requestFocus()
            current != home -> {
                select(home)
                if (railLayout) nav.getChildAt(home)?.requestFocus()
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
        val o = ArrayList<OptionSheet.Option>()
        if (!isTv) o += OptionSheet.Option("外觀", R.drawable.ic_palette, detail = themeName()) { chooseTheme() }
        val adsOn = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(AdFilter.PREF, true)
        o += OptionSheet.Option("過濾影片廣告", R.drawable.ic_block, detail = if (adsOn) "開" else "關") {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(AdFilter.PREF, !adsOn).apply()
            Toast.makeText(this, if (!adsOn) "過濾影片廣告：開（優先選無廣告線路、跳過插入的廣告）" else "過濾影片廣告：關", Toast.LENGTH_SHORT).show()
        }
        val boost = app.gimy.tv.player.VolumeBoost.savedDb(this)
        o += OptionSheet.Option("影片音量增強", R.drawable.ic_volume_up, detail = app.gimy.tv.player.VolumeBoost.label(boost)) { chooseVolumeBoost() }
        if (isTv) {
            val addr = app.gimy.tv.cast.CastServer.localAddresses().firstOrNull()
            val port = (application as GimyApplication).castServer?.port ?: app.gimy.tv.cast.CastServer.DEFAULT_PORT
            o += OptionSheet.Option("在其他裝置播放", R.drawable.ic_cast, detail = addr?.let { "$it:$port" } ?: "未連上網路") {
                OptionSheet.message(
                    this, "從手機投放到這台電視",
                    "1. 手機和這台電視連同一個 Wi-Fi\n2. 手機打開 Gimy TV，在影片頁或播放器按「投放」圖示\n" +
                        "3. 選「${app.gimy.tv.cast.CastServer.deviceName()}」\n\n" +
                        "找不到時可以在手機輸入：${addr ?: "（電視未連上網路）"}" + (if (addr != null && port != app.gimy.tv.cast.CastServer.DEFAULT_PORT) ":$port" else "") +
                        "\n\n電視上的 Gimy TV 要開著（任何畫面都可以）才能接收。",
                )
            }
        }
        if (isTv) o += OptionSheet.Option("重新整理", R.drawable.ic_refresh, detail = dests.getOrNull(current)?.label) { refreshCurrent() }
        if (isTv) {
            val phones = SyncHost.phones(this)
            if (phones.isNotEmpty()) o += OptionSheet.Option("同步的手機", R.drawable.ic_swap, detail = phones.values.joinToString("、")) {
                OptionSheet.show(
                    this, "同步的手機", "這些手機可以同步最愛和觀看紀錄：${phones.values.joinToString("、")}",
                    listOf(
                        OptionSheet.Option("全部取消配對", R.drawable.ic_delete) { SyncHost.forgetAll(this) },
                        OptionSheet.Option("返回", R.drawable.ic_close),
                    ),
                )
            }
        } else {
            o += OptionSheet.Option("與電視同步", R.drawable.ic_swap, detail = SyncClient.savedTv(this)?.name ?: "最愛和觀看紀錄") { openSync() }
        }
        o += OptionSheet.Option("檢查更新", R.drawable.ic_update, detail = "v${updater.currentVersion}") { updater.checkNow() }
        o += OptionSheet.Option("操作說明", R.drawable.ic_help) { showHelp() }
        o += OptionSheet.Option("離開", R.drawable.ic_exit) { finish() }
        OptionSheet.show(this, title = null, options = o)
    }

    private fun chooseVolumeBoost() {
        val vb = app.gimy.tv.player.VolumeBoost
        OptionSheet.showContent(
            this, "影片音量增強", "影片聲音太小時調高（只影響 App 內的播放器）",
            content = { ctx ->
                layoutInflater.cloneInContext(ctx).inflate(R.layout.view_volume_slider, null).also { v ->
                    vb.bindSlider(v, vb.savedDb(this), ctx.getColor(R.color.text_primary)) { db -> vb.save(this, db) }
                }
            },
            focus = { it.findViewById(R.id.volumeSeek) },
        )
    }

    /** The app opens in the web version from now on (the web menu switches back). */
    private fun switchToWeb() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_NATIVE, false).apply()
        Toast.makeText(this, "已切換到網頁版，可從選單切回原生介面", Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private val themes = listOf("system" to "跟隨系統", "light" to "淺色", "dark" to "深色")

    private fun themeName(): String {
        val v = getSharedPreferences(PREFS, MODE_PRIVATE).getString(GimyApplication.PREF_THEME, "system")
        return themes.firstOrNull { it.first == v }?.second ?: "跟隨系統"
    }

    private fun chooseTheme() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val cur = prefs.getString(GimyApplication.PREF_THEME, "system")
        OptionSheet.show(this, "外觀", options = themes.map { (key, name) ->
            OptionSheet.Option(name, selected = key == cur) {
                prefs.edit().putString(GimyApplication.PREF_THEME, key).apply()
                GimyApplication.applyTheme(this) // recreates the screens in the new theme
            }
        })
    }

    private fun showHelp() {
        val text = if (isTv) """
            • 左邊是選單：搜尋、首頁、各分類、排行、紀錄、更多
            • 選單最下方「網頁版」：切換到網頁版介面
            • 方向鍵移動，確認鍵打開影片；返回鍵回到左邊選單
            • 首頁上方會顯示目前選到的影片資訊
            • 分類頁上方的按鈕可以篩選類型、地區、年份、排序
            • 影片頁按「播放」或任一集直接播放，會記住看到哪裡

            播放時
            • 確認鍵：暫停 / 播放；左 / 右：快退 / 快進（按住加速）
            • 上 / 下：顯示控制列（選集、線路、速度…）
            • 長按確認鍵或選單鍵：選項；返回鍵：收起控制列 / 離開
        """.trimIndent() else """
            • 下方：首頁、分類、排行、紀錄
            • 右上角「網頁版」：切換到網頁版介面（網頁版選單可切回）
            • 右上角：搜尋，以及「⋮」選單（外觀、檢查更新）
            • 點海報打開影片介紹，按「播放」或任一集直接播放
            • 分類頁上方的按鈕可以篩選
        """.trimIndent()
        OptionSheet.message(this, "操作說明", text)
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
        findViewById<View>(R.id.back).apply {
            visibility = if (isTv) View.GONE else View.VISIBLE
            setOnClickListener { finish() }
        }
        findViewById<View>(R.id.refresh).setOnClickListener {
            (supportFragmentManager.findFragmentByTag("grid") as? ListFragment)?.refresh()
        }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.content, GridFragment.of(intent.getStringExtra("url")!!), "grid")
                .commitNow()
        }
    }
}

/** Phone search screen (on TV search is a section of the home screen). */
class SearchActivity : BaseBrowseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_listing)
        applyInsets(findViewById(R.id.root))
        findViewById<TextView>(R.id.title).text = "搜尋"
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.refresh).setOnClickListener {
            (supportFragmentManager.findFragmentByTag("search") as? ListFragment)?.refresh()
        }
        if (savedInstanceState == null) {
            val f = SearchFragment.of(intent.getStringExtra("q"))
            supportFragmentManager.beginTransaction().add(R.id.content, f, "search").commitNow()
            f.focusInput(showKeyboard = intent.getStringExtra("q").isNullOrBlank())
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
            "ok:!!document.querySelector('.search-list,.search-summary,.search-title')," +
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
