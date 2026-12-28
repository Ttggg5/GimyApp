package app.gimy.tv.sync

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.gimy.tv.browse.Favorite
import app.gimy.tv.browse.FavoriteStore
import app.gimy.tv.cast.CastClient
import app.gimy.tv.cast.CastDevice
import app.gimy.tv.cast.CastServer
import app.gimy.tv.player.Episode
import app.gimy.tv.player.PlaybackStore
import app.gimy.tv.player.WatchPage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Callable
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
class SyncTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun url(vod: Long) = "https://gimy.as/watch/v$vod"

    private fun page(vod: Long, title: String) = WatchPage(
        url = url(vod), title = title, pk = "", vodId = vod, poster = null,
        episodes = listOf(Episode("第1集", url(vod), true)), nextUrl = null, prevUrl = null,
    )

    /** Empties the stores: "the other device". */
    private fun wipe() {
        ctx.getSharedPreferences("favorites", 0).edit().clear().commit()
        ctx.getSharedPreferences("playback", 0).edit().clear().commit()
    }

    private fun tick() = Thread.sleep(3)

    @Test
    fun newestActionWinsIncludingRemovals() {
        val favorites = FavoriteStore(ctx)
        val playback = PlaybackStore(ctx)

        // TV: has A (favourite) and B (watched, half way).
        favorites.add(Favorite("1", "甲", url(1), null, "", System.currentTimeMillis()))
        playback.recordWatch(page(2, "乙"))
        playback.savePosition(url(2), 100_000, 3_000_000)
        val tv = SyncData.export(ctx)

        // Phone: has C, and later removes A (which it got by an earlier sync) and finishes B.
        wipe()
        tick()
        favorites.add(Favorite("3", "丙 中文很長的片名", url(3), null, "", System.currentTimeMillis()))
        assertTrue(SyncData.merge(ctx, tv))
        assertEquals(listOf("3", "1"), favorites.list().map { it.key })
        assertEquals(100_000L, playback.position(url(2)))
        tick()
        favorites.remove("1")
        playback.clearPosition(url(2))
        playback.removeHistory(2)

        // The TV's old copy does not bring them back.
        SyncData.merge(ctx, tv)
        assertEquals(listOf("3"), favorites.list().map { it.key })
        assertTrue(playback.history().isEmpty())
        assertEquals(0L, playback.position(url(2)))
        val phone = SyncData.export(ctx)

        // Back on the TV: the removals arrive there too.
        wipe()
        SyncData.merge(ctx, tv)
        SyncData.merge(ctx, phone)
        assertEquals(listOf("3"), favorites.list().map { it.key })
        assertTrue(playback.history().isEmpty())
        assertEquals(0L, playback.position(url(2)))
        assertEquals("nothing new", false, SyncData.merge(ctx, phone))

        // Added again after the removal: it stays.
        tick()
        favorites.add(Favorite("1", "甲", url(1), null, "", System.currentTimeMillis()))
        SyncData.merge(ctx, phone)
        assertEquals(listOf("1", "3"), favorites.list().map { it.key })
    }

    @Test
    fun onlyAnAllowedPhoneGetsData() {
        FavoriteStore(ctx).add(Favorite("1", "很私人的片", url(1), null, "", 5))
        val server = CastServer(ctx) { _, _, _ -> }
        server.onSync = { SyncHost.handle(ctx, it, screen = null) }
        server.start(announce = false)
        val tv = CastDevice("tv", "127.0.0.1", server.port)
        val pool = Executors.newSingleThreadExecutor()
        fun send(body: JSONObject): Pair<Int, JSONObject> {
            val f = pool.submit(Callable { CastClient.sync(tv, body) })
            while (!f.isDone) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            return f.get()
        }
        try {
            val key = "0123456789abcdef0123456789abcdef"
            val stranger = send(JSONObject().put("key", key).put("name", "陌生手機").put("data", JSONObject()))
            assertEquals(403, stranger.first)
            assertNull(stranger.second.optJSONObject("data"))

            // The TV's user allowed this phone.
            ctx.getSharedPreferences("sync_allowed", 0).edit().putString(key, "我的手機").commit()
            assertEquals(400, send(JSONObject().put("key", key)).first) // "send your data"
            val mine = JSONObject().put("favorites", org.json.JSONArray().put(
                JSONObject().put("key", "2").put("title", "手機上加的中文片名").put("url", url(2)).put("t", 9)))
            val ok = send(JSONObject().put("key", key).put("data", mine))
            assertEquals(200, ok.first)
            assertEquals(2, ok.second.getJSONObject("data").getJSONArray("favorites").length())
            assertEquals("手機上加的中文片名", FavoriteStore(ctx).list().first().title)

            SyncHost.forgetAll(ctx)
            assertEquals(403, send(JSONObject().put("key", key)).first)
        } finally {
            server.stop()
            pool.shutdownNow()
        }
    }
}
