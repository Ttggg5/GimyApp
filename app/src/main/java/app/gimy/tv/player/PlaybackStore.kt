package app.gimy.tv.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A show the user has watched: the last episode played. */
data class HistoryEntry(
    val vodId: Long,
    val title: String,
    val poster: String?,
    val episodeName: String,
    val episodeUrl: String,
    val updatedAt: Long,
)

/** Resume positions per episode page and the preferred line (sid) per show. */
class PlaybackStore(context: Context) {

    private val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)

    companion object {
        private const val MAX_POSITIONS = 300
        private const val POS = "pos:"
        private const val LINE = "line:"
        private const val HISTORY = "history"
        private const val MAX_HISTORY = 60
    }

    /** Saved position in ms, or 0 when there is nothing worth resuming. */
    fun position(pageUrl: String): Long {
        val v = prefs.getString(POS + pageUrl, null) ?: return 0
        val parts = v.split(',')
        val pos = parts.getOrNull(0)?.toLongOrNull() ?: return 0
        val dur = parts.getOrNull(1)?.toLongOrNull() ?: 0
        if (pos < 15_000) return 0
        if (dur > 0 && pos > dur - 60_000) return 0 // (almost) finished
        return pos
    }

    fun savePosition(pageUrl: String, positionMs: Long, durationMs: Long) {
        if (positionMs < 15_000) return
        prefs.edit().putString(POS + pageUrl, "$positionMs,${durationMs.coerceAtLeast(0)},${System.currentTimeMillis()}").apply()
        prune()
    }

    fun clearPosition(pageUrl: String) {
        prefs.edit().remove(POS + pageUrl).apply()
    }

    fun preferredSid(vodId: Long?): Int? =
        vodId?.let { prefs.getInt(LINE + it, -1).takeIf { sid -> sid >= 0 } }

    fun savePreferredSid(vodId: Long?, sid: Int) {
        if (vodId != null) prefs.edit().putInt(LINE + vodId, sid).apply()
    }

    /** Most recent first. */
    fun history(): List<HistoryEntry> {
        val arr = try {
            JSONArray(prefs.getString(HISTORY, "[]"))
        } catch (e: Exception) {
            return emptyList()
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            HistoryEntry(
                vodId = o.optLong("vod"),
                title = o.optString("title"),
                poster = o.optString("poster").ifBlank { null },
                episodeName = o.optString("ep"),
                episodeUrl = o.optString("url"),
                updatedAt = o.optLong("t"),
            )
        }.filter { it.episodeUrl.isNotBlank() }
    }

    fun lastWatched(vodId: Long?): HistoryEntry? = vodId?.let { id -> history().firstOrNull { it.vodId == id } }

    fun recordWatch(page: WatchPage) {
        val id = page.vodId ?: return
        val entry = JSONObject()
            .put("vod", id)
            .put("title", page.title)
            .put("poster", page.poster ?: "")
            .put("ep", page.episodeName)
            .put("url", page.url)
            .put("t", System.currentTimeMillis())
        val out = JSONArray().put(entry)
        history().filter { it.vodId != id }.take(MAX_HISTORY - 1).forEach {
            out.put(
                JSONObject().put("vod", it.vodId).put("title", it.title).put("poster", it.poster ?: "")
                    .put("ep", it.episodeName).put("url", it.episodeUrl).put("t", it.updatedAt)
            )
        }
        prefs.edit().putString(HISTORY, out.toString()).apply()
    }

    fun removeHistory(vodId: Long) {
        val keep = history().filter { it.vodId != vodId }
        val out = JSONArray()
        keep.forEach {
            out.put(
                JSONObject().put("vod", it.vodId).put("title", it.title).put("poster", it.poster ?: "")
                    .put("ep", it.episodeName).put("url", it.episodeUrl).put("t", it.updatedAt)
            )
        }
        prefs.edit().putString(HISTORY, out.toString()).apply()
    }

    /** Episode addresses changed (the site moved): [current] gives the new one for history and positions. */
    fun rebase(current: (String) -> String) {
        val edit = prefs.edit()
        for ((key, value) in prefs.all) {
            if (!key.startsWith(POS) || value !is String) continue
            val url = key.removePrefix(POS)
            val new = current(url)
            if (new == url) continue
            if (!prefs.contains(POS + new)) edit.putString(POS + new, value)
            edit.remove(key)
        }
        val items = history()
        if (items.any { current(it.episodeUrl) != it.episodeUrl }) {
            val out = JSONArray()
            items.forEach {
                out.put(
                    JSONObject().put("vod", it.vodId).put("title", it.title).put("poster", it.poster ?: "")
                        .put("ep", it.episodeName).put("url", current(it.episodeUrl)).put("t", it.updatedAt)
                )
            }
            edit.putString(HISTORY, out.toString())
        }
        edit.apply()
    }

    private fun prune() {
        val positions = prefs.all.filterKeys { it.startsWith(POS) }
        if (positions.size <= MAX_POSITIONS) return
        val oldest = positions.entries
            .sortedBy { (it.value as? String)?.split(',')?.getOrNull(2)?.toLongOrNull() ?: 0L }
            .take(positions.size - MAX_POSITIONS)
        prefs.edit().apply { oldest.forEach { remove(it.key) } }.apply()
    }
}
