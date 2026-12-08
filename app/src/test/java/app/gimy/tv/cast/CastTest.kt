package app.gimy.tv.cast

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Phone (CastClient) and TV (CastServer) talking over a real socket. */
@RunWith(RobolectricTestRunner::class)
class CastTest {
    private val played = mutableListOf<Pair<String, Long>>()
    private val sources = mutableListOf<String?>()
    private lateinit var server: CastServer
    private lateinit var device: CastDevice
    private val pool = Executors.newSingleThreadExecutor()

    private class FakePlayer : RemotePlayer {
        val calls = mutableListOf<String>()
        override fun remoteStatus() = JSONObject().put("active", true).put("title", "兩京十五日").put("position", 1234L)
        override fun remoteControl(action: String, value: Long) { calls += "$action:$value" }
        override fun remoteLoad(url: String, positionMs: Long, source: String?) { calls += "load:$url:$positionMs:$source" }
    }

    @Before
    fun setUp() {
        server = CastServer(ApplicationProvider.getApplicationContext()) { url, pos, source -> played += url to pos; sources += source }
        server.start(announce = false)
        device = CastDevice("test", "127.0.0.1", server.port)
    }

    @After
    fun tearDown() {
        CastServer.player = null
        server.stop()
        pool.shutdownNow()
    }

    /** Runs a client call off the main thread while the (paused) main looper keeps running. */
    private fun <T> call(block: () -> T): T {
        val f = pool.submit(Callable { block() })
        val looper = shadowOf(Looper.getMainLooper())
        while (!f.isDone) {
            looper.idle()
            Thread.sleep(5)
        }
        return f.get()
    }

    @Test
    fun playStartsThePlayerWhenNoneIsOpen() {
        call { CastClient.play(device, "https://gmtv.app/watch/RPfNj5LuiNO", 61_000) }
        assertEquals(listOf("https://gmtv.app/watch/RPfNj5LuiNO" to 61_000L), played)
        assertEquals(listOf<String?>(null), sources)
    }

    /** A downloaded episode: the phone's local address is passed on; anything else is dropped. */
    @Test
    fun playPassesOnlyLocalPhoneSources() {
        call { CastClient.play(device, "https://gmtv.app/watch/a", 0, "http://192.168.1.23:40123/g/tok") }
        call { CastClient.play(device, "https://gmtv.app/watch/b", 0, "http://8.8.8.8:80/g/tok") }
        call { CastClient.play(device, "https://gmtv.app/watch/c", 0, "file:///etc/passwd") }
        assertEquals(listOf("http://192.168.1.23:40123/g/tok", null, null), sources)
    }

    @Test
    fun openPlayerGetsLoadStatusAndControls() {
        val fake = FakePlayer()
        CastServer.player = fake
        call { CastClient.play(device, "https://gmtv.app/watch/x", 5) }
        val status = call { CastClient.status(device) }
        call { CastClient.control(device, "seek", -10_000) }
        call { CastClient.control(device, "toggle") }
        assertTrue(played.isEmpty())
        assertEquals("兩京十五日", status.optString("title"))
        assertEquals(1234L, status.optLong("position"))
        assertEquals(listOf("load:https://gmtv.app/watch/x:5:null", "seek:-10000", "toggle:0"), fake.calls)
        assertEquals("gimy-tv", call { CastClient.info(device) }.optString("app"))
    }

    @Test
    fun noPlayer() {
        assertFalse(call { CastClient.status(device) }.optBoolean("active", true))
        // Controls without a player are refused (HTTP 409).
        assertTrue(runCatching { call { CastClient.control(device, "toggle") } }.isFailure)
    }

    @Test
    fun localNetworkOnly() {
        assertTrue(CastServer.isLocal(InetAddress.getByName("192.168.1.20")))
        assertTrue(CastServer.isLocal(InetAddress.getByName("10.0.0.5")))
        assertTrue(CastServer.isLocal(InetAddress.getByName("127.0.0.1")))
        assertFalse(CastServer.isLocal(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun addresses() {
        assertEquals(CastDevice("192.168.1.20", "192.168.1.20", 8765), CastClient.parseAddress(" 192.168.1.20 "))
        assertEquals(9000, CastClient.parseAddress("http://192.168.1.20:9000/")!!.port)
        assertNull(CastClient.parseAddress(""))
        assertNull(CastClient.parseAddress("192.168.1.20:99999"))
    }
}
