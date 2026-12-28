package app.gimy.tv.download

import app.gimy.tv.player.AdFilter
import app.gimy.tv.player.Episode
import app.gimy.tv.player.Line
import app.gimy.tv.player.WatchPage
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the app keeps about a downloaded episode (stored as the download
 * request's data): enough to show it in the list and play it offline.
 * [url] is the episode page (/watch/...) and also the download id.
 */
data class DownloadInfo(
    val url: String,
    val title: String,
    val episodeName: String,
    val poster: String?,
    val vodId: Long?,
    /** The show's episode list when it was downloaded (for order and next / previous). */
    val episodes: List<Episode>,
    val nextUrl: String?,
    val prevUrl: String?,
    /** Line (sid) being downloaded, and every line tried so far (a retry picks another one). */
    val sid: Int,
    val tried: List<Int>,
    val addedAt: Long,
) {
    val displayName: String get() = episodeName.ifBlank { "正片" }

    /** Index in the show's episode list, for sorting (unknown: at the end). */
    val order: Int get() = episodes.indexOfFirst { it.url == url }.let { if (it < 0) Int.MAX_VALUE else it }

    /** Groups episodes of one show. */
    val showKey: String get() = vodId?.toString() ?: title

    /** A page for the player; next / previous only when [available] (downloaded, or online). */
    fun toWatchPage(available: (String) -> Boolean): WatchPage = WatchPage(
        url = url,
        title = title,
        pk = "",
        vodId = vodId,
        poster = poster,
        episodes = episodes.map { it.copy(active = it.url == url) },
        nextUrl = nextUrl?.takeIf(available),
        prevUrl = prevUrl?.takeIf(available),
    )

    /** The same episode with its addresses replaced (the site moved, see SiteAliases). */
    fun rebased(current: (String) -> String): DownloadInfo = copy(
        url = current(url),
        episodes = episodes.map { it.copy(url = current(it.url)) },
        nextUrl = nextUrl?.let(current),
        prevUrl = prevUrl?.let(current),
    )

    fun toJson(): ByteArray {
        val eps = JSONArray()
        episodes.forEach { eps.put(JSONArray().put(it.name).put(it.url)) }
        return JSONObject()
            .put("v", 1)
            .put("url", url)
            .put("title", title)
            .put("ep", episodeName)
            .put("poster", poster ?: "")
            .put("vod", vodId ?: -1L)
            .put("eps", eps)
            .put("next", nextUrl ?: "")
            .put("prev", prevUrl ?: "")
            .put("sid", sid)
            .put("tried", JSONArray(tried))
            .put("t", addedAt)
            .toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        fun parse(data: ByteArray?): DownloadInfo? {
            if (data == null || data.isEmpty()) return null
            return try {
                val o = JSONObject(String(data, Charsets.UTF_8))
                val eps = o.optJSONArray("eps") ?: JSONArray()
                val url = o.getString("url")
                val tried = o.optJSONArray("tried") ?: JSONArray()
                DownloadInfo(
                    url = url,
                    title = o.optString("title"),
                    episodeName = o.optString("ep"),
                    poster = o.optString("poster").ifBlank { null },
                    vodId = o.optLong("vod", -1L).takeIf { it >= 0 },
                    episodes = (0 until eps.length()).mapNotNull { i ->
                        val e = eps.optJSONArray(i) ?: return@mapNotNull null
                        val u = e.optString(1)
                        if (u.isBlank()) null else Episode(e.optString(0), u, u == url)
                    },
                    nextUrl = o.optString("next").ifBlank { null },
                    prevUrl = o.optString("prev").ifBlank { null },
                    sid = o.optInt("sid", -1),
                    tried = (0 until tried.length()).map { tried.optInt(it) },
                    addedAt = o.optLong("t"),
                )
            } catch (e: Exception) {
                null
            }
        }

        fun of(page: WatchPage, sid: Int, tried: List<Int>, now: Long = System.currentTimeMillis()) = DownloadInfo(
            url = page.url,
            title = page.title,
            episodeName = page.episodeName,
            poster = page.poster,
            vodId = page.vodId,
            episodes = page.episodes,
            nextUrl = page.nextUrl,
            prevUrl = page.prevUrl,
            sid = sid,
            tried = (tried + sid).distinct(),
            addedAt = now,
        )

        /**
         * Lines to try for a download, best first: direct m3u8 lines before parse
         * lines (their signed URLs can expire during a long download), then the
         * user's line for this show, then the usual order (ad-free first when
         * filtering). Lines in [exclude] (tried before) go last.
         */
        fun lineOrder(lines: List<Line>, preferredSid: Int?, adFilter: Boolean, exclude: Collection<Int> = emptyList()): List<Int> {
            val base = if (adFilter) AdFilter.order(lines) else lines.indices.toList()
            return base.filter { lines[it].supported }.sortedWith(
                compareBy(
                    { if (lines[it].sid in exclude) 1 else 0 },
                    { if (lines[it].mode == "yt") 0 else 1 },
                    { if (lines[it].sid == preferredSid) 0 else 1 },
                )
            )
        }
    }
}
