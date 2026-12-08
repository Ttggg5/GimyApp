package app.gimy.tv.download

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.test.core.app.ApplicationProvider
import app.gimy.tv.player.Episode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The whole offline path against a local HLS server: download (the ad block
 * is neither stored nor fetched), then read everything back with no network.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadFlowTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var server: ServerSocket
    private val requested = CopyOnWriteArrayList<String>()
    private val segment = ByteArray(2048) { (it % 251).toByte() }

    private val media = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n#EXT-X-MEDIA-SEQUENCE:0\n")
        for (i in 0 until 5) append("#EXTINF:10.0,\nseg$i.ts\n")
        append("#EXT-X-DISCONTINUITY\n#EXTINF:4.0,\n/ad/ad0.ts\n#EXTINF:4.0,\n/ad/ad1.ts\n#EXT-X-DISCONTINUITY\n")
        for (i in 5 until 10) append("#EXTINF:10.0,\nseg$i.ts\n")
        append("#EXT-X-ENDLIST\n")
    }

    @Before
    fun setUp() {
        server = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { sk ->
                        val input = sk.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val path = input.readLine()?.split(' ')?.getOrNull(1)?.substringBefore('?') ?: return@use
                        while (input.readLine()?.isNotEmpty() == true) Unit // headers
                        requested += path
                        val body = when {
                            path == "/show/master.m3u8" -> "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\nmedia.m3u8\n".toByteArray()
                            path == "/show/media.m3u8" -> media.toByteArray()
                            path.endsWith(".ts") -> segment
                            else -> null
                        }
                        val out = sk.getOutputStream()
                        val head = if (body == null) "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        else "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        out.write(head.toByteArray())
                        body?.let { out.write(it) }
                        out.flush()
                    }
                }
            }
        }
    }

    @After
    fun tearDown() = server.close()

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 30_000
        while (!check()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out: $what")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
        }
    }

    private fun readAll(factory: DataSource.Factory, uri: String): ByteArray {
        val ds = factory.createDataSource()
        ds.open(DataSpec(Uri.parse(uri)))
        try {
            return DataSourceUtil.readToEnd(ds)
        } finally {
            ds.close()
        }
    }

    private fun get(url: String, range: String? = null): Pair<Int, ByteArray> {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        if (range != null) c.setRequestProperty("Range", range)
        return try {
            val code = c.responseCode
            code to ((if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            c.disconnect()
        }
    }

    @Test
    fun phoneStreamRewritesEveryLink() {
        val text = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXT-X-MAP:URI=\"/init.mp4\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1\n720p/index.m3u8\n#EXTINF:4.0,\nhttps://cdn.example.com/a/seg1.ts?h=1\n"
        val out = app.gimy.tv.cast.PhoneStream.rewrite(text, "https://host.example.com/v/master.m3u8", "/g/T").lines()
        fun dec(link: String) = String(android.util.Base64.decode(link.substringAfterLast('/').substringBefore('.'), android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING))
        val key = Regex("URI=\"([^\"]+)\"").find(out[1])!!.groupValues[1]
        assertTrue(key.startsWith("/g/T/c/s/") && key.endsWith(".bin"))
        assertEquals("https://host.example.com/v/key.bin", dec(key))
        assertEquals("https://host.example.com/init.mp4", dec(Regex("URI=\"([^\"]+)\"").find(out[2])!!.groupValues[1]))
        assertTrue(out[4].startsWith("/g/T/c/p/")) // variant playlist
        assertEquals("https://host.example.com/v/720p/index.m3u8", dec(out[4]))
        assertTrue(out[6].startsWith("/g/T/c/s/") && out[6].endsWith(".ts"))
        assertEquals("https://cdn.example.com/a/seg1.ts?h=1", dec(out[6]))
        assertEquals("#EXTINF:4.0,", out[5])
    }

    @Test
    fun downloadSkipsAdsAndPlaysOffline() {
        val base = "http://127.0.0.1:${server.localPort}/show/"
        val manager = Downloads.manager(ctx)
        manager.requirements = Requirements(0)
        manager.resumeDownloads() // done by the download service when it starts
        val info = DownloadInfo(
            url = "https://gmtv.app/watch/ep1", title = "測試劇", episodeName = "第01集", poster = null, vodId = 1L,
            episodes = listOf(Episode("第01集", "https://gmtv.app/watch/ep1", true)),
            nextUrl = null, prevUrl = null, sid = 1, tried = listOf(1), addedAt = 1L,
        )
        Downloads.enqueue(ctx, info, base + "master.m3u8")
        waitFor("download completed") { Downloads.get(ctx, info.url)?.state == Download.STATE_COMPLETED }

        val d = Downloads.completed(ctx, info.url)
        assertNotNull(d)
        assertEquals("第01集", Downloads.info(d!!)?.displayName)
        assertEquals(10, requested.count { it.startsWith("/show/seg") })
        assertTrue("ad segments were downloaded: $requested", requested.none { it.startsWith("/ad/") })
        assertTrue(Downloads.statusText(ctx, d).startsWith("已下載"))

        // Offline: the network is gone; everything comes from the download.
        server.close()
        val offline = Downloads.playerDataSource(ctx, androidx.media3.datasource.DefaultHttpDataSource.Factory()) // server is closed
        val playlist = String(readAll(offline, base + "media.m3u8"))
        assertFalse("stored playlist still has the ads", "/ad/" in playlist)
        assertEquals(10, playlist.lines().count { it.endsWith(".ts") })
        assertTrue(readAll(offline, base + "master.m3u8").isNotEmpty())
        assertTrue(segment.contentEquals(readAll(offline, base + "seg7.ts")))
        assertTrue(Downloads.usedBytes(ctx) >= 10L * segment.size)

        // Cast: the phone serves the stored copy to a TV on the local network.
        val source = app.gimy.tv.cast.PhoneStream.start(ctx, "127.0.0.1")
        try {
            assertNull(app.gimy.tv.cast.PhoneStream.lookup(source, "https://gmtv.app/watch/not-downloaded"))
            val remote = app.gimy.tv.cast.PhoneStream.lookup(source, info.url)!!
            assertEquals("第01集", remote.info.displayName)
            val master = String(get(remote.streamUrl).second)
            val mediaLink = master.lines().first { it.isNotBlank() && !it.startsWith("#") }
            val mediaUrl = java.net.URI(remote.streamUrl).resolve(mediaLink).toString()
            val tvPlaylist = String(get(mediaUrl).second)
            val segs = tvPlaylist.lines().filter { it.isNotBlank() && !it.startsWith("#") }
            assertEquals(10, segs.size)
            assertTrue(segs.all { it.startsWith("/g/") && it.endsWith(".ts") })
            val seg = java.net.URI(remote.streamUrl).resolve(segs[7]).toString()
            assertTrue(segment.contentEquals(get(seg).second))
            val (code, part) = get(seg, range = "bytes=100-199")
            assertEquals(206, code)
            assertTrue(segment.copyOfRange(100, 200).contentEquals(part))
            // Wrong secret: nothing.
            assertEquals(404, get(source.substringBeforeLast('/') + "/wrong/lookup?url=x").first)
        } finally {
            app.gimy.tv.cast.PhoneStream.stop()
        }

        Downloads.remove(ctx, info.url)
        waitFor("download removed") { Downloads.get(ctx, info.url) == null }
        assertNull(Downloads.completed(ctx, info.url))
        assertTrue(Downloads.all(ctx).isEmpty())
    }
}
