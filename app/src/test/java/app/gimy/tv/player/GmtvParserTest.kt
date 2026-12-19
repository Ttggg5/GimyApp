package app.gimy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Uses the pages saved from gmtv.app on 2026-12-07 (app/src/test/resources/gmtv/). */
class GmtvParserTest {

    private fun res(name: String): String =
        javaClass.classLoader!!.getResource("gmtv/$name")!!.readText(Charsets.UTF_8)

    @Test
    fun dramaFirstEpisode() {
        val url = "https://gmtv.app/watch/RPfNj5LuiNO"
        val p = GmtvParser.parseWatchPage(res("watch_drama_ep01.html"), url)
        assertEquals("兩京十五日", p.title)
        assertEquals("2d966f57572148ad784a0a583d5b0d72", p.pk)
        assertEquals(932037L, p.vodId)
        assertEquals(26, p.episodes.size)
        assertEquals("第 1 集", p.episodeName)
        assertEquals(url, p.episodes.single { it.active }.url)
        assertEquals("https://gmtv.app/watch/u6r0zX2yJRH", p.nextUrl)
        assertNull(p.prevUrl)
        assertTrue(p.poster!!.startsWith("https://"))
        assertEquals("兩京十五日　第 1 集", p.displayTitle)
    }

    @Test
    fun detailInfo() {
        val p = GmtvParser.parseWatchPage(res("watch_drama_ep01.html"), "https://gmtv.app/watch/RPfNj5LuiNO")
        assertTrue(p.description.startsWith("《兩京十五日》改編自"))
        assertEquals("陸劇", p.info("類別"))
        assertEquals("2026", p.info("年份"))
        assertEquals("全26集", p.info("狀態"))
        assertEquals("張黎、安巍", p.info("導演"))
        assertTrue(p.info("演員")!!.startsWith("成毅、林更新"))
        assertEquals("2026 · 中國大陸 · 陸劇 · 全26集", p.metaLine)
        assertNull(p.info("不存在"))
    }

    @Test
    fun updateTimeAndRelatedShows() {
        val p = GmtvParser.parseWatchPage(res("watch_drama_ep01.html"), "https://gmtv.app/watch/RPfNj5LuiNO")
        assertEquals("2026-12-03 13:31:25", p.updatedAt)
        assertEquals("2026-12-03 13:31", p.updatedLabel)
        // "同類推薦" (third tab), not "猜你喜歡" (the first list).
        assertEquals(10, p.related.size)
        assertEquals(listOf("櫻筍", "疾風勁草", "偶然回來的一天", "第五名發家"), p.related.take(4).map { it.title })
        val first = p.related.first()
        assertTrue(first.url, first.url.startsWith("https://gmtv.app/watch/"))
        assertTrue(first.poster.orEmpty().startsWith("https://"))
        assertTrue(first.meta, first.meta.startsWith("陸劇"))
        assertTrue(p.related.none { it.url == p.url })

        val movie = GmtvParser.parseWatchPage(res("watch_movie_hd.html"), "https://gmtv.app/watch/tTFTpSv9Cfr")
        assertEquals("2026-12-07 21:08", movie.updatedLabel)
        assertEquals(9, movie.related.size)
        assertEquals("飢餓遊戲：收穫日出", movie.related.first().title)

        val bare = GmtvParser.parseWatchPage("<html><body><h1>hi</h1></body></html>", "https://gmtv.app/")
        assertEquals("", bare.updatedLabel)
        assertTrue(bare.related.isEmpty())
    }

    @Test
    fun movieDetail() {
        val p = GmtvParser.parseWatchPage(res("watch_movie_hd.html"), "https://gmtv.app/watch/tTFTpSv9Cfr")
        assertTrue(p.description.startsWith("意外面部毀容的演員"))
        assertTrue(p.metaLine.isNotEmpty())
    }

    @Test
    fun dramaLastEpisodeHasPreviousButNoNext() {
        val p = GmtvParser.parseWatchPage(res("watch_drama_ep26.html"), "https://gmtv.app/watch/LlLKxiczV8c")
        assertEquals("第 26 集", p.episodeName)
        assertNull(p.nextUrl)
        assertEquals("https://gmtv.app/watch/knihj5dIapD", p.prevUrl)
    }

