package app.gimy.tv.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AdSkippingDataSourceTest {

    private val playlist = javaClass.classLoader!!.getResource("gmtv/m3u8_media_modujx_with_ads.m3u8")!!.readBytes()

    private fun readAll(on: Boolean, url: String, reported: MutableList<Int> = mutableListOf()): String {
        val ds = AdSkippingDataSource(ByteArrayDataSource(playlist), { on }) { n, _ -> reported += n }
        ds.open(DataSpec(Uri.parse(url)))
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        ds.close()
        return out.toString("UTF-8")
    }

    @Test
    fun filtersPlaylistsWhenOn() {
        val reported = mutableListOf<Int>()
        val text = readAll(true, "https://play.modujx17.com/20260723/wsxvd0K3/2322kb/hls/index.m3u8", reported)
        assertFalse(text.contains("/20261119/scO5af3x/"))
        assertEquals(listOf(12), reported)
    }

    @Test
    fun passesThroughWhenOff() {
        assertEquals(String(playlist), readAll(false, "https://play.modujx17.com/x/index.m3u8"))
    }

    @Test
    fun segmentsAreNotTouched() {
        // Same bytes requested as a .ts segment: passed through unchanged.
        assertTrue(readAll(true, "https://bf.modujx17.com/x/a.ts").contains("/20261119/scO5af3x/"))
    }
}
