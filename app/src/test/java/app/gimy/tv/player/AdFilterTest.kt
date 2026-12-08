package app.gimy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdFilterTest {

    private fun res(name: String) = javaClass.classLoader!!.getResource("gmtv/$name")!!.readText(Charsets.UTF_8)

    private fun durations(m3u8: String) =
        m3u8.lines().filter { it.startsWith("#EXTINF") }.map { it.substringAfter(':').substringBefore(',').toDouble() }

    @Test
    fun modujxAdsRemoved() {
        val src = res("m3u8_media_modujx_with_ads.m3u8")
        val r = AdFilter.filter(src, "https://play.modujx17.com/20260723/wsxvd0K3/2322kb/hls/index.m3u8")
        assertEquals(12, r.removedSegments)                 // two ads of 6 segments
        assertEquals(35.28, r.removedSeconds, 0.01)         // 2 × 17.64 s
        assertFalse(r.text.contains("/20261119/scO5af3x/"))
        assertEquals(durations(src).size - 12, durations(r.text).size)
        assertTrue(r.text.trimEnd().endsWith("#EXT-X-ENDLIST"))
        // No doubled or dangling discontinuities.
        assertFalse(r.text.contains("#EXT-X-DISCONTINUITY\n#EXT-X-DISCONTINUITY"))
        assertFalse(Regex("#EXT-X-DISCONTINUITY\\n(#EXT-X-KEY[^\\n]*\\n)?#EXT-X-ENDLIST").containsMatchIn(r.text))
        // Every remaining segment is the show itself.
        r.text.lines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach {
            assertTrue(it, it.startsWith("https://bf.modujx17.com/20260723/wsxvd0K3/"))
        }
    }

    @Test
    fun playlistsWithoutAdsUnchanged() {
        val qs = res("m3u8_media_qsvip.m3u8")
        assertEquals(qs, AdFilter.filter(qs, "https://aws.shenhua7.vip/data/telegram/x.m3u8").text)
        val master = res("m3u8_master_dytt.m3u8") // master playlist: not touched
        assertEquals(master, AdFilter.filter(master, "https://vip.dytt-kan.com/a/index.m3u8").text)
    }

    private fun playlist(blocks: List<List<Double>>, dir: (Int) -> String = { "seg" }): String {
        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n")
        var n = 0
        blocks.forEachIndexed { b, segs ->
            if (b > 0) sb.append("#EXT-X-DISCONTINUITY\n")
            segs.forEach { sb.append("#EXTINF:$it,\n${dir(b)}/${n++}.ts\n") }
        }
        return sb.append("#EXT-X-ENDLIST\n").toString()
    }

    @Test
    fun dyttShortBlockBetweenShowPartsRemoved() {
        val show = List(150) { 6.0 }                  // 15 min
        val ad = listOf(6.0, 6.0, 7.07)               // 19.07 s
        val src = playlist(listOf(show, ad, show))
        val r = AdFilter.filter(src, "https://vip.dytt-kan.com/20261120/x/3000k/hls/mixed.m3u8")
        assertEquals(3, r.removedSegments)
        assertEquals(19.07, r.removedSeconds, 0.01)
    }

    @Test
    fun sameBlocksOnOtherHostsKept() {
        // Only dytt / yzzy use the duration rule: elsewhere a short block is kept.
        val src = playlist(listOf(List(150) { 6.0 }, listOf(6.0, 6.0, 7.07), List(150) { 6.0 }))
        assertEquals(0, AdFilter.filter(src, "https://svip.jijiplay6.com/a/index.m3u8").removedSegments)
    }

    @Test
    fun discontinuityEveryFewSegmentsKept() {
        // czzyplay / ryplay style: a discontinuity every 5 segments is not an ad.
        val src = playlist(List(40) { List(5) { 4.0 } })
        val r = AdFilter.filter(src, "https://cdn.yzzy30-play.com/a/index.m3u8")
        assertEquals(0, r.removedSegments)
        assertEquals(src, r.text)
    }

    @Test
    fun neverRemovesMuchOfTheShow() {
        // A short "episode" whose other-directory block would be > 10 %: keep it all.
        val src = playlist(listOf(List(10) { 6.0 }, List(4) { 6.0 }, List(10) { 6.0 })) { if (it == 1) "other" else "main" }
        assertEquals(0, AdFilter.filter(src, "https://play.modujx17.com/a/index.m3u8").removedSegments)
    }

    @Test
    fun lineOrderPrefersAdFree() {
        val lines = listOf(
            Line(0, 3, 1, "https://vip.dytt-kan.com/a/index.m3u8"),
            Line(1, 2, 1, "qsvip-abc"),
            Line(2, 7, 1, "https://svip.jijiplay6.com/b/index.m3u8"),
            Line(3, 9, 1, "https://play.modujx17.com/c/index.m3u8"),
        )
        assertEquals(listOf(2, 1, 0, 3), AdFilter.order(lines))
        assertEquals(0, AdFilter.rank(lines[2]))
        assertEquals(2, AdFilter.rank(lines[0]))
    }
}
