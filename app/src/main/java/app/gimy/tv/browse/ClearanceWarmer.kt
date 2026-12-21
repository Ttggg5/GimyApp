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
class ClearanceWarmer(
    private val container: ViewGroup,
    /** Is the clearance accepted now? Blocking, one small request (replaceable in tests). */
    private val check: () -> Boolean = { BrowseClient(AppUa.get(container.context.applicationContext)).clearanceValid() },
) {

    enum class State { IDLE, CHECKING, DONE, FAILED }

    companion object {
        /** The background check gives up after this (the visible check page takes over on search). */
        private const val TIMEOUT_MS = 40_000L

        /** Once the user has pressed search, wait at most this long for the background check. */
        const val MAX_WAIT_MS = 12_000L

        /** While the user waits: ask the site this often whether the check has passed. */
        private const val RECHECK_MS = 3_000L
        private val io = Executors.newSingleThreadExecutor()
    }

    var state = State.IDLE
        private set

    private var onDone: ((Boolean) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var startedAt = 0L
    private var deadline = 0L
    private var initialCookie: String? = null
    private var checking = false        // a request to the site is under way
    private var lastCheckAt = 0L
    private var waiting = false         // the user pressed search and waits for us

    val running: Boolean get() = state == State.CHECKING

    fun start() {
        if (state == State.CHECKING || state == State.DONE) return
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
     * visible check page). Runs at once when no check is under way.
     */
    fun waitFor(maxWaitMs: Long = MAX_WAIT_MS, done: (Boolean) -> Unit) {
        if (state != State.CHECKING) {
            done(state == State.DONE)
            return
        }
        onDone = done
        waiting = true
        deadline = minOf(deadline, SystemClock.elapsedRealtime() + maxWaitMs)
        lastCheckAt = 0L // check right away
    }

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
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            runCatching { wv.stopLoading() }
            wv.destroy()
        }
        webView = null
        if (state == State.CHECKING) state = State.IDLE
    }
}
