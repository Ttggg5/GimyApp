package app.gimy.tv.download

import app.gimy.tv.player.Episode
import app.gimy.tv.player.Line
import app.gimy.tv.player.WatchPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadInfoTest {

    private val eps = listOf(
        Episode("第01集", "https://gmtv.app/watch/a1", false),
        Episode("第02集", "https://gmtv.app/watch/a2", true),
        Episode("第03集", "https://gmtv.app/watch/a3", false),
    )
    private val page = WatchPage(
        url = "https://gmtv.app/watch/a2", title = "兩京十五日", pk = "pk", vodId = 932037L,
        poster = "https://img/p.jpg", episodes = eps,
        nextUrl = "https://gmtv.app/watch/a3", prevUrl = "https://gmtv.app/watch/a1",
    )

    @Test
    fun roundTrip() {
        val info = DownloadInfo.of(page, sid = 7, tried = listOf(3), now = 1234L)
        val back = DownloadInfo.parse(info.toJson())!!
        assertEquals(info, back)
        assertEquals(listOf(3, 7), back.tried)
        assertEquals("第02集", back.displayName)
        assertEquals(1, back.order)
        assertEquals("932037", back.showKey)
    }

    @Test
    fun movieWithoutEpisodesOrPoster() {
        val movie = page.copy(episodes = emptyList(), poster = null, vodId = null, nextUrl = null, prevUrl = null)
        val back = DownloadInfo.parse(DownloadInfo.of(movie, 1, emptyList()).toJson())!!
        assertEquals("正片", back.displayName)
        assertNull(back.poster)
        assertNull(back.vodId)
        assertEquals(Int.MAX_VALUE, back.order)
        assertEquals("兩京十五日", back.showKey)
    }

    @Test
    fun badDataIsIgnored() {
        assertNull(DownloadInfo.parse(null))
        assertNull(DownloadInfo.parse(ByteArray(0)))
        assertNull(DownloadInfo.parse("not json".toByteArray()))
    }

    @Test
    fun offlinePageKeepsOnlyAvailableNeighbours() {
        val info = DownloadInfo.of(page, 7, emptyList())
        val offline = info.toWatchPage { it.endsWith("a3") } // only episode 3 is downloaded
        assertEquals("https://gmtv.app/watch/a3", offline.nextUrl)
        assertNull(offline.prevUrl)
        assertEquals("第02集", offline.episodeName)
        assertEquals(info.url, offline.url)
    }

    @Test
    fun exportFileNames() {
        val ep = DownloadInfo.of(page, 7, emptyList())
        assertEquals("兩京十五日 第02集.mp4", ExportService.fileName(ep))
        val movie = DownloadInfo.of(page.copy(title = "沙丘：第二部", episodes = emptyList()), 1, emptyList())
        assertEquals("沙丘：第二部.mp4", ExportService.fileName(movie)) // full-width colon is fine in file names
        val odd = DownloadInfo.of(page.copy(title = "a/b\\c?<d>|\"e\"*", episodes = emptyList()), 1, emptyList())
        assertEquals("a_b_c__d___e__.mp4", ExportService.fileName(odd))
        assertEquals("Gimy.mp4", ExportService.fileName(DownloadInfo.of(page.copy(title = "  ", episodes = emptyList()), 1, emptyList())))
    }

    @Test
    fun lineOrderPrefersDirectLinesThenUntried() {
        val lines = listOf(
            Line(0, 10, 1, "https://cdn.yzzy30-play.com/a/index.m3u8"),   // direct, has ads
            Line(1, 11, 1, "qsvip-abc"),                                   // parse line
            Line(2, 12, 1, "https://svip.jijiplay6.com/a/index.m3u8"),     // direct, ad-free
            Line(3, 13, 1, "NS4K-xyz"),                                    // not supported
        )
        assertEquals(listOf(2, 0, 1), DownloadInfo.lineOrder(lines, preferredSid = null, adFilter = true))
        assertEquals(listOf(0, 2, 1), DownloadInfo.lineOrder(lines, preferredSid = null, adFilter = false))
        // The user's line first among direct lines.
        assertEquals(listOf(0, 2, 1), DownloadInfo.lineOrder(lines, preferredSid = 10, adFilter = true))
        // A retry tries the other lines first.
        assertEquals(listOf(0, 1, 2), DownloadInfo.lineOrder(lines, preferredSid = null, adFilter = true, exclude = listOf(12)))
    }
}
