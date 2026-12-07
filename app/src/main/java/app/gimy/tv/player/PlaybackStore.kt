package app.gimy.tv.player

import android.content.Context

/** Resume positions per episode page and the preferred line (sid) per show. */
class PlaybackStore(context: Context) {

    private val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)

    companion object {
        private const val MAX_POSITIONS = 300
        private const val POS = "pos:"
        private const val LINE = "line:"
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

    private fun prune() {
        val positions = prefs.all.filterKeys { it.startsWith(POS) }
        if (positions.size <= MAX_POSITIONS) return
        val oldest = positions.entries
            .sortedBy { (it.value as? String)?.split(',')?.getOrNull(2)?.toLongOrNull() ?: 0L }
            .take(positions.size - MAX_POSITIONS)
        prefs.edit().apply { oldest.forEach { remove(it.key) } }.apply()
    }
}
