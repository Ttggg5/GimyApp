package app.gimy.tv.browse

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.gimy.tv.AppUa
import app.gimy.tv.R
import java.util.concurrent.Executors

/**
 * Gets the Cloudflare check for search done *before* the user searches.
 *
 * Search pages need the WebView's cf_clearance; without it the user waits for
 * the check after pressing search (slow on TV boxes). This starts as soon as
 * the search screen opens, while the user is still typing (also slow with a
 * remote):
 *  1. one small HTTP request: is the clearance still accepted? Usually yes -> done.
 *  2. if not, the same real browser check runs in a WebView shown below the
 *     search box. It has to be on screen: run invisibly (v1.9.2, v1.9.3) it
 *     did not pass on a Google TV. It is not focusable, so typing goes on.
 * Nothing is bypassed: Cloudflare checks this WebView like any other. If it
 * has not passed by the time the user searches (e.g. the "verify you are
 * human" box must be ticked), the full-screen check page opens instead.
 */
class ClearanceWarmer(
    private val container: ViewGroup,
    /** Is the clearance accepted now? Blocking, one small request (replaceable in tests). */
    private val check: () -> Boolean = { BrowseClient(AppUa.get(container.context.applicationContext)).clearanceValid() },
) {

    enum class State { IDLE, CHECKING, DONE, FAILED }

    companion object {
        /** The early check gives up after this (the full-screen page takes over on search). */
        private const val TIMEOUT_MS = 40_000L

        /**
         * When the user searches before the check passed: it gets until it is
         * [USUAL_PASS_MS] old, and at least [MIN_WAIT_MS], then the full-screen
         * page takes over.
         */
        const val USUAL_PASS_MS = 12_000L
        const val MIN_WAIT_MS = 3_000L

        /** While the user waits: ask the site this often whether the check has passed. */
        private const val RECHECK_MS = 3_000L

        /** A search page without a keyword: the same check as a search, but none is run. */
        private const val PAGE_URL = BrowseParser.SITE + "/search.html"
        private val io = Executors.newSingleThreadExecutor()
    }

    var state = State.IDLE
        private set

    private var onDone: ((Boolean) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var panel: View? = null
    private var caption: TextView? = null
    private var startedAt = 0L
    private var deadline = 0L
    private var initialCookie: String? = null
    private var checking = false        // a request to the site is under way
    private var lastCheckAt = 0L
    private var waiting = false         // the user pressed search and waits for us

    val running: Boolean get() = state == State.CHECKING

    fun start() {
        if (state == State.CHECKING) return
        if (BrowseClient.clearanceRecent()) {
            finish(true)
            return
        }
        state = State.CHECKING
        startedAt = SystemClock.elapsedRealtime()
        deadline = startedAt + TIMEOUT_MS
        initialCookie = clearanceCookie()
        recheck { ok -> if (ok) finish(true) else startWebCheck() }
        main.postDelayed(poll, 700)
    }

    /**
     * The user pressed search: [done] runs once the check has passed (true) or,
     * at the latest after [maxWaitMs], with false (then the search shows the
     * full-screen check page). Runs at once when no check is under way.
     */
    fun waitFor(maxWaitMs: Long = defaultWait(), done: (Boolean) -> Unit) {
        if (state != State.CHECKING) {
            done(state == State.DONE)
            return
        }
        onDone = done
        waiting = true
        caption?.text = "安全驗證中，完成後自動搜尋…"
        deadline = minOf(deadline, SystemClock.elapsedRealtime() + maxWaitMs)
        lastCheckAt = 0L // check right away
    }

    private fun defaultWait() =
        (USUAL_PASS_MS - (SystemClock.elapsedRealtime() - startedAt)).coerceIn(MIN_WAIT_MS, USUAL_PASS_MS)

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWebCheck() {
        if (state != State.CHECKING || webView != null) return
        val wv = try {
            WebView(container.context)
        } catch (e: Exception) {
            finish(false) // no WebView on this device
            return
        }
        webView = wv
        wv.isFocusable = false // the remote stays in the search box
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
        showPanel(wv)
        wv.loadUrl(PAGE_URL)
    }

    /** The check, on screen over the (still empty) results, with a line saying what it is. */
    private fun showPanel(wv: WebView) {
        val ctx = container.context
        val d = ctx.resources.displayMetrics.density
        val text = TextView(ctx).apply {
            this.text = "正在做安全驗證，可以先輸入片名"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(ctx.getColor(R.color.text_secondary))
            setPadding((16 * d).toInt(), (6 * d).toInt(), (16 * d).toInt(), (6 * d).toInt())
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ctx.getColor(R.color.bg))
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(text)
            addView(wv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        caption = text
        panel = box
        container.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /**
     * Runs on its own (does not depend on the page answering): gives up at the
     * deadline; asks the site when a new cf_clearance shows up, and every few
     * seconds while the user waits.
     */
    private val poll = object : Runnable {
        override fun run() {
            if (state != State.CHECKING) return
            val now = SystemClock.elapsedRealtime()
            if (now >= deadline) {
                finish(false)
                return
            }
            val cookie = clearanceCookie()
            val newCookie = cookie != null && cookie != initialCookie
            if (!checking && (newCookie || (waiting && now - lastCheckAt >= RECHECK_MS))) {
                if (newCookie) initialCookie = cookie
                recheck { ok -> if (ok) finish(true) }
            }
            main.postDelayed(this, 700)
        }
    }

    private fun recheck(then: (Boolean) -> Unit) {
        checking = true
        lastCheckAt = SystemClock.elapsedRealtime()
        io.execute {
            val ok = runCatching(check).getOrDefault(false)
            main.post {
                checking = false
                if (state != State.CHECKING) return@post
                if (ok) {
                    CookieManager.getInstance().flush()
                    BrowseClient.markClearanceOk()
                }
                then(ok)
            }
        }
    }

    private fun clearanceCookie(): String? = runCatching {
        CookieManager.getInstance().getCookie(BrowseClient.CHECK_URL)
            ?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("cf_clearance=") }
    }.getOrNull()

    private fun finish(ok: Boolean) {
        state = if (ok) State.DONE else State.FAILED
        main.removeCallbacks(poll)
        release()
        waiting = false
        onDone?.let { cb ->
            onDone = null
            cb(ok)
        }
    }

    /** Stops and frees the WebView (screen closed). */
    fun release() {
        main.removeCallbacks(poll)
        panel?.let { container.removeView(it) }
        panel = null
        caption = null
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            runCatching { wv.stopLoading() }
            wv.destroy()
        }
        webView = null
        if (state == State.CHECKING) state = State.IDLE
    }
}
