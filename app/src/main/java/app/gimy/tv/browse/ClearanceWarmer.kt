package app.gimy.tv.browse

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import app.gimy.tv.AppUa
import java.util.concurrent.Executors

/**
 * Gets the Cloudflare check for search done *before* the user searches.
 *
 * Search pages need the WebView's cf_clearance; without it the user waits for
 * the check after pressing search (slow on TV boxes). This starts as soon as
 * the search screen opens, while the user is still typing (also slow with a
 * remote):
 *  1. one small HTTP request: is the clearance still accepted? Usually yes -> done.
 *  2. if not, the same real browser check runs in a WebView in the search
 *     screen (not drawn, not focusable). It normally passes by itself in ~10 s.
 * Nothing is bypassed: Cloudflare checks this WebView like any other. When it
 * wants the "verify you are human" box ticked, this gives up quietly and the
 * search shows the visible check page as before.
 */
class ClearanceWarmer(private val container: ViewGroup) {

    enum class State { IDLE, CHECKING, DONE, FAILED }

    companion object {
        private const val TIMEOUT_MS = 40_000L
        private val io = Executors.newSingleThreadExecutor()
    }

    var state = State.IDLE
        private set

    /** Called once when the check ends (true = searches will go straight through). */
    var onDone: ((Boolean) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var startedAt = 0L

    val running: Boolean get() = state == State.CHECKING

    fun start() {
        if (state == State.CHECKING || state == State.DONE) return
        if (BrowseClient.clearanceRecent()) {
            finish(true)
            return
        }
        state = State.CHECKING
        startedAt = SystemClock.elapsedRealtime()
        val ctx = container.context.applicationContext
        val client = BrowseClient(AppUa.get(ctx))
        io.execute {
            val ok = client.clearanceValid()
            main.post {
                if (state != State.CHECKING) return@post
                if (ok) finish(true) else startWebCheck()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWebCheck() {
        val wv = try {
            WebView(container.context)
        } catch (e: Exception) {
            finish(false) // no WebView on this device
            return
        }
        webView = wv
        wv.alpha = 0f // runs like a normal page, just not drawn over the screen
        wv.isFocusable = false
        wv.isFocusableInTouchMode = false
        wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        (wv as ViewGroup).descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        with(wv.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            // cf_clearance is bound to the UA: the same one as the app's requests.
            userAgentString = AppUa.get(container.context)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host.orEmpty()
                return request.isForMainFrame && !(host.contains("gmtv") || host.contains("gimy") || host.contains("cloudflare"))
            }
        }
        // Behind the list, full size (some checks look at the window size).
        container.addView(wv, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wv.loadUrl(BrowseClient.CHECK_URL)
        main.postDelayed(poll, 1500)
    }

    private val poll = object : Runnable {
        override fun run() {
            val wv = webView ?: return
            if (state != State.CHECKING) return
            if (SystemClock.elapsedRealtime() - startedAt > TIMEOUT_MS) {
                finish(false)
                return
            }
            val js = "(function(){var t=document.title||'';" +
                "var c=/Just a moment|請稍候|Attention Required/i.test(t)||" +
                "!!document.querySelector('#challenge-form,#challenge-stage,.cf-turnstile,[name=cf-turnstile-response],#cf-chl-widget');" +
                "return c?'challenge':(document.readyState==='complete'?'page':'loading')})()"
            wv.evaluateJavascript(js) { raw ->
                if (state != State.CHECKING) return@evaluateJavascript
                val hasCookie = CookieManager.getInstance().getCookie(BrowseClient.CHECK_URL)
                    ?.contains("cf_clearance=") == true
                if (raw?.contains("page") == true && hasCookie) {
                    CookieManager.getInstance().flush()
                    BrowseClient.markClearanceOk()
                    finish(true)
                } else {
                    main.postDelayed(this, 700)
                }
            }
        }
    }

    private fun finish(ok: Boolean) {
        state = if (ok) State.DONE else State.FAILED
        main.removeCallbacks(poll)
        release()
        onDone?.let { cb ->
            onDone = null
            cb(ok)
        }
    }

    /** Stops and frees the WebView (screen closed). */
    fun release() {
        main.removeCallbacks(poll)
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            runCatching { wv.stopLoading() }
            wv.destroy()
        }
        webView = null
        if (state == State.CHECKING) state = State.IDLE
    }
}
