package app.gimy.tv.browse

import android.os.Looper
import android.webkit.CookieManager
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class ClearanceWarmerTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @After
    fun reset() {
        BrowseClient.clearanceOkAt = 0L
        CookieManager.getInstance().removeAllCookies(null)
    }

    /** Runs the main looper (and the request thread) until [cond] or [maxMs] of app time. */
    private fun runUntil(maxMs: Long, cond: () -> Boolean) {
        var t = 0L
        while (!cond() && t < maxMs) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(5)
            t += 100
        }
    }

    @Test
    fun recentPassSkipsTheCheck() {
        BrowseClient.markClearanceOk()
        val box = FrameLayout(ctx)
        val w = ClearanceWarmer(box) { error("no request expected") }
        w.start()
        assertEquals(ClearanceWarmer.State.DONE, w.state)
        assertEquals("no WebView needed", 0, box.childCount)
        var result: Boolean? = null
        w.waitFor { result = it }
        assertEquals("already done: answers at once", true, result)
    }

    @Test
    fun validCookieNeedsNoBrowserCheck() {
        val box = FrameLayout(ctx)
        val w = ClearanceWarmer(box) { true }
        w.start()
        runUntil(2000) { !w.running }
        assertEquals(ClearanceWarmer.State.DONE, w.state)
        assertEquals(0, box.childCount)
        assertTrue(BrowseClient.clearanceRecent())
    }

    /**
     * The v1.9.2 bug: the background check passed (Cloudflare set the cookie)
     * but the page never answered, so the search waited for ever. Now the new
     * cookie, confirmed by a request to the site, ends the wait.
     */
    @Test
    fun passedCheckIsNoticedWithoutThePage() {
        var valid = false
        val box = FrameLayout(ctx)
        val w = ClearanceWarmer(box) { valid }
        w.start()
        runUntil(2000) { box.childCount > 0 }
        val wv = box.getChildAt(0)
        assertTrue(wv is android.webkit.WebView)
        assertFalse("must not take the remote's focus", wv.isFocusable)
        assertEquals(0f, wv.alpha)

        var result: Boolean? = null
        w.waitFor { result = it } // the user pressed search
        runUntil(1500) { result != null }
        assertEquals("not passed yet: still waiting", null, result)

        // Cloudflare's check passes in the WebView: it sets cf_clearance.
        CookieManager.getInstance().setCookie(BrowseClient.CHECK_URL, "cf_clearance=abc; Domain=.gmtv.app; Path=/")
        valid = true
        runUntil(5000) { result != null }
        assertEquals(true, result)
        assertEquals(ClearanceWarmer.State.DONE, w.state)
        assertEquals("WebView freed", 0, box.childCount)
    }

    /** Not passed in time (e.g. the box must be ticked): the search goes on and shows the visible check. */
    @Test
    fun waitingIsCapped() {
        val box = FrameLayout(ctx)
        val w = ClearanceWarmer(box) { false }
        w.start()
        runUntil(2000) { box.childCount > 0 }
        var result: Boolean? = null
        w.waitFor(maxWaitMs = 3000) { result = it }
        runUntil(10_000) { result != null }
        assertEquals(false, result)
        assertEquals(ClearanceWarmer.State.FAILED, w.state)
        assertEquals(0, box.childCount)
    }

    @Test
    fun releaseStopsTheCheck() {
        val box = FrameLayout(ctx)
        val w = ClearanceWarmer(box) { false }
        w.start()
        runUntil(2000) { box.childCount > 0 }
        w.release()
        assertEquals(0, box.childCount)
        assertFalse(w.running)
    }

    @Test
    fun recentWindow() {
        assertFalse(BrowseClient.clearanceRecent())
        BrowseClient.markClearanceOk()
        assertTrue(BrowseClient.clearanceRecent())
        assertFalse(BrowseClient.clearanceRecent(windowMs = -1))
    }
}
