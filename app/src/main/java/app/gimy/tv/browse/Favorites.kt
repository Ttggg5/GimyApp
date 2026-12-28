package app.gimy.tv.browse

import android.content.Context
import app.gimy.tv.player.WatchPage
import org.json.JSONArray
import org.json.JSONObject

/** A show the user marked as a favourite. [url] is one of its episode pages (= its detail page). */
data class Favorite(
    val key: String,
    val title: String,
    val url: String,
    val poster: String?,
    /** e.g. "2026 · 中國大陸 · 陸劇". */
    val meta: String,
    val addedAt: Long,
) {
    companion object {
        /** One entry per show, whichever episode's page it was added from. */
        fun keyOf(page: WatchPage): String = page.vodId?.toString() ?: page.title

        fun of(page: WatchPage, now: Long = System.currentTimeMillis()) =
            Favorite(keyOf(page), page.title, page.url, page.poster, page.metaLine, now)
    }
}

/** "我的最愛", kept on this device (newest first). */
class FavoriteStore(context: Context) {

    private val prefs = context.getSharedPreferences("favorites", Context.MODE_PRIVATE)

    fun list(): List<Favorite> {
        val arr = try {
            JSONArray(prefs.getString(KEY, "[]"))
        } catch (e: Exception) {
            return emptyList()
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Favorite(
                key = o.optString("key"),
                title = o.optString("title"),
                url = o.optString("url"),
                poster = o.optString("poster").ifBlank { null },
                meta = o.optString("meta"),
                addedAt = o.optLong("t"),
            ).takeIf { it.key.isNotBlank() && it.url.isNotBlank() }
        }
    }

    fun contains(key: String): Boolean = list().any { it.key == key }

    fun add(f: Favorite) = save(listOf(f) + list().filter { it.key != f.key })

    fun remove(key: String) {
        save(list().filter { it.key != key })
        saveRemoved(removed() + (key to System.currentTimeMillis()))
    }

    /** Removed shows and when (so that syncing does not bring them back). */
    fun removed(): Map<String, Long> = try {
        val o = JSONObject(prefs.getString(REMOVED, "{}")!!)
        o.keys().asSequence().associateWith { o.optLong(it) }
    } catch (e: Exception) {
        emptyMap()
    }

    /** The result of a sync. */
    fun replaceAll(items: List<Favorite>, removed: Map<String, Long>) {
        save(items)
        saveRemoved(removed)
    }

    private fun saveRemoved(m: Map<String, Long>) {
        val o = JSONObject()
        m.entries.sortedByDescending { it.value }.take(MAX_REMOVED).forEach { o.put(it.key, it.value) }
        prefs.edit().putString(REMOVED, o.toString()).apply()
    }

    /** The show's address changed (the site moved). */
    fun rebase(key: String, url: String) = save(list().map { if (it.key == key) it.copy(url = url) else it })

    /** Adds or removes the show of [page]; true when it is a favourite afterwards. */
    fun toggle(page: WatchPage): Boolean {
        val key = Favorite.keyOf(page)
        return if (contains(key)) {
            remove(key)
            false
        } else {
            add(Favorite.of(page))
            true
        }
    }

    private fun save(items: List<Favorite>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject().put("key", it.key).put("title", it.title).put("url", it.url)
                    .put("poster", it.poster ?: "").put("meta", it.meta).put("t", it.addedAt)
            )
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "items"
        const val REMOVED = "removed"
        const val MAX_REMOVED = 200
    }
}
