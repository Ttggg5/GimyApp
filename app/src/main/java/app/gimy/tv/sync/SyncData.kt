package app.gimy.tv.sync

import android.content.Context
import app.gimy.tv.SiteAliases
import app.gimy.tv.browse.Favorite
import app.gimy.tv.browse.FavoriteStore
import app.gimy.tv.player.HistoryEntry
import app.gimy.tv.player.PlaybackStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * What phone and TV keep the same: favourites, watch history and resume
 * positions. Merging is symmetric: for each show (or episode position) the
 * newest action wins, and a removal is an action too.
 */
object SyncData {

    fun export(context: Context): JSONObject {
        val favorites = FavoriteStore(context)
        val playback = PlaybackStore(context)
        return JSONObject()
            .put("favorites", JSONArray().apply {
                favorites.list().forEach {
                    put(JSONObject().put("key", it.key).put("title", it.title).put("url", it.url)
                        .put("poster", it.poster ?: "").put("meta", it.meta).put("t", it.addedAt))
                }
            })
            .put("favoritesRemoved", times(favorites.removed()))
            .put("history", JSONArray().apply {
                playback.history().forEach {
                    put(JSONObject().put("vod", it.vodId).put("title", it.title).put("poster", it.poster ?: "")
                        .put("ep", it.episodeName).put("url", it.episodeUrl).put("t", it.updatedAt))
                }
            })
            .put("historyRemoved", times(playback.removedHistory()))
            .put("positions", JSONObject().apply { playback.positions().forEach { (url, v) -> put(url, v) } })
    }

    /** Merges the other device's [data] into this one. True when something changed here. */
    fun merge(context: Context, data: JSONObject): Boolean {
        SiteAliases.load(context)
        val before = export(context).toString()

        // Favourites
        val favorites = FavoriteStore(context)
        val removed = newest(favorites.removed(), times(data.optJSONObject("favoritesRemoved")))
        val items = (favorites.list() + objects(data.optJSONArray("favorites")).mapNotNull { o ->
            val key = o.optString("key")
            val url = o.optString("url")
            if (key.isBlank() || !web(url)) null
            else Favorite(key, o.optString("title"), url, o.optString("poster").takeIf(::web), o.optString("meta"), o.optLong("t"))
        }).groupBy { it.key }.values.map { same -> same.maxByOrNull { it.addedAt }!! }
            .filter { it.addedAt > (removed[it.key] ?: -1L) }
            .sortedByDescending { it.addedAt }
        favorites.replaceAll(items, removed)

        // History and positions
        val playback = PlaybackStore(context)
        val gone = newest(playback.removedHistory(), times(data.optJSONObject("historyRemoved")))
        val history = (playback.history() + objects(data.optJSONArray("history")).mapNotNull { o ->
            val url = o.optString("url")
            if (!web(url)) null
            else HistoryEntry(o.optLong("vod"), o.optString("title"), o.optString("poster").takeIf(::web), o.optString("ep"),
                SiteAliases.current(url), o.optLong("t"))
        }).groupBy { it.vodId }.values.map { same -> same.maxByOrNull { it.updatedAt }!! }
            .filter { it.updatedAt > (gone[it.vodId.toString()] ?: -1L) }
            .sortedByDescending { it.updatedAt }
        val positions = HashMap(playback.positions())
        data.optJSONObject("positions")?.let { other ->
            other.keys().forEach { key ->
                val value = other.optString(key)
                val url = SiteAliases.current(key)
                if (web(url) && value.count { it == ',' } == 2 && at(value) > at(positions[url])) positions[url] = value
            }
        }
        playback.replaceSynced(history, gone, positions)

        return export(context).toString() != before
    }

    private fun at(position: String?) = position?.split(',')?.getOrNull(2)?.toLongOrNull() ?: -1L

    private fun web(url: String) = url.startsWith("https://") || url.startsWith("http://")

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    private fun times(o: JSONObject?): Map<String, Long> =
        if (o == null) emptyMap() else o.keys().asSequence().associateWith { o.optLong(it) }

    private fun times(m: Map<String, Long>) = JSONObject().apply { m.forEach { (k, v) -> put(k, v) } }

    private fun newest(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> =
        (a.keys + b.keys).associateWith { maxOf(a[it] ?: 0L, b[it] ?: 0L) }
}
