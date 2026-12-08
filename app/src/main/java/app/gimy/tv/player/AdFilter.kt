package app.gimy.tv.player

import java.net.URI

/**
 * Ads inserted into the video streams of some lines (docs/stream-research.md §3):
 * - picks lines without known ads first;
 * - removes inserted ad segments from HLS media playlists.
 *
 * An ad is a short group of segments between #EXT-X-DISCONTINUITY tags that
 *  (a) comes from a different directory than the show itself (modujx), or
 *  (b) on dytt / yzzy lines, is a short block between two parts of the show.
 * Safety net: if the result would drop more than [MAX_REMOVED_SHARE] of the
 * running time, nothing is removed (better an ad than a missing scene).
 */
object AdFilter {

    /** Preference ("gimy" prefs): filter ads, on by default. */
    const val PREF = "skip_ads"

    /** Lines with no ads in the playlists checked (2026-12). */
    private val AD_FREE = listOf("jijiplay", "ppqrrs", "adfg8", "tyyszywvod", "jimaoys")

    /** Lines known to insert ads. */
    private val WITH_ADS = listOf("dytt", "yzzy", "modujx")

    private const val MAX_AD_BLOCK_SECONDS = 120.0
    private const val MAX_SHORT_BLOCK_SECONDS = 25.0
    private const val MAX_BLOCKS_FOR_DURATION_RULE = 12
    private const val MAX_REMOVED_SHARE = 0.10

    /** 0 = no known ads, 1 = unknown, 2 = known to insert ads. */
    fun rank(line: Line): Int {
        val u = line.rawUrl.lowercase()
        return when {
            AD_FREE.any { it in u } -> 0
            WITH_ADS.any { it in u } -> 2
            else -> 1
        }
    }

    /** Line indices, preferring lines without ads (stable within a rank). */
    fun order(lines: List<Line>): List<Int> = lines.indices.sortedWith(compareBy({ rank(lines[it]) }, { it }))

    data class Result(val text: String, val removedSegments: Int, val removedSeconds: Double)

    private data class Segment(val lines: List<String>, val duration: Double, val uri: String, val block: Int)

    /**
     * Returns [playlist] without ad segments. [playlistUrl] resolves relative
     * segment URIs. Master playlists and anything unexpected come back unchanged.
     */
    fun filter(playlist: String, playlistUrl: String): Result {
        val unchanged = Result(playlist, 0, 0.0)
        if (!playlist.trimStart().startsWith("#EXTM3U") || "#EXTINF" !in playlist) return unchanged

        // One pass: segments (EXTINF … URI) with the discontinuity block they belong to.
        val out = ArrayList<Any>() // String (kept tag / line) or Segment
        var block = 0
        var pending: MutableList<String>? = null
        var duration = 0.0
        for (raw in playlist.lines()) {
            val line = raw.trimEnd()
            when {
                pending != null && line.isNotEmpty() && !line.startsWith("#") -> {
                    pending.add(line)
                    out += Segment(pending, duration, line, block)
                    pending = null
                }
                line.startsWith("#EXTINF") -> {
                    pending = mutableListOf(line)
                    duration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                }
                pending != null && line.startsWith("#") -> pending.add(line) // e.g. #EXT-X-BYTERANGE
                else -> {
                    if (line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-")) block++
                    out += line
                }
            }
        }
        val segments = out.filterIsInstance<Segment>()
        if (segments.isEmpty()) return unchanged
        val total = segments.sumOf { it.duration }
        val blocks = segments.groupBy { it.block }
        val blockIds = blocks.keys.sorted()
        if (blockIds.size < 2) return unchanged // no discontinuities: nothing inserted

        // (a) Directory of each segment; the show is the directory with most running time.
        val dirOf = segments.associateWith { dir(it.uri, playlistUrl) }
        val mainDir = segments.groupBy { dirOf[it] }.maxByOrNull { (_, s) -> s.sumOf { it.duration } }?.key
        val adBlocks = HashSet<Int>()
        for ((id, segs) in blocks) {
            val secs = segs.sumOf { it.duration }
            if (secs <= MAX_AD_BLOCK_SECONDS && segs.all { dirOf[it] != mainDir }) adBlocks += id
        }

        // (b) dytt / yzzy: short blocks between two parts of the show. Only for a
        // few blocks: some lines put a discontinuity every few segments.
        val host = (playlistUrl + " " + segments.first().uri).lowercase()
        if (("dytt" in host || "yzzy" in host) && blockIds.size <= MAX_BLOCKS_FOR_DURATION_RULE) {
            val longest = blocks.maxByOrNull { (_, s) -> s.sumOf { it.duration } }?.key
            for (i in 1 until blockIds.size - 1) {
                val id = blockIds[i]
                val secs = blocks.getValue(id).sumOf { it.duration }
                if (id != longest && secs <= MAX_SHORT_BLOCK_SECONDS) adBlocks += id
            }
        }
        if (adBlocks.isEmpty()) return unchanged

        val removed = segments.filter { it.block in adBlocks }
        val removedSecs = removed.sumOf { it.duration }
        if (total <= 0 || removedSecs / total > MAX_REMOVED_SHARE) return unchanged

        // Rebuild: drop ad segments; keep the tags, but write a discontinuity only
        // once between two kept segments, and nothing dangling at the end.
        val sb = StringBuilder()
        var discAt = -1          // where a pending discontinuity (and tags after it) starts
        var sawSegment = false
        for (item in out) {
            if (item is Segment) {
                if (item.block in adBlocks) continue
                item.lines.forEach { sb.append(it).append('\n') }
                discAt = -1
                sawSegment = true
            } else {
                val line = item as String
                val disc = line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-")
                if (disc && (discAt >= 0 || !sawSegment)) continue
                if (line.startsWith("#EXT-X-ENDLIST") && discAt >= 0) sb.setLength(discAt)
                if (line.isEmpty()) continue
                if (disc) discAt = sb.length
                sb.append(line).append('\n')
            }
        }
        return Result(sb.toString().trimEnd('\n') + "\n", removed.size, removedSecs)
    }

    /** host + directory of a segment URI (resolved against the playlist). */
    private fun dir(uri: String, base: String): String = try {
        val u = URI(base).resolve(uri.trim())
        (u.host ?: "") + (u.path ?: "").substringBeforeLast('/')
    } catch (e: Exception) {
        uri.substringBeforeLast('/')
    }
}
