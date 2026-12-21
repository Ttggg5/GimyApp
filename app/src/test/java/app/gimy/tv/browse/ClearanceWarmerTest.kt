package app.gimy.tv.browse

import android.os.Looper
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
    }

    @Test
    fun recentPassSkipsTheCheck() {
        BrowseClient.markClearanceOk()
        val box = FrameLayout(ctx)
        var result: Boolean? = null
        val w = ClearanceWarmer(box).apply { onDone = { result = it } }
        w.start()
        assertEquals(ClearanceWarmer.State.DONE, w.state)
        assertEquals(true, result)
        assertEquals("no WebView needed", 0, box.childCount)
    }

    @Test
    fun withoutClearanceTheCheckRunsInTheScreenAndStopsWithIt() {
        val box = FrameLayout(ctx)
        val w = ClearanceWarmer(box)
        w.start()
        // No cf_clearance cookie: the quick check says no, the browser check starts.
        val until = System.currentTimeMillis() + 5000
        while (box.childCount == 0 && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
        assertTrue(w.running)
        val wv = box.getChildAt(0)
        assertTrue(wv is android.webkit.WebView)
        assertFalse("must not take the remote's focus", wv.isFocusable)
        assertEquals(0f, wv.alpha)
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
