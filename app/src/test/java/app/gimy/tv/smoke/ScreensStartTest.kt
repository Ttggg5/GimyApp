package app.gimy.tv.smoke

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.gimy.tv.MainActivity
import app.gimy.tv.browse.BrowseActivity
import app.gimy.tv.browse.DetailActivity
import app.gimy.tv.browse.ListingActivity
import app.gimy.tv.browse.SearchActivity
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Starts every screen once (phone and TV) to catch crashes during start-up,
 * such as the web version crashing while it built its menu (v1.3.2).
 * Network requests fail here; the screens must survive that too.
 */
@RunWith(RobolectricTestRunner::class)

class ScreensStartTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private inline fun <reified T : android.app.Activity> start(intent: Intent = Intent(ctx, T::class.java)) {
        val controller = Robolectric.buildActivity(T::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("${T::class.java.simpleName} finished right away", controller.get().isFinishing)
        controller.pause().stop().destroy()
    }

    @Test fun webVersion() = start<MainActivity>()

    @Test fun webVersionWithEpisodePage() = start<MainActivity>(
        Intent(ctx, MainActivity::class.java).setData(Uri.parse("https://gmtv.app/watch/RPfNj5LuiNO"))
            .putExtra(MainActivity.EXTRA_WEB_PLAYBACK, true)
    )

    @Test fun nativeHomePhone() = start<BrowseActivity>()

    @Test @Config(qualifiers = "television") fun nativeHomeTv() = start<BrowseActivity>()

    @Test @Config(qualifiers = "television") fun webVersionTv() = start<MainActivity>()

    @Test fun detail() = start<DetailActivity>(DetailActivity.intent(ctx, "https://gmtv.app/watch/RPfNj5LuiNO"))

    @Test fun listing() = start<ListingActivity>(ListingActivity.intent(ctx, "陸劇", "https://gmtv.app/show/13-----------.html"))

    @Test fun search() = start<SearchActivity>()
}