    @Test
    fun movieVersionsAreEpisodes() {
        val p = GmtvParser.parseWatchPage(res("watch_movie_hd.html"), "https://gmtv.app/watch/tTFTpSv9Cfr")
        assertEquals(listOf("HD中字", "英语", "TC"), p.episodes.map { it.name })
        assertEquals("HD中字", p.episodeName)
        assertNull(p.nextUrl)
        assertTrue(p.pk.matches(Regex("[0-9a-f]{32}")))
    }

    @Test
    fun animePage() {
        val p = GmtvParser.parseWatchPage(res("watch_anime_ep01.html"), "https://gmtv.app/watch/0EJkQ57We9w")
        assertTrue(p.pk.isNotEmpty())
        assertTrue(p.title.isNotEmpty())
        assertTrue(p.nextUrl != null)
    }

    @Test
    fun pageWithoutPlayerHasNoKey() {
        val p = GmtvParser.parseWatchPage("<html><body><h1>hi</h1></body></html>", "https://gmtv.app/")
        assertEquals("", p.pk)
        assertTrue(p.episodes.isEmpty())
    }

    @Test
    fun linesInSiteOrder() {
        val lines = GmtvParser.parseLines(res("api_pk_q_drama_ep01.json"))
        assertEquals(12, lines.size)
        assertEquals(6, lines[0].sid)
        assertEquals("線路 1", lines[0].name)
        assertEquals("yt", lines[0].mode)
        assertTrue(lines[0].rawUrl.endsWith("smart.m3u8"))
        val qs = lines.single { it.mode == "qs" }
        assertEquals(2, qs.sid)
        assertTrue(qs.supported)
        assertTrue(lines.all { it.supported })
    }

    @Test
    fun lineIndexMayDifferFromPage() {
        // sid 11 skips two episodes, so its own index for episode 26 is 24.
        val lines = GmtvParser.parseLines(res("api_pk_q_drama_ep26.json"))
        assertEquals(24, lines.single { it.sid == 11 }.nid)
    }

    @Test
    fun movieLines() {
        assertEquals(7, GmtvParser.parseLines(res("api_pk_q_movie_hd.json")).size)
    }

    @Test
    fun staleKeyIs403() {
        try {
            GmtvParser.parseLines(res("api_pk_q_invalid_403.json"))
            fail("expected StreamException")
        } catch (e: StreamException) {
            assertEquals(403, e.code)
        }
    }

    @Test
    fun resolverResponse() {
        val url = GmtvParser.parseResolver(res("attzy_ap_qs_api.json"))
        assertTrue(url.startsWith("https://aws.shenhua7.vip/") && "verify=" in url)
    }

    @Test(expected = StreamException::class)
    fun resolverFailure() {
        GmtvParser.parseResolver("""{"code":404,"msg":"not found"}""")
    }

    @Test
    fun modes() {
        assertEquals("qs", GmtvParser.modeOf("qsvip-abc"))
        assertEquals("jd", GmtvParser.modeOf("JDQM-123"))
        assertEquals("ns", GmtvParser.modeOf("NS4K-1"))
        assertEquals("lb", GmtvParser.modeOf("https://www.iqiyi.com/v_1.html"))
        assertEquals("yt", GmtvParser.modeOf("https://vip.dytt-kan.com/a/index.m3u8"))
        assertFalse(Line(0, 1, 1, "NSYS-1").supported)
        assertFalse(Line(0, 1, 1, "not-a-url").supported)
    }

    @Test
    fun watchUrls() {
        assertTrue(GmtvParser.isWatchUrl("https://gmtv.app/watch/RPfNj5LuiNO"))
        assertFalse(GmtvParser.isWatchUrl("https://gmtv.app/type/1.html"))
        assertFalse(GmtvParser.isWatchUrl("https://evil.example/watch/x"))
        assertFalse(GmtvParser.isWatchUrl(null))
    }
}
