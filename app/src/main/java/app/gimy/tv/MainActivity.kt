package app.gimy.tv

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.gimy.tv.browse.BrowseActivity
import app.gimy.tv.ui.OptionSheet
import app.gimy.tv.browse.DetailActivity
import app.gimy.tv.player.GmtvParser
import app.gimy.tv.player.PlayerActivity
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLEncoder
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    companion object {
        const val HOME_URL = "https://gmtv.app/"

        /** Intent extra (with a /watch/ URL as data): play it with the site's own player. */
        const val EXTRA_WEB_PLAYBACK = "web_playback"

        /**
         * Used only when the page has no search box we can fill in.
         * Same URL the site's own search form produces
         * (<form action="/search/-------------.html"><input name="wd">).
         */
        const val SEARCH_FALLBACK_URL = "https://gmtv.app/search/-------------.html?wd="

        /** Top-level navigation is only allowed to hosts containing one of these. */
        private val ALLOWED_HOST_KEYWORDS = listOf("gmtv", "gimy")

        /**
         * Extra hosts the main frame may visit (but that are never saved as the
         * last page): the site's only login is "Sign in with Google"
         * (/user/google.html -> accounts.google.com -> /user/googlecb).
         */
        private val AUTH_HOSTS = setOf("accounts.google.com")

        private const val PREF_LAST_URL = "last_url"
        private const val PREF_TEXT_ZOOM = "text_zoom"
        private const val PREF_HELP_SHOWN = "help_shown"
        private const val PREF_NATIVE_PLAYER = "native_player"
        private val TEXT_ZOOMS = intArrayOf(100, 115, 130, 150, 175, 85)
        private const val NO_SCRIPT = "__NOSCRIPT__"
    }

    private lateinit var root: FrameLayout
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var webView: WebView
    private lateinit var cursorView: CursorView
    private lateinit var progressBar: ProgressBar
    private lateinit var fab: ImageButton
    private lateinit var fullscreen: FrameLayout
    private lateinit var osd: View
    private lateinit var osdText: TextView
    private lateinit var osdProgress: ProgressBar
    private lateinit var menuPanel: ScrollView
    private lateinit var menuList: LinearLayout
    private lateinit var prefs: SharedPreferences
    private lateinit var updater: UpdateManager

    private val handler = Handler(Looper.getMainLooper())
    private var navScript = ""
    private var docStartScript = false
    private var isTv = false

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var playerMode = false
    private var cursorMode = false
    private var immersive = false
    private var videoPlaying = false
    private var resumePlayerAfterLoad = false
    private var pendingSearch: String? = null

    private var navBusy = false
    private var navBusySince = 0L
    private var centerDown = false
    private var centerLongPressed = false
    private var lastBackPress = 0L
    private var lastVideoReport = 0L
    private var lastVideoPaused = true
    private var cursorModeButton: View? = null
    private var playerModeButton: View? = null
    private var nativePlayerButton: View? = null
    private var textZoomRow: View? = null

    /** Page shown in the WebView, readable from WebView background threads. */
    @Volatile private var currentPageUrl: String? = null

    /** Episode pages the user chose to play in the web page instead of natively. */
    private val webPlaybackUrls = java.util.Collections.synchronizedSet(HashSet<String>())

    private val hideOsd = Runnable { osd.visibility = View.GONE }
    private val centerLongPress = Runnable {
        if (centerDown) {
            centerLongPressed = true
            openMenu()
        }
    }

    private val playerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val url = result.data?.getStringExtra(PlayerActivity.EXTRA_URL) ?: return@registerForActivityResult
            if (result.resultCode == PlayerActivity.RESULT_WEB_PLAYBACK) {
                // Play this episode with the site's own player, maximised.
                webPlaybackUrls.add(pageKey(url))
                resumePlayerAfterLoad = true
                if (pageKey(webView.url) == pageKey(url)) webView.reload() else webView.loadUrl(url)
            } else if (pageKey(webView.url) != pageKey(url)) {
                // Another episode was chosen in the player: show its page.
                webView.loadUrl(url)
            }
        }

    private val detailLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val url = result.data?.getStringExtra(DetailActivity.EXTRA_URL) ?: return@registerForActivityResult
            when (result.resultCode) {
                DetailActivity.RESULT_WEB_PAGE -> webView.loadUrl(url)
                DetailActivity.RESULT_WEB_PLAYBACK -> {
                    webPlaybackUrls.add(pageKey(url))
                    resumePlayerAfterLoad = true
                    webView.loadUrl(url)
                }
            }
        }

    private val voiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val text = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
            if (!text.isNullOrBlank()) doSearch(text)
        }

    // ---------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("gimy", MODE_PRIVATE)
        isTv = detectTv()
        updater = UpdateManager(this)
        navScript = assets.open("tv_nav.js").bufferedReader().use { it.readText() }

        root = findViewById(R.id.root)
        swipe = findViewById(R.id.swipe)
        webView = findViewById(R.id.webView)
        cursorView = findViewById(R.id.cursor)
        progressBar = findViewById(R.id.progress)
        fab = findViewById(R.id.fab)
        fullscreen = findViewById(R.id.fullscreen)
        osd = findViewById(R.id.osd)
        osdText = findViewById(R.id.osdText)
        osdProgress = findViewById(R.id.osdProgress)
        menuPanel = findViewById(R.id.menuPanel)
        menuList = findViewById(R.id.menuList)

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            if (immersive) {
                v.updatePadding(0, 0, 0, 0)
            } else {
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                v.updatePadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            }
            WindowInsetsCompat.CONSUMED
        }

        swipe.setColorSchemeColors(getColor(R.color.brand))
        swipe.setOnRefreshListener { webView.reload() }
        swipe.isEnabled = !isTv

        fab.visibility = if (isTv) View.GONE else View.VISIBLE
        fab.setOnClickListener { openMenu() }

        buildMenu()
        setupWebView()

        if (savedInstanceState == null) markWebPlayback(intent)
        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            val intentUrl = intent?.dataString
            val last = prefs.getString(PREF_LAST_URL, null)
            webView.loadUrl(
                when {
                    intentUrl != null && isAllowedHost(Uri.parse(intentUrl).host) -> intentUrl
                    last != null && isAllowedHost(Uri.parse(last).host) -> last
                    else -> HOME_URL
                }
            )
        }

        if (isTv && !prefs.getBoolean(PREF_HELP_SHOWN, false)) {
            prefs.edit().putBoolean(PREF_HELP_SHOWN, true).apply()
            handler.postDelayed({ showHelp() }, 1500)
        } else if (savedInstanceState == null) {
            handler.postDelayed({ updater.checkAutomatically() }, 4000)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        markWebPlayback(intent)
        val url = intent.dataString
        if (url != null && isAllowedHost(Uri.parse(url).host)) webView.loadUrl(url)
    }

    override fun onPause() {
        saveLastUrl()
        if (!isChangingConfigurations) videoCmd("pause")
        webView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        if (immersive) applyImmersive(true)
        updater.onResume()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    private fun detectTv(): Boolean {
        val ui = getSystemService(UI_MODE_SERVICE) as? UiModeManager
        if (ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
        return !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    private fun saveLastUrl() {
        val url = webView.url ?: return
        if (isAllowedHost(Uri.parse(url).host)) prefs.edit().putString(PREF_LAST_URL, url).apply()
    }

    // ---------------------------------------------------------------------
    // WebView
    // ---------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        WebView.setWebContentsDebuggingEnabled((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            cacheMode = WebSettings.LOAD_DEFAULT
            textZoom = prefs.getInt(PREF_TEXT_ZOOM, 100)
            // Look like the normal Chrome browser rather than an in-app WebView.
            userAgentString = AppUa.clean(userAgentString)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, navScript, setOf("*"))
            docStartScript = true
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(webView, "GimyBridge", setOf("*")) { _, message, _, _, _ ->
                message.data?.let { data -> runOnUiThread { onBridgeMessage(data) } }
            }
        } else {
            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun postMessage(data: String) {
                    runOnUiThread { onBridgeMessage(data) }
                }
            }, "GimyBridge")
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                val scheme = url.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return true // intent://, market:// ... (ads)
                if (!request.isForMainFrame) return false
                // Opening a show from a list page: use the native show page.
                // (Episode links on a web episode page stay in the web view.)
                if (nativePlayerEnabled() && GmtvParser.isWatchUrl(url.toString()) &&
                    !GmtvParser.isWatchUrl(currentPageUrl)
                ) {
                    detailLauncher.launch(DetailActivity.intent(this@MainActivity, url.toString()))
                    return true
                }
                if (isNavigableHost(url.host)) return false
                toast("已阻擋外部網站：${url.host}")
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                if (AdBlocker.isAd(request.url)) return AdBlocker.emptyResponse()
                // With the native player the site's player iframe is not needed:
                // don't let it load (and preload the video) in the background.
                if (!request.isForMainFrame && request.url.host == "v.attzy.com" &&
                    request.url.path.orEmpty().startsWith("/pe/") && useNativeFor(currentPageUrl)
                ) return AdBlocker.emptyResponse()
                return null
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                currentPageUrl = url
                progressBar.visibility = View.VISIBLE
                if (playerMode) {
                    // The new document has no maximised player yet.
                    playerMode = false
                    if (!resumePlayerAfterLoad) setPlayerChrome(false)
                }
                navBusy = false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progressBar.visibility = View.GONE
                swipe.isRefreshing = false
                if (!docStartScript) view.evaluateJavascript(navScript, null)
                saveLastUrl()
                pendingSearch?.let { q ->
                    pendingSearch = null
                    evalNav("__gimyNav.search(${JSONObject.quote(q)})") { r ->
                        if (r != "true") webView.loadUrl(SEARCH_FALLBACK_URL + URLEncoder.encode(q, "UTF-8"))
                    }
                    return
                }
                if (useNativeFor(url)) evalNav("__gimyNav.nativeButton(true)")
                if (resumePlayerAfterLoad) {
                    resumePlayerAfterLoad = false
                    enterPlayerMode(play = true, retries = 12)
                } else if (isTv) {
                    handler.postDelayed({ evalNav("__gimyNav.focusPlayer()") }, 1200)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progressBar.progress = newProgress
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreen.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER
                    )
                )
                fullscreen.visibility = View.VISIBLE
                fab.visibility = View.GONE
                applyImmersive(true)
                if (!isTv) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                updateKeepScreenOn()
            }

            override fun onHideCustomView() {
                hideCustomView()
            }

            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message,
            ): Boolean {
                // Pop-ups are blocked, but a user-clicked target=_blank link to
                // the site itself is opened in the main view.
                if (!isUserGesture) return false
                val temp = WebView(this@MainActivity)
                var handled = false
                fun take(uri: Uri?) {
                    if (handled || uri == null) return
                    handled = true
                    if (isNavigableHost(uri.host)) webView.loadUrl(uri.toString())
                    else toast("已阻擋彈出視窗")
                    handler.post { temp.destroy() }
                }
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        take(r.url)
                        return true
                    }

                    override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                        v.stopLoading()
                        take(url?.let { Uri.parse(it) })
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = temp
                resultMsg.sendToTarget()
                return true
            }

            override fun getDefaultVideoPoster(): Bitmap =
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

            override fun onPermissionRequest(request: PermissionRequest) {
                request.deny()
            }
        }
    }

    // ---------------------------------------------------------------------
    // Native player
    // ---------------------------------------------------------------------

    private fun nativePlayerEnabled() = prefs.getBoolean(PREF_NATIVE_PLAYER, true)

    private fun nativePlayerLabel() = if (nativePlayerEnabled()) "🎬  原生介面：開" else "🎬  原生介面：關"

    /** Coming from the native screens with "play in the web page". */
    private fun markWebPlayback(intent: Intent?) {
        val url = intent?.dataString ?: return
        if (intent.getBooleanExtra(EXTRA_WEB_PLAYBACK, false) && GmtvParser.isWatchUrl(url)) {
            webPlaybackUrls.add(pageKey(url))
            resumePlayerAfterLoad = true
        }
    }

    private fun pageKey(url: String?): String = url?.substringBefore('#').orEmpty()

    /** Episode page that should be played by the native player (callable from any thread). */
    private fun useNativeFor(url: String?): Boolean =
        nativePlayerEnabled() && GmtvParser.isWatchUrl(url) && pageKey(url) !in webPlaybackUrls

    private fun openNativePlayer(url: String?): Boolean {
        if (url == null || !GmtvParser.isWatchUrl(url)) return false
        if (playerMode) exitPlayerMode()
        videoCmd("pause")
        playerLauncher.launch(PlayerActivity.intent(this, url, webView.settings.userAgentString))
        return true
    }

    /** Plays the current page natively if it is an episode page; false otherwise. */
    private fun openNativeFromPage(): Boolean =
        customView == null && !playerMode && useNativeFor(webView.url) && openNativePlayer(webView.url)

    private fun toggleNativePlayer() {
        val on = !nativePlayerEnabled()
        prefs.edit().putBoolean(PREF_NATIVE_PLAYER, on).apply()
        webPlaybackUrls.clear()
        setMenuDetail(nativePlayerButton, if (on) "開" else "關")
        if (on) {
            // Back to the native home screen.
            startActivity(Intent(this, BrowseActivity::class.java))
            finish()
            return
        }
        toast("改用網頁版介面與網頁播放器")
        if (GmtvParser.isWatchUrl(webView.url)) webView.reload()
    }

    private fun isAllowedHost(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val h = host.lowercase()
        return ALLOWED_HOST_KEYWORDS.any { h.contains(it) }
    }

    private fun isNavigableHost(host: String?): Boolean =
        isAllowedHost(host) || (host != null && host.lowercase() in AUTH_HOSTS)

    /** Runs a __gimyNav expression in the top frame (injecting the script if needed). */
    private fun evalNav(expr: String, cb: ((String?) -> Unit)? = null) {
        val js = "(function(){if(!window.__gimyNav)return '$NO_SCRIPT';return String($expr);})()"
        webView.evaluateJavascript(js) { raw ->
            val r = decode(raw)
            if (r == NO_SCRIPT) {
                webView.evaluateJavascript(navScript, null)
                webView.evaluateJavascript(js) { raw2 -> cb?.invoke(decode(raw2)) }
            } else {
                cb?.invoke(r)
            }
        }
    }

    private fun decode(raw: String?): String? {
        if (raw == null || raw == "null" || raw == "undefined") return null
        return try {
            JSONTokener(raw).nextValue()?.toString()
        } catch (e: Exception) {
            raw
        }
    }

    private fun videoCmd(cmd: String, arg: Double = 0.0) {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript(
            "window.__gimyVideo&&window.__gimyVideo(${JSONObject.quote(cmd)},$arg)",
            null
        )
    }

    private fun onBridgeMessage(data: String) {
        val o = try {
            JSONObject(data)
        } catch (e: Exception) {
            return
        }
        when (o.optString("t")) {
            "video" -> {
                lastVideoReport = SystemClock.uptimeMillis()
                lastVideoPaused = o.optBoolean("paused", true)
                videoPlaying = !lastVideoPaused
                updateKeepScreenOn()
                if (o.optBoolean("osd")) {
                    showOsd(o.optDouble("cur", 0.0), o.optDouble("dur", 0.0), lastVideoPaused)
                }
            }

            "playfail" -> lastVideoPaused = true

            // The page's "play" button (added by tv_nav.js on episode pages).
            "native-play" -> openNativePlayer(webView.url)
        }
    }

    // ---------------------------------------------------------------------
    // Keys
    // ---------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP

        if (menuPanel.visibility == View.VISIBLE) {
            when (code) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_ESCAPE -> {
                    if (up) closeMenu()
                    return true
                }

                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (up) closeMenu()
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }

        when (code) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (up && !event.isCanceled) handleBack()
                return true
            }

            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_INFO -> {
                if (up) openMenu()
                return true
            }

            KeyEvent.KEYCODE_SEARCH -> {
                if (up) showSearch()
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                if (down && event.repeatCount == 0 && !openNativeFromPage()) videoCmd("toggle")
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (down && event.repeatCount == 0 && !openNativeFromPage()) videoCmd("play")
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> {
                if (down && event.repeatCount == 0) videoCmd("pause")
                return true
            }

            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down) videoCmd("seek", 30.0)
                return true
            }

            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (down) videoCmd("seek", -30.0)
                return true
            }

            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (down && event.repeatCount == 0) nextEpisode()
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down && event.repeatCount == 0) webView.goBack()
                return true
            }
        }

        val dir = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            else -> null
        }
        val isCenter = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A
        if (dir == null && !isCenter) return super.dispatchKeyEvent(event)

        if (isCenter) {
            if (down && event.repeatCount == 0) {
                centerDown = true
                centerLongPressed = false
                handler.postDelayed(centerLongPress, 650)
            } else if (up) {
                centerDown = false
                handler.removeCallbacks(centerLongPress)
                if (!centerLongPressed) onCenter()
            }
            return true
        }

        if (!down) return true
        when {
            customView != null || playerMode -> playerKey(dir!!, event.repeatCount)
            cursorMode -> cursorKey(dir!!, event.repeatCount)
            else -> navKey(dir!!)
        }
        return true
    }

    private fun onCenter() {
        when {
            customView != null || playerMode -> videoCmd("toggle")
            cursorMode -> tapAt(cursorView.cx, cursorView.cy)
            else -> evalNav("__gimyNav.click()") { r -> onNavClick(r) }
        }
    }

    private fun onNavClick(r: String?) {
        val o = try {
            JSONObject(r ?: return)
        } catch (e: Exception) {
            return
        }
        val scale = webView.width / o.optDouble("vw", 1.0).coerceAtLeast(1.0)
        val x = (o.optDouble("x") * scale).toFloat()
        val y = (o.optDouble("y") * scale).toFloat()
        when (o.optString("k")) {
            "none" -> navKey("down")
            "input" -> showTextInput(o.optString("v"), o.optString("p"), o.optBoolean("pw"))
            "player" -> if (!openNativeFromPage()) enterPlayerMode(play = true)
            "tap" -> tapAt(x, y)
        }
    }

    private fun navKey(dir: String) {
        val now = SystemClock.uptimeMillis()
        if (navBusy && now - navBusySince < 600) return // drop key repeats while busy
        navBusy = true
        navBusySince = now
        evalNav("__gimyNav.move('$dir')") { r ->
            navBusy = false
            if (r == "edge" && dir == "left") openMenu()
        }
    }

    private fun playerKey(dir: String, repeat: Int) {
        when (dir) {
            "left", "right" -> {
                if (repeat > 0 && repeat % 3 != 0) return
                val step = when {
                    repeat > 30 -> 60.0
                    repeat > 12 -> 30.0
                    else -> 10.0
                }
                videoCmd("seek", if (dir == "left") -step else step)
            }

            else -> if (repeat == 0) videoCmd("status")
        }
    }

    private fun cursorKey(dir: String, repeat: Int) {
        val d = resources.displayMetrics.density
        val step = 9f * d * min(1f + repeat * 0.35f, 7f)
        var x = cursorView.cx
        var y = cursorView.cy
        val w = cursorView.width.toFloat()
        val h = cursorView.height.toFloat()
        val edge = 4f * d
        when (dir) {
            "up" -> if (y <= edge) scrollAt(x, y, 1f, 0f) else y -= step
            "down" -> if (y >= h - edge) scrollAt(x, y, -1f, 0f) else y += step
            "left" -> if (x <= edge) scrollAt(x, y, 0f, 1f) else x -= step
            "right" -> if (x >= w - edge) scrollAt(x, y, 0f, -1f) else x += step
        }
        cursorView.moveTo(x, y)
        hoverAt(cursorView.cx, cursorView.cy)
    }

    // ---------------------------------------------------------------------
    // Synthetic input
    // ---------------------------------------------------------------------

    /** Sends a real (trusted) tap to the page at view coordinates [x], [y]. */
    private fun tapAt(x: Float, y: Float) {
        val target = customView ?: webView
        val downTime = SystemClock.uptimeMillis()
        val ev = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        target.dispatchTouchEvent(ev)
        ev.recycle()
        handler.postDelayed({
            val upEv = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
            upEv.source = InputDevice.SOURCE_TOUCHSCREEN
            target.dispatchTouchEvent(upEv)
            upEv.recycle()
        }, 60)
    }

    private fun mouseEvent(action: Int, x: Float, y: Float, vScroll: Float = 0f, hScroll: Float = 0f): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
            setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
        })
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(
            now, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
    }

    private fun scrollAt(x: Float, y: Float, v: Float, h: Float) {
        val ev = mouseEvent(MotionEvent.ACTION_SCROLL, x, y, v * 2f, h * 2f)
        webView.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    private fun hoverAt(x: Float, y: Float) {
        val ev = mouseEvent(MotionEvent.ACTION_HOVER_MOVE, x, y)
        webView.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    // ---------------------------------------------------------------------
    // Modes
    // ---------------------------------------------------------------------

    private fun handleBack() {
        when {
            customView != null -> hideCustomView()
            playerMode -> exitPlayerMode()
            cursorMode -> setCursorMode(false)
            // An open popup menu on the page (e.g. "換線路") is closed first.
            else -> evalNav("__gimyNav.back()") { r -> if (r != "true") pageBack() }
        }
    }

    private fun pageBack() {
        if (webView.canGoBack()) {
            webView.goBack()
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastBackPress < 2000) finish()
        else {
            lastBackPress = now
            toast("再按一次返回鍵離開")
        }
    }

    private fun hideCustomView() {
        val view = customView ?: return
        customView = null
        fullscreen.removeView(view)
        fullscreen.visibility = View.GONE
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        if (!playerMode) {
            applyImmersive(false)
            if (!isTv) {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                fab.visibility = View.VISIBLE
            }
        }
        updateKeepScreenOn()
    }

    /** Maximises the page's video player to fill the screen. */
    private fun enterPlayerMode(play: Boolean, retries: Int = 0) {
        evalNav("__gimyNav.player(true)") { r ->
            if (r == "true") {
                playerMode = true
                setPlayerChrome(true)
                if (play) startPlayback()
                toast("左右鍵：快退/快進　確認鍵：暫停/播放　返回鍵：離開全螢幕")
            } else if (retries > 0) {
                handler.postDelayed({ enterPlayerMode(play, retries - 1) }, 700)
            } else {
                setPlayerChrome(false)
                toast("這個頁面找不到影片播放器")
            }
        }
    }

    private fun exitPlayerMode() {
        playerMode = false
        evalNav("__gimyNav.player(false)")
        setPlayerChrome(false)
    }

    private fun setPlayerChrome(on: Boolean) {
        setMenuLabel(playerModeButton, if (on) "離開全螢幕" else "全螢幕播放")
        if (customView == null) applyImmersive(on)
        swipe.isEnabled = !on && !isTv
        if (!isTv) {
            fab.visibility = if (on) View.GONE else View.VISIBLE
            requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        updateKeepScreenOn()
    }

    private fun startPlayback() {
        val started = SystemClock.uptimeMillis()
        videoCmd("play")
        handler.postDelayed({
            // No <video> answered, or it refused to start: tap the player
            // (poster / big play button) instead.
            if (playerMode && (lastVideoReport < started || lastVideoPaused)) {
                tapAt(webView.width / 2f, webView.height / 2f)
            }
        }, 1300)
    }

    private fun setCursorMode(on: Boolean) {
        cursorMode = on
        cursorView.visibility = if (on) View.VISIBLE else View.GONE
        setMenuDetail(cursorModeButton, if (on) "開" else "關")
        if (on) {
            cursorView.post {
                cursorView.centerIfUnset()
                hoverAt(cursorView.cx, cursorView.cy)
            }
            toast("游標模式：方向鍵移動、確認鍵點擊、返回鍵離開")
        }
    }

    private fun applyImmersive(on: Boolean) {
        immersive = on
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (on) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (on)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun updateKeepScreenOn() {
        if (playerMode || customView != null || videoPlaying) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun nextEpisode() {
        val wasPlayer = playerMode || customView != null
        evalNav("__gimyNav.nextEp()") { r ->
            if (r == "true") {
                toast("下一集")
                if (wasPlayer) {
                    resumePlayerAfterLoad = true
                    hideCustomView()
                }
            } else {
                toast("找不到下一集")
            }
        }
    }

    private fun showOsd(cur: Double, dur: Double, paused: Boolean) {
        val icon = if (paused) "⏸" else "▶"
        osdText.text = if (dur > 0) "$icon  ${fmt(cur)} / ${fmt(dur)}" else "$icon  ${fmt(cur)}"
        osdProgress.visibility = if (dur > 0) View.VISIBLE else View.GONE
        if (dur > 0) osdProgress.progress = (cur / dur * 1000).toInt()
        osd.visibility = View.VISIBLE
        osd.bringToFront()
        handler.removeCallbacks(hideOsd)
        handler.postDelayed(hideOsd, if (paused) 4000 else 2500)
    }

    private fun fmt(sec: Double): String {
        val s = sec.toLong().coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val ss = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, ss) else String.format("%02d:%02d", m, ss)
    }

    // ---------------------------------------------------------------------
    // Menu
    // ---------------------------------------------------------------------

    /** Rows of the menu use the app's option style, always dark here. */
    private val menuContext by lazy {
        androidx.appcompat.view.ContextThemeWrapper(this, R.style.SheetDialog).apply {
            applyOverrideConfiguration(android.content.res.Configuration().apply {
                uiMode = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
            })
        }
    }

    private fun buildMenu() {
        findViewById<TextView>(R.id.menuBrand).text = BrowseActivity.brandText(this)
        val inflater = LayoutInflater.from(menuContext)
        fun item(icon: Int, label: String, detail: String? = null, action: () -> Unit): View {
            val row = inflater.inflate(R.layout.item_sheet_option, menuList, false)
            row.findViewById<ImageView>(R.id.optionIcon).setImageResource(icon)
            row.findViewById<TextView>(R.id.optionLabel).text = label
            setMenuDetail(row, detail)
            row.setOnClickListener {
                closeMenu()
                action()
            }
            menuList.addView(row)
            return row
        }
        fun divider() {
            val d = View(this)
            d.setBackgroundColor(0x1FFFFFFF)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1 * resources.displayMetrics.density).toInt().coerceAtLeast(1))
            lp.setMargins((14 * resources.displayMetrics.density).toInt(), (6 * resources.displayMetrics.density).toInt(),
                (14 * resources.displayMetrics.density).toInt(), (6 * resources.displayMetrics.density).toInt())
            menuList.addView(d, lp)
        }
        // Navigation
        item(R.drawable.ic_home, "首頁") { webView.loadUrl(HOME_URL) }
        item(R.drawable.ic_search, "搜尋") { showSearch() }
        item(R.drawable.ic_back, "上一頁") { if (webView.canGoBack()) webView.goBack() }
        item(R.drawable.ic_arrow_forward, "下一頁") { if (webView.canGoForward()) webView.goForward() }
        item(R.drawable.ic_refresh, "重新整理") { webView.reload() }
        divider()
        // Playback
        playerModeButton = item(R.drawable.ic_fullscreen, "全螢幕播放") {
            if (playerMode) exitPlayerMode() else if (!openNativeFromPage()) enterPlayerMode(play = true)
        }
        item(R.drawable.ic_skip_next, "下一集") { nextEpisode() }
        cursorModeButton = item(R.drawable.ic_mouse, "游標模式", "關") { setCursorMode(!cursorMode) }
        divider()
        // Settings
        nativePlayerButton = item(R.drawable.ic_apps, "原生介面", if (nativePlayerEnabled()) "開" else "關") { toggleNativePlayer() }
        textZoomRow = item(R.drawable.ic_text_size, "字體大小", "${webView.settings.textZoom}%") { cycleTextZoom() }
        item(R.drawable.ic_help, "操作說明") { showHelp() }
        item(R.drawable.ic_update, "檢查更新", "v${updater.currentVersion}") { updater.checkNow() }
        item(R.drawable.ic_exit, "離開") { finish() }
    }

    private fun setMenuDetail(row: View?, detail: String?) {
        row?.findViewById<TextView>(R.id.optionDetail)?.apply {
            text = detail
            visibility = if (detail.isNullOrBlank()) View.GONE else View.VISIBLE
        }
    }

    private fun setMenuLabel(row: View?, label: String) {
        row?.findViewById<TextView>(R.id.optionLabel)?.text = label
    }

    private fun openMenu() {
        if (menuPanel.visibility == View.VISIBLE) return
        menuPanel.visibility = View.VISIBLE
        menuPanel.bringToFront()
        menuPanel.translationX = -menuPanel.width.toFloat().coerceAtLeast(300f)
        menuPanel.animate().translationX(0f).setDuration(160).start()
        (0 until menuList.childCount).map { menuList.getChildAt(it) }.firstOrNull { it.isFocusable }?.requestFocus()
    }

    private fun closeMenu() {
        menuPanel.visibility = View.GONE
        webView.requestFocus()
    }

    private fun cycleTextZoom() {
        val curZoom = webView.settings.textZoom
        val idx = TEXT_ZOOMS.indexOf(curZoom)
        val next = TEXT_ZOOMS[(idx + 1).mod(TEXT_ZOOMS.size)]
        webView.settings.textZoom = next
        prefs.edit().putInt(PREF_TEXT_ZOOM, next).apply()
        setMenuDetail(textZoomRow, "$next%")
        toast("字體大小 $next%")
    }

    // ---------------------------------------------------------------------
    // Dialogs
    // ---------------------------------------------------------------------

    private fun voiceAvailable(): Boolean =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(packageManager) != null

    private fun showSearch() {
        val input = EditText(this).apply {
            hint = "片名、演員…"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val box = FrameLayout(this).apply {
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            addView(input)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("搜尋影片")
            .setView(box)
            .setPositiveButton("搜尋") { _, _ -> doSearch(input.text.toString()) }
            .setNegativeButton("取消", null)
        if (voiceAvailable()) builder.setNeutralButton("🎤 語音搜尋") { _, _ -> startVoice() }
        val dialog = builder.create()
        input.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            ) {
                dialog.dismiss()
                doSearch(input.text.toString())
                true
            } else false
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "說出想看的影片")
        try {
            voiceLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            toast("此裝置不支援語音輸入")
        }
    }

    private fun doSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        evalNav("__gimyNav.search(${JSONObject.quote(q)})") { r ->
            if (r != "true") {
                // No search box on this page: go to the home page and use its one.
                pendingSearch = q
                webView.loadUrl(HOME_URL)
            }
        }
    }

    /** A native text box for a text field on the page (easier with a remote). */
    private fun showTextInput(value: String, placeholder: String, password: Boolean) {
        val input = EditText(this).apply {
            setText(value)
            hint = placeholder
            isSingleLine = true
            inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply {
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            addView(input)
        }
        fun submit(go: Boolean) {
            evalNav("__gimyNav.setInput(${JSONObject.quote(input.text.toString())},$go)")
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (placeholder.isNotBlank()) placeholder else "輸入文字")
            .setView(box)
            .setPositiveButton("送出") { _, _ -> submit(true) }
            .setNeutralButton("只填入") { _, _ -> submit(false) }
            .setNegativeButton("取消", null)
            .create()
        input.setOnEditorActionListener { _, _, _ ->
            dialog.dismiss()
            submit(true)
            true
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun showHelp() {
        val text = if (isTv) {
            """
            • 方向鍵：在網頁上移動黃色焦點框
            • 確認鍵：點選。焦點在影片上時按確認＝全螢幕播放
            • 長按確認鍵 / 選單鍵，或在最左邊再按左鍵：開啟功能選單
            • 返回鍵：回上一頁（在首頁連按兩次離開）

            原生播放器（影片頁上的「▶ 播放」）
            • 左 / 右：快退 / 快進 10 秒（按住加速）
            • 確認鍵：暫停 / 播放；長按確認鍵：選單
            • 上：換線路、選集、下一集；下：顯示進度
            • 返回鍵：離開播放器
            • 播完自動播下一集，下次會從上次看到的地方繼續
            • 線路壞掉會自動換下一條；選單可改用網頁播放

            網頁全螢幕播放時（原生播放器關閉時）
            • 左 / 右：快退 / 快進 10 秒，確認鍵：暫停 / 播放
            • 上 / 下：顯示播放進度，返回鍵：離開全螢幕

            游標模式（選單中開啟）
            • 方向鍵移動滑鼠游標，確認鍵點擊
            • 適合點播放器裡的小按鈕（畫質、選集、驗證框等）
            """.trimIndent()
        } else {
            """
            • 右下角按鈕：開啟功能選單（搜尋、全螢幕播放、下一集…）
            • 頁面頂端往下拉：重新整理
            • 影片頁按「▶ 播放」：用原生播放器全螢幕播放（自動橫向、記住進度、自動下一集）
            • 播放器右上角按鈕：換線路、選集、改用網頁播放
            • 選單中可關閉原生播放器，改回網頁播放
            • 返回鍵：離開全螢幕 / 回上一頁
            """.trimIndent()
        }
        OptionSheet.message(this, "操作說明", text, forceDark = true)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
