package app.gimy.tv.smoke

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import app.gimy.tv.MainActivity
import app.gimy.tv.browse.BrowseActivity
import app.gimy.tv.browse.DetailActivity
import app.gimy.tv.browse.ListingActivity
import app.gimy.tv.browse.SearchActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun playerIntent() = app.gimy.tv.player.PlayerActivity.intent(ctx, "https://gmtv.app/watch/RPfNj5LuiNO", "Mozilla/5.0")

    @Test fun playerPhone() = start<app.gimy.tv.player.PlayerActivity>(playerIntent())

    @Test @Config(qualifiers = "television") fun playerTv() = start<app.gimy.tv.player.PlayerActivity>(playerIntent())

    /** The download notification opens the downloads tab (phones). */
    @Test fun downloadsTab() {
        val intent = Intent(ctx, BrowseActivity::class.java).putExtra(BrowseActivity.EXTRA_DOWNLOADS, true)
        val c = Robolectric.buildActivity(BrowseActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        val library = c.get().supportFragmentManager.fragments.firstOrNull { it.isVisible } as app.gimy.tv.browse.LibraryFragment
        val f = library.current
        assertTrue("downloads tab shown, got $f", f is app.gimy.tv.download.DownloadsFragment)
        val text = f!!.requireView().findViewById<android.widget.TextView>(app.gimy.tv.R.id.stateText).text.toString()
        assertTrue(text, text.startsWith("還沒有下載的影片"))
        c.pause().stop().destroy()
    }

    /** TV asked to play a phone's downloaded copy, but the phone does not answer: falls back to the site. */
    @Test @Config(qualifiers = "television") fun playerTvFromUnreachablePhone() = start<app.gimy.tv.player.PlayerActivity>(
        playerIntent().putExtra(app.gimy.tv.player.PlayerActivity.EXTRA_SOURCE, "http://127.0.0.1:1/g/none")
    )

    /** TV search: opening it focuses the search box; a search empties the box. */
    @Test @Config(qualifiers = "television") fun tvSearchFocusAndClear() {
        prefs.edit().putBoolean(BrowseActivity.PREF_NATIVE, true).commit()
        val c = Robolectric.buildActivity(BrowseActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        val a = c.get()
        val nav = a.findViewById<android.view.ViewGroup>(app.gimy.tv.R.id.nav)
        nav.getChildAt(0).performClick() // "搜尋"
        shadowOf(Looper.getMainLooper()).idle()
        val search = a.supportFragmentManager.fragments.first { it.isVisible } as app.gimy.tv.browse.SearchFragment
        fun find(v: View): android.widget.EditText? = when (v) {
            is android.widget.EditText -> v
            is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        val input = find(search.requireView())!!
        assertTrue("search box focused", input.isFocused)
        // Rail -> content lands in the box, even if focus first goes elsewhere (e.g. a result).
        nav.getChildAt(1).isFocusableInTouchMode = true
        nav.getChildAt(1).requestFocus()
        val result = android.widget.Button(a).also { it.isFocusableInTouchMode = true; (input.parent as android.view.ViewGroup).addView(it) }
        result.requestFocus()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("came back to the box", input.isFocused)
        input.setText("兩京十五日")
        input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("", input.text.toString())
        assertTrue(input.hint.toString().contains("兩京十五日"))
        c.pause().stop().destroy()
    }

    /** The refresh button on every phone tab, the listing and the search screen (network fails here). */
    @Test fun refreshButtons() {
        prefs.edit().putBoolean(BrowseActivity.PREF_NATIVE, true).commit()
        val c = Robolectric.buildActivity(BrowseActivity::class.java).setup()
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        val a = c.get()
        val nav = a.findViewById<android.view.ViewGroup>(app.gimy.tv.R.id.nav)
        for (i in 0 until nav.childCount) {
            nav.getChildAt(i).performClick()
            looper.idle()
            a.findViewById<View>(app.gimy.tv.R.id.refreshButton).performClick()
            looper.idle()
            assertFalse(a.isFinishing)
        }
        c.pause().stop().destroy()
        for (intent in listOf(
            ListingActivity.intent(ctx, "陸劇", "https://gmtv.app/show/13-----------.html"),
            Intent(ctx, SearchActivity::class.java).putExtra("q", "兩京十五日"),
        )) {
            val l = Robolectric.buildActivity(if (intent.component?.className?.endsWith("SearchActivity") == true) SearchActivity::class.java else ListingActivity::class.java, intent).setup()
            looper.idle()
            l.get().findViewById<View>(app.gimy.tv.R.id.refresh).performClick()
            looper.idle()
            assertFalse(l.get().isFinishing)
            l.pause().stop().destroy()
        }
    }

    /** Export asked for an episode that is not downloaded: nothing to do, the service stops cleanly. */
    @Test fun exportServiceSkipsMissingDownloads() {
        val intent = Intent(ctx, app.gimy.tv.download.ExportService::class.java)
        app.gimy.tv.download.ExportService.progress["https://gmtv.app/watch/none"] = -1
        intent.putStringArrayListExtra("ids", arrayListOf("https://gmtv.app/watch/none"))
        val c = Robolectric.buildService(app.gimy.tv.download.ExportService::class.java, intent).create().startCommand(0, 1)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(app.gimy.tv.download.ExportService.progress.isEmpty())
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
    }

    /** 我的最愛: the tab lists what was added, newest first, and is empty again after removing. */
    @Test fun favoritesTab() {
        val store = app.gimy.tv.browse.FavoriteStore(ctx)
        fun page(vod: Long, title: String) = app.gimy.tv.player.WatchPage(
            url = "https://gmtv.app/watch/x$vod", title = title, pk = "", vodId = vod, poster = null,
            episodes = emptyList(), nextUrl = null, prevUrl = null,
        )
        assertTrue(store.toggle(page(1, "甲")))
        assertTrue(store.toggle(page(2, "乙")))
        // Another episode page of the same show is the same favourite.
        assertFalse(store.toggle(page(1, "甲").copy(url = "https://gmtv.app/watch/other")))
        assertTrue(store.toggle(page(1, "甲")))
        assertEquals(listOf("甲", "乙"), store.list().map { it.title })

        prefs.edit().putBoolean(BrowseActivity.PREF_NATIVE, true).commit()
        val c = Robolectric.buildActivity(BrowseActivity::class.java).setup()
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        val nav = c.get().findViewById<android.view.ViewGroup>(app.gimy.tv.R.id.nav)
        assertEquals(4, nav.childCount)
        (0 until nav.childCount).map { nav.getChildAt(it) }.first { it.contentDescription == "我的" }.performClick()
        looper.idle()
        val library = c.get().supportFragmentManager.fragments.first { it.isVisible } as app.gimy.tv.browse.LibraryFragment
        // All three lists are reachable from here.
        library.select(app.gimy.tv.browse.LibraryFragment.Tab.DOWNLOADS)
        assertTrue(library.current is app.gimy.tv.download.DownloadsFragment)
        library.select(app.gimy.tv.browse.LibraryFragment.Tab.HISTORY)
        assertTrue(library.current is app.gimy.tv.browse.HistoryFragment)
        library.select(app.gimy.tv.browse.LibraryFragment.Tab.FAVORITES)
        looper.idle()
        val f = library.current as app.gimy.tv.browse.FavoritesFragment
        val list = f.requireView().findViewById<androidx.recyclerview.widget.RecyclerView>(app.gimy.tv.R.id.list)
        assertEquals(2, list.adapter!!.itemCount)
        store.remove("1")
        store.remove("2")
        f.refresh()
        assertEquals(0, list.adapter!!.itemCount)
        c.pause().stop().destroy()
    }

    @Test fun remoteControl() = start<app.gimy.tv.cast.RemoteControlActivity>(
        app.gimy.tv.cast.RemoteControlActivity.intent(ctx, app.gimy.tv.cast.CastDevice("客廳電視", "127.0.0.1", 1))
    )

    @Test @Config(qualifiers = "television") fun tvReceiverRunsWhileOpen() {
        prefs.edit().putBoolean(BrowseActivity.PREF_NATIVE, true).commit()
        val c = Robolectric.buildActivity(BrowseActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        val application = ctx as app.gimy.tv.GimyApplication
        assertTrue("receiver started", (application.castServer?.port ?: -1) > 0)
        c.pause().stop()
        val f = app.gimy.tv.GimyApplication::class.java.getDeclaredField("visible").apply { isAccessible = true }
        val visible = f.get(application) as MutableSet<*>
        assertFalse("stopped screen still counted as visible", visible.contains(c.get()))
        // Other tests share this application object and leave screens started; without them the receiver stops.
        visible.clear()
        c.destroy()
        assertEquals(null, application.castServer)
    }


    private val prefs get() = ctx.getSharedPreferences("gimy", android.content.Context.MODE_PRIVATE)

    @Test fun phoneSwitchToWebVersion() {
        prefs.edit().putBoolean(BrowseActivity.PREF_NATIVE, true).commit()
        val c = Robolectric.buildActivity(BrowseActivity::class.java).setup()
        c.get().findViewById<android.view.View>(app.gimy.tv.R.id.webSwitch).performClick()
        val next = shadowOf(c.get()).nextStartedActivity
        assertEquals(MainActivity::class.java.name, next.component?.className)
        assertFalse(prefs.getBoolean(BrowseActivity.PREF_NATIVE, true))
        assertTrue(c.get().isFinishing)
    }

    @Test fun webMenuSwitchToNative() {
        prefs.edit().putBoolean(BrowseActivity.PREF_NATIVE, false).commit()
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val menu = c.get().findViewById<android.widget.LinearLayout>(app.gimy.tv.R.id.menuList)
        val switch = (0 until menu.childCount).map { menu.getChildAt(it) }
            .first { (it as? android.widget.TextView)?.text == "切換到原生介面" }
        switch.performClick()
        val next = shadowOf(c.get()).nextStartedActivity
        assertEquals(BrowseActivity::class.java.name, next.component?.className)
        assertTrue(prefs.getBoolean(BrowseActivity.PREF_NATIVE, false))
    }

    @Test fun webMenuButtonToggles() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val fab = c.get().findViewById<android.widget.ImageButton>(app.gimy.tv.R.id.fab)
        val panel = c.get().findViewById<android.view.View>(app.gimy.tv.R.id.menuPanel)
        fab.performClick()
        assertEquals(android.view.View.VISIBLE, panel.visibility)
        assertEquals("關閉選單", fab.contentDescription)
        fab.performClick()
        assertEquals(android.view.View.GONE, panel.visibility)
        assertEquals("選單", fab.contentDescription)
    }

    @Test fun phoneMenuHasNoInterfaceSwitch() {
        // The ⋮ sheet no longer mixes the interface switch with other options.
        val src = java.io.File("src/main/java/app/gimy/tv/browse/BrowseActivities.kt").readText()
        val menu = src.substringAfter("private fun showOptions()").substringBefore("private fun switchToWeb()")
        assertFalse(menu.contains("網頁版"))
    }
}
