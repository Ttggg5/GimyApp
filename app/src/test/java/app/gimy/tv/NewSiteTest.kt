package app.gimy.tv

import app.gimy.tv.browse.BrowseParser
import app.gimy.tv.player.GmtvParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pages of gimy.as (captured 2026-12-28, see docs/site-migration.md). */
class NewSiteTest {

    private fun res(n: String) = javaClass.classLoader!!.getResource("gimy/$n")!!.readText()
    private fun list(n: String, path: String) = BrowseParser.parse(res("browse/$n"), Site.URL + path)

    @Test
    fun home() {
        val p = list("home.html", "/")
        assertEquals(5, p.sections.size)
        assertTrue(p.sections.all { it.items.size == 18 })
        val c = p.items.first()
        assertTrue(c.url, c.url.startsWith("https://gimy.as/watch/"))
        assertTrue(c.title.isNotBlank() && c.poster.orEmpty().startsWith("https://"))
    }

    @Test
    fun ranking() {
        val p = list("top.html", "/label/top.html")
        assertEquals(12, p.sections.size)
        val first = p.sections.first()
        assertTrue(first.title.isNotBlank())
        assertEquals(25, first.items.size)
        assertEquals(listOf(1, 2), first.items.take(2).map { it.rank })
        assertEquals("明日樂園", first.items[0].title)
        assertEquals("更新第08集", first.items[0].badge)
        assertEquals("https://gimy.as/watch/eoH3ooHoQYb", first.items[0].url)
    }

    @Test
    fun filterPage() {
        val p = list("show_2_p1.html", "/show/2-----------.html")
        assertEquals("電視劇 篩選", p.title)
        assertEquals(36, p.items.size)
        assertEquals(4, p.filters.size)
        assertTrue(p.filters.all { it.label.isNotBlank() && it.options.size > 1 })
        assertTrue(p.nextUrl != null)
        assertTrue(list("show_13_korea_empty.html", "/show/13-.html").items.isEmpty())
    }

    @Test
    fun search() {
        val p = list("search_liangjing.html", "/search/-------------.html?wd=x")
        val c = p.items.first()
        assertEquals("兩京十五日", c.title)
        assertEquals("https://gimy.as/watch/ysUl8ccc9Qi", c.url)
        assertEquals("全26集", c.badge)
        assertEquals(20, list("search_ai_p1.html", "/search/-------------.html?wd=x").items.size)
        assertTrue(list("search_empty.html", "/search/-------------.html?wd=x").items.isEmpty())
        assertTrue(BrowseParser.isRateLimited(res("browse/search_rate_limited.html")))
    }

    @Test
    fun watchPage() {
        val url = "https://gimy.as/watch/ysUl8ccc9Qi"
        val p = GmtvParser.parseWatchPage(res("watch_drama_ep01.html"), url)
        assertEquals("兩京十五日", p.title)
        assertEquals(932037L, p.vodId)
        assertTrue(p.pk.isNotEmpty())
        assertEquals(26, p.episodes.size)
        assertEquals("https://gimy.as/watch/eRDts8hRe6m", p.nextUrl)
        assertNull(p.prevUrl)
        assertTrue(p.description.startsWith("《兩京十五日》"))
        assertEquals("陸劇", p.info("類別"))
        assertEquals("全26集", p.info("狀態"))
        assertTrue(p.info("演員").orEmpty().startsWith("成毅"))
        assertEquals("2026-12-03 13:31", p.updatedLabel)
        assertTrue(p.poster.orEmpty().startsWith("https://"))
        assertTrue(p.related.size >= 9)
        assertTrue(p.related.all { it.url.startsWith("https://gimy.as/watch/") && it.title.isNotBlank() })
        assertTrue(p.related.first().meta, p.related.first().meta.startsWith("陸劇"))
        for (n in listOf("watch_movie_hd.html", "watch_anime.html")) {
            val m = GmtvParser.parseWatchPage(res(n), url)
            assertTrue(n, m.vodId != null && m.title.isNotBlank() && m.related.isNotEmpty())
        }
        assertEquals(12, GmtvParser.parseLines(res("api_pk_q_drama_ep01.json")).size)
    }

    @Test
    fun oldAddresses() {
        assertTrue(Site.isOld("https://gmtv.app/watch/abc"))
        assertTrue(!Site.isOld("https://gimy.as/watch/abc"))
        assertTrue(!Site.isOld("https://gmtv.app.example.com/watch/abc"))
        assertEquals("https://gimy.as/vod/932037.html", Site.vodPage(932037))
    }
}
