package app.gimy.tv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.gimy.tv.browse.FavoriteStore
import app.gimy.tv.download.DownloadInfo
import app.gimy.tv.download.Downloads
import app.gimy.tv.player.GmtvClient
import app.gimy.tv.player.PlaybackStore
import app.gimy.tv.player.WatchPage
import java.util.concurrent.Executors

/**
 * Moves what is saved on the device from gmtv.app to gimy.as. Every /watch/
 * code changed, but the video ids did not: favourites point to the show's
 * page by id; for watch history and downloads the show's new episode list is
 * read and matched by episode name. Runs in the background when the app
 * opens; anything that fails (no network) is tried again next time.
 */
@OptIn(UnstableApi::class)
object SiteMigration {
    private val io = Executors.newSingleThreadExecutor()

    /** An episode saved with an old address. */
    data class Saved(val vodId: Long, val episodeName: String, val url: String)

    fun start(context: Context) {
        val app = context.applicationContext
        io.execute {
            runCatching {
                SiteAliases.load(app)
                val client = GmtvClient(AppUa.get(app))
                run(app, downloads(app)) { client.fetchPage(it) }
            }
        }
    }

    private fun downloads(context: Context): List<DownloadInfo> =
        // Only when something was ever downloaded (opening the store is not free).
        if (!java.io.File(context.filesDir, "downloads").exists()) emptyList()
        else Downloads.all(context).mapNotNull { DownloadInfo.parse(it.request.data) }

    /** Blocking. [fetch] reads a show's page. */
    fun run(context: Context, downloads: List<DownloadInfo>, fetch: (String) -> WatchPage) {
        SiteAliases.load(context)
        val favorites = FavoriteStore(context)
        favorites.list().filter { Site.isOld(it.url) }.forEach { f ->
            f.key.toLongOrNull()?.let { favorites.rebase(f.key, Site.vodPage(it)) }
        }

        val store = PlaybackStore(context)
        val saved = ArrayList<Saved>()
        store.history().filter { Site.isOld(it.episodeUrl) }.forEach { saved += Saved(it.vodId, it.episodeName, it.episodeUrl) }
        downloads.forEach { d ->
            val vod = d.vodId ?: return@forEach
            if (Site.isOld(d.url)) saved += Saved(vod, d.episodeName, d.url)
            d.episodes.filter { Site.isOld(it.url) }.forEach { saved += Saved(vod, it.name, it.url) }
        }

        for ((vod, list) in saved.filter { SiteAliases.current(it.url) == it.url }.groupBy { it.vodId }) {
            val page = runCatching { fetch(Site.vodPage(vod)) }.getOrNull() ?: continue
            if (page.vodId != null && page.vodId != vod) continue
            val aliases = list.mapNotNull { s -> match(page, s.episodeName)?.let { s.url to it } }.toMap()
            SiteAliases.add(context, aliases)
        }
        // History and positions follow the aliases found (now or in an earlier run).
        store.rebase { SiteAliases.current(it) }
    }

    /** The new address of the episode called [name]; a film without an episode list is the page itself. */
    private fun match(page: WatchPage, name: String): String? {
        if (page.episodes.isEmpty()) return page.url
        fun key(s: String) = Regex("\\d+").find(s)?.value?.toIntOrNull()
        return page.episodes.firstOrNull { it.name == name }?.url
            ?: key(name)?.let { n -> page.episodes.filter { key(it.name) == n }.singleOrNull()?.url } // 第01集 = 第1集
            ?: page.episodes.singleOrNull()?.url
    }
}
