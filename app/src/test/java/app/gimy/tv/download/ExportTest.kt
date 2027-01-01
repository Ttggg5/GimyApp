package app.gimy.tv.download

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.test.core.app.ApplicationProvider
import app.gimy.tv.player.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread

/**
 * MP4 export of streams like the real ones (MPEG-TS, H.264 + AAC), made with
 * ffmpeg: app/src/test/resources/export. Parts of 4 s: a (160x90, 44.1 kHz),
 * res (320x180), rate (48 kHz), na (picture only), ac3.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ExportTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()

    private fun res(name: String) = javaClass.classLoader!!.getResource("export/$name")!!

    /** Remuxes a playlist straight from the test files. */
    private fun remux(name: String): File {
        val out = File.createTempFile(name, ".mp4")
        Mp4Remuxer({ FileDataSource() }).remux(Uri.fromFile(File(res("$name.m3u8").toURI())), out)
        return out
    }

    private class Mp4(val videoFrames: Int, val audioSeconds: Double, val videoSeconds: Double)

    /** Reads the MP4 back with the player's own extractor. */
    private fun read(file: File): Mp4 {
        val times = HashMap<Int, MutableList<Long>>()
        val types = HashMap<Int, Int>()
        val extractor = Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                types[id] = type
                return object : TrackOutput {
                    override fun format(format: androidx.media3.common.Format) = Unit
                    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) =
                        input.read(ByteArray(length), 0, length)
                    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        times.getOrPut(id) { ArrayList() } += timeUs
                    }
                }
            }
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        val raf = RandomAccessFile(file, "r")
        var input = DefaultExtractorInput({ b, o, l -> raf.read(b, o, l) }, 0, raf.length())
        val holder = PositionHolder()
        while (true) {
            val r = extractor.read(input, holder)
            if (r == Extractor.RESULT_END_OF_INPUT) break
            if (r == Extractor.RESULT_SEEK) {
                raf.seek(holder.position)
                input = DefaultExtractorInput({ b, o, l -> raf.read(b, o, l) }, holder.position, raf.length())
            }
        }
        raf.close()
        fun of(type: Int) = types.filterValues { it == type }.keys.firstOrNull()?.let { times[it] }.orEmpty()
        fun seconds(t: List<Long>) = if (t.isEmpty()) 0.0 else (t.max() - t.min()) / 1e6
        val video = of(C.TRACK_TYPE_VIDEO)
        return Mp4(video.size, seconds(of(C.TRACK_TYPE_AUDIO)), seconds(video))
    }

    private fun check(name: String, frames: Int, videoSeconds: Double, audioSeconds: Double) {
        val mp4 = read(remux(name))
        assertEquals("$name frames", frames, mp4.videoFrames)
        assertEquals("$name video", videoSeconds, mp4.videoSeconds, 0.2)
        assertEquals("$name audio", audioSeconds, mp4.audioSeconds, 0.2)
    }

    // 100 frames per part; the TS reader (like the player) does not emit a part's last one (40 ms).
    @Test fun twoPartsKeepTheirFrames() = check("index", 198, 8.0, 8.0)

    /** The export failed here before (ERROR_CODE_FAILED_RUNTIME_CHECK): a part with another resolution. */
    @Test fun anotherResolutionIsKept() = check("v_res", 198, 8.0, 8.0)

    @Test fun aPartWithoutSoundIsKept() = check("v_noaudio_part", 198, 8.0, 4.0)

    /** Sound in another format (an inserted ad): that short part is left out. */
    @Test fun aShortPartWithOtherSoundIsLeftOut() = check("v_rate", 99, 4.0, 4.0)

    /** Sound the MP4 writer cannot take is said at once, not after writing a broken file. */
    @Test
    fun unsupportedSoundSaysSo() {
        val e = runCatching { remux("ac3") }.exceptionOrNull()
        assertTrue("$e", e is Mp4Remuxer.Unsupported && "AC3" in e.message!!)
    }

    @Test fun aShortAc3PartIsLeftOut() = check("v_ac3", 99, 4.0, 4.0)

    /** Download, then the export service, as on the phone. */
    @Test
    fun serviceExportsADownload() {
        val server = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use { sk ->
                        val input = sk.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                        while (input.readLine()?.isNotEmpty() == true) Unit
                        val body = res(path.removePrefix("/")).readBytes()
                        sk.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                    }
                }
            }
        }
        fun waitFor(what: String, done: () -> Boolean) {
            val until = System.currentTimeMillis() + 40_000
            while (!done()) {
                if (System.currentTimeMillis() > until) throw AssertionError("timed out: $what")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                Thread.sleep(20)
            }
        }
        val manager = Downloads.manager(ctx)
        manager.requirements = Requirements(0)
        manager.resumeDownloads()
        val url = "https://gimy.as/watch/ep1"
        val info = DownloadInfo(url, "測試劇", "第1集", null, 1L, listOf(Episode("第1集", url, true)), null, null, 1, listOf(1), 1L)
        Downloads.enqueue(ctx, info, "http://127.0.0.1:${server.localPort}/v_res.m3u8")
        waitFor("download") { Downloads.get(ctx, url)?.state == Download.STATE_COMPLETED }
        server.close() // the export reads only the download

        ExportService.progress[url] = -1
        val intent = Intent(ctx, ExportService::class.java).putStringArrayListExtra("ids", arrayListOf(url))
        val c = Robolectric.buildService(ExportService::class.java, intent).create().startCommand(0, 1)
        waitFor("export") { ExportService.progress.isEmpty() }
        shadowOf(Looper.getMainLooper()).idle()
        val toast = ShadowToast.getTextOfLatestToast()
        assertTrue(toast, toast.startsWith("已匯出「測試劇.mp4」"))
        c.destroy()
    }
}
