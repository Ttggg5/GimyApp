package app.gimy.tv.smoke

import android.content.Intent
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import app.gimy.tv.R
import app.gimy.tv.browse.BrowseActivity
import app.gimy.tv.browse.DetailView
import app.gimy.tv.ui.Adaptive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Phone layouts follow the window width (folded / unfolded) without recreating the screen. */
@RunWith(RobolectricTestRunner::class)
class FoldableTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    /** Robolectric changes the configuration but not the window: lay the window out at the new size, like a device does. */
    private fun resize(a: android.app.Activity, looper: org.robolectric.shadows.ShadowLooper) {
        val vri: Any = a.window.decorView.parent // ViewRootImpl (hidden API)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowViewRootImpl>(vri).callDispatchResized()
        repeat(3) { looper.idle() }
    }

    @Test
    fun columnRules() {
        assertEquals(3, Adaptive.posterColumns(360f))
        assertEquals(3, Adaptive.posterColumns(411f))
        assertEquals(5, Adaptive.posterColumns(673f))   // unfolded, portrait
        assertEquals(6, Adaptive.posterColumns(841f))   // unfolded, landscape
        assertEquals(1, Adaptive.listColumns(411f))
        assertEquals(2, Adaptive.listColumns(673f))
        assertEquals(2, Adaptive.listColumns(841f))
    }

    @Test
    fun detailSwitchesBetweenNarrowAndWide() {
        val root = LayoutInflater.from(androidx.appcompat.view.ContextThemeWrapper(ctx, R.style.AppTheme))
            .inflate(R.layout.activity_detail, null)
        val d = DetailView(root, loadImages = false) {}
        val actions = root.findViewById<View>(R.id.actions)
        val content = root.findViewById<LinearLayout>(R.id.content)
        // Phones (folded or not) get the heart beside the title, not the TV's text button.
        d.bindFavorite(false)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.favoriteIcon).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.favorite).visibility)
        d.applyWidth(380f)
        assertSame("narrow: own row", content, actions.parent)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.webIcon).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.web).visibility)
        d.applyWidth(700f)
        assertTrue("wide: under the text", actions.parent !== content)
        assertEquals(View.GONE, root.findViewById<View>(R.id.webIcon).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.web).visibility)
        assertTrue(root.findViewById<View>(R.id.poster).layoutParams.width > 150 * root.resources.displayMetrics.density)
        d.applyWidth(380f)
        assertSame("folded again", content, actions.parent)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun homeFollowsUnfoldAndFold() {
        ctx.getSharedPreferences("gimy", 0).edit().putBoolean(BrowseActivity.PREF_NATIVE, true).commit()
        val c = Robolectric.buildActivity(BrowseActivity::class.java, Intent(ctx, BrowseActivity::class.java)).setup()
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        val a = c.get()
        fun homeList() = a.supportFragmentManager.fragments.first { it.isVisible }.requireView().findViewById<RecyclerView>(R.id.list)
        fun spans() = (homeList().layoutManager as GridLayoutManager).spanCount
        val side = a.findViewById<LinearLayout>(R.id.sideNav)
        val bottom = a.findViewById<LinearLayout>(R.id.nav)
        fun homeGrid() = homeList().adapter as app.gimy.tv.browse.SectionGridAdapter
        assertEquals(3, spans())
        assertEquals(6, bottom.childCount)
        assertEquals(View.GONE, side.visibility)

        // Unfold.
        RuntimeEnvironment.setQualifiers("w673dp-h841dp")
        c.configurationChange()
        resize(a, looper)
        assertSame("not recreated", a, c.get())
        assertEquals("rail takes 88dp + divider", Adaptive.posterColumns(673f - 89f), spans())
        assertEquals(spans(), homeGrid().columns)
        // Headers and rows span the whole width (the v1.8.0 bug: they kept 3 columns).
        homeGrid().submit(listOf(app.gimy.tv.browse.Section("繼續觀看", null, listOf(app.gimy.tv.browse.Card("a", "u", null, "", "")))), emptyList())
        assertEquals(spans(), (homeList().layoutManager as GridLayoutManager).spanSizeLookup.getSpanSize(0))
        assertEquals("tablet: rail on the left", View.VISIBLE, side.visibility)
        assertEquals(6, side.childCount)
        assertEquals(View.GONE, bottom.visibility)
        assertTrue(side.getChildAt(0).isSelected) // 首頁 still selected

        // Fold again.
        RuntimeEnvironment.setQualifiers("w411dp-h891dp")
        c.configurationChange()
        resize(a, looper)
        assertEquals(3, spans())
        assertEquals(6, bottom.childCount)
        assertEquals(View.VISIBLE, bottom.visibility)
        assertEquals(View.GONE, side.visibility)
        c.pause().stop().destroy()
    }
}
