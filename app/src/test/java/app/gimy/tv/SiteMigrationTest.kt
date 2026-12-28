package app.gimy.tv

import androidx.test.core.app.ApplicationProvider
import app.gimy.tv.browse.Favorite
import app.gimy.tv.browse.FavoriteStore
import app.gimy.tv.download.DownloadInfo
import app.gimy.tv.player.Episode
import app.gimy.tv.player.PlaybackStore
import app.gimy.tv.player.WatchPage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Saved favourites, history, positions and downloads move to the new domain. */
@RunWith(RobolectricTestRunner::class)
class SiteMigrationTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun old(n: Int) = "https://gmtv.app/watch/old$n"
    private fun new(n: Int) = "https://gimy.as/watch/new$n"

    private fun page(base: (Int) -> String, names: List<String>, at: Int) = WatchPage(
        url = base(at), title = "劇", pk = "", vodId = 7L, poster = null,
        episodes = names.mapIndexed { i, name -> Episode(name, base(i + 1), i + 1 == at) },
        nextUrl = null, prevUrl = null,
    )

    @Test
    fun savedDataMovesByVideoIdAndEpisodeName() {
        val names = listOf("第01集", "第02集", "第03集")
        val store = PlaybackStore(ctx)
        store.recordWatch(page(::old, names, 2))
        store.savePosition(old(2), 100_000, 2_000_000)
        FavoriteStore(ctx).add(Favorite("7", "劇", old(1), null, "", 1))
        val download = DownloadInfo.of(page(::old, names, 3), 1, emptyList())

        // No network: favourites move (by id); the rest waits for the next start.
        SiteMigration.run(ctx, listOf(download)) { error("offline") }
        assertEquals("https://gimy.as/vod/7.html", FavoriteStore(ctx).list().single().url)
        assertEquals(old(2), store.history().single().episodeUrl)

        val fetched = mutableListOf<String>()
        // The new site spells the names a little differently.
        SiteMigration.run(ctx, listOf(download)) { fetched += it; page(::new, listOf("第1集", "第2集", "第3集"), 1) }
        assertEquals(listOf("https://gimy.as/vod/7.html"), fetched)
        assertEquals(new(2), store.history().single().episodeUrl)
        assertEquals(100_000L, store.position(new(2)))
        assertEquals(0L, store.position(old(2)))

        // The download keeps its id but reads as the new episode.
        assertEquals(new(3), SiteAliases.current(old(3)))
        assertEquals(old(3), SiteAliases.old(new(3)))
        val moved = download.rebased { SiteAliases.current(it) }
        assertEquals(new(3), moved.url)
        assertEquals(listOf(new(1), new(2), new(3)), moved.episodes.map { it.url })

        // Nothing old left to look up.
        SiteMigration.run(ctx, listOf(download)) { error("not needed: $it") }
    }
}
