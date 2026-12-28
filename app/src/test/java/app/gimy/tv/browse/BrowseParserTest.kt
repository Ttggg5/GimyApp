package app.gimy.tv.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pages saved from gmtv.app on 2026-12-07 (app/src/test/resources/gmtv/browse/). */
class BrowseParserTest {

    private fun res(name: String): String =
        javaClass.classLoader!!.getResource("gmtv/browse/$name")!!.readText(Charsets.UTF_8)

    private fun parse(name: String, url: String) = BrowseParser.parse(res(name), url)

    private fun assertCardsComplete(p: ListPage) {
        for (c in p.items) {
            assertTrue("title of $c", c.title.isNotBlank())
            assertTrue("url of $c", c.url.startsWith("https://gmtv.app/watch/"))
            assertTrue("poster of $c", c.poster!!.startsWith("http"))
        }
    }

    @Test
    fun home() {
        val p = parse("home.html", "https://gmtv.app/")
        assertEquals(listOf("精選推薦", "熱門電視劇", "熱門電影", "熱門動漫", "熱門綜藝"), p.sections.map { it.title })
        assertTrue(p.sections.all { it.items.size == 18 })
        assertNull(p.sections[0].moreUrl)
        assertEquals("https://gmtv.app/type/2.html", p.sections[1].moreUrl)
        val first = p.sections[1].items[0]
        assertTrue(first.badge.isNotBlank())
        assertNull(p.nextUrl)
        assertCardsComplete(p)
    }

    @Test
    fun tvCategoryHasSubcategoryRows() {
        val p = parse("type_2_tv_sections.html", "https://gmtv.app/type/2.html")
        assertEquals(11, p.sections.size)
        assertEquals("https://gmtv.app/type/13.html", p.sections.first { it.title == "陸劇" }.moreUrl)
        assertEquals(listOf("類型", "地區", "年份", "排序"), p.filters.map { it.label })
        assertNull(p.nextUrl)
        assertCardsComplete(p)
    }

    @Test
    fun categoryPaging() {
        val p1 = parse("type_4_p1.html", "https://gmtv.app/type/4.html")
        assertEquals(1, p1.page)
        assertEquals("https://gmtv.app/type/4-2.html", p1.nextUrl)
        assertEquals(18 + 36, p1.items.size)
        val p2 = parse("type_4_p2.html", "https://gmtv.app/type/4-2.html")
        assertEquals(2, p2.page)
        assertEquals("https://gmtv.app/type/4-3.html", p2.nextUrl)
    }

    @Test
    fun lastAndPastEndPages() {
        val last = parse("type_13_last.html", "https://gmtv.app/type/13-6.html")
        assertEquals(6, last.page)
        assertNull(last.nextUrl)
        val past = parse("type_13_past_end.html", "https://gmtv.app/type/13-60.html")
        assertNull(past.nextUrl)
        assertTrue(past.sections.last().items.isEmpty())
    }

    @Test
    fun filterPage() {
        val p = parse("show_2_korea_hits_2025.html", "https://gmtv.app/show/2-%E9%9F%93%E5%9C%8B-hits---------2025.html")
        assertEquals(1, p.sections.size)
        assertEquals("電視劇", p.sections[0].title)
        assertEquals(36, p.items.size)
        assertTrue(p.nextUrl!!.startsWith("https://gmtv.app/show/"))
        val area = p.filters.first { it.label == "地區" }
        assertEquals("韓國", area.selected?.name)
        assertEquals("2025", p.filters.first { it.label == "年份" }.selected?.name)
        assertCardsComplete(p)
    }

    @Test
    fun filterSecondPage() {
        val p = parse("show_2_p2.html", "https://gmtv.app/show/2--------2---.html")
        assertEquals(2, p.page)
        assertEquals("https://gmtv.app/show/2--------3---.html", p.nextUrl)
    }

    @Test
    fun emptyFilter() {
        val p = parse("show_13_korea_empty.html", "https://gmtv.app/show/13-%E9%9F%93%E5%9C%8B-hits---------2025.html")
        assertTrue(p.isEmpty)
        assertNull(p.nextUrl)
        assertTrue(p.filters.isNotEmpty())
    }

    @Test
    fun ranking() {
        val p = parse("top.html", "https://gmtv.app/label/top.html")
        assertEquals(12, p.sections.size)
        assertEquals("陸劇", p.sections[0].title)
        assertTrue(p.sections.all { it.items.size == 25 })
        assertEquals((1..25).toList(), p.sections[0].items.map { it.rank })
        assertCardsComplete(p)
    }

    @Test
    fun searchResults() {
        val p = parse("search_liangjing_raw_http.html", "https://gmtv.app/search/-------------.html?wd=x")
        assertEquals(1, p.items.size)
        val c = p.items[0]
        assertEquals("兩京十五日", c.title)
        assertEquals("https://gmtv.app/watch/RPfNj5LuiNO", c.url)
        assertEquals("全26集", c.badge)
        assertTrue(c.meta.startsWith("陸劇 · 2026"))
        assertNull(p.nextUrl)
    }

    @Test
    fun searchPaging() {
        val p1 = parse("search_ai_p1_browser.html", "https://gmtv.app/search/-------------.html?wd=x")
        assertEquals(20, p1.items.size)
        assertTrue(p1.nextUrl!!.startsWith("https://gmtv.app/search/"))
        assertEquals(2, BrowseParser.pageFromUrl(p1.nextUrl!!))
        val p2 = parse("search_ai_p2_browser.html", "https://gmtv.app/search/%E6%84%9B----------2---.html")
        assertEquals(2, p2.page)
        assertCardsComplete(p2)
    }

    @Test
    fun emptySearch() {
        val p = parse("search_empty_browser.html", "https://gmtv.app/search/-------------.html?wd=x")
        assertTrue(p.isEmpty)
        assertNull(p.nextUrl)
    }

    @Test
    fun challengeAndRateLimit() {
        val challenge = res("search_challenge_403.html")
        assertTrue(BrowseParser.isChallenge(403, null, challenge))
        assertTrue(BrowseParser.isChallenge(403, "challenge", ""))
        assertFalse(BrowseParser.isChallenge(200, null, res("home.html")))
        // The play API's own 403 is not a Cloudflare challenge.
        assertFalse(BrowseParser.isChallenge(403, null, """{"c":403}"""))
        assertTrue(BrowseParser.isRateLimited(res("search_rate_limited.html")))
        assertFalse(BrowseParser.isRateLimited(res("search_ai_p1_browser.html")))
    }

    @Test
    fun urls() {
        assertEquals("https://gimy.as/search/-------------.html?wd=%E5%85%A9%E4%BA%AC", BrowseParser.searchUrl(" 兩京 "))
        assertEquals("https://gimy.as/show/13-----------.html", BrowseParser.listingUrl("https://gmtv.app/type/13.html"))
        assertEquals("https://gimy.as/show/2-----------.html", BrowseParser.listingUrl("https://gmtv.app/type/2-3.html"))
        assertEquals("https://gmtv.app/label/top.html", BrowseParser.listingUrl("https://gmtv.app/label/top.html"))
        assertEquals(1, BrowseParser.pageFromUrl("https://gmtv.app/show/2-----------.html"))
        assertEquals(5, BrowseParser.pageFromUrl("https://gmtv.app/type/13-5.html"))
    }
}
