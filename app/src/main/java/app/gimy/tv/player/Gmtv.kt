package app.gimy.tv.player

import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/*
 * How the site (gimy.as, before: gmtv.app) delivers a video (see docs/stream-research.md
 * and docs/site-migration.md):
 *
 *   1. GET /watch/<code>        -> #player-frame[data-pk], episode list, next link
 *   2. GET /api.php/pk/q?k=<pk> -> {"c":200,"l":[{"s":sid,"n":nid,"u":url}, ...]}
 *   3. Most "u" are already m3u8. "Parse" lines (qsvip-..., JD-..., ...) need
 *      GET https://v.attzy.com/ap/<mode>/api.php?url=<u> -> {"code":200,"url":m3u8}
 *   4. Play the m3u8 with any non-empty User-Agent (no Referer / cookies needed).
 */

data class Episode(val name: String, val url: String, val active: Boolean)

/** A show from the page's "同類推薦" list. [meta] e.g. "陸劇 · 中國大陸". */
data class Related(val title: String, val url: String, val poster: String?, val meta: String)

data class WatchPage(
    val url: String,
    val title: String,
    val pk: String,
    val vodId: Long?,
    val poster: String?,
    val episodes: List<Episode>,
    val nextUrl: String?,
    val prevUrl: String?,
    /** Synopsis (may be empty). */
    val description: String = "",
    /** "影片資訊" pairs in page order, e.g. 類別→陸劇, 年份→2026, 演員→成毅、林更新. */
    val info: List<Pair<String, String>> = emptyList(),
    /** "更新時間" as the site shows it, e.g. "2026-12-03 13:31:25" (may be empty). */
    val updatedAt: String = "",
    /** "同類推薦": shows of the same kind. */
    val related: List<Related> = emptyList(),
) {
    /** "2026-12-03 13:31" (no seconds), or "". */
    val updatedLabel: String
        get() = Regex("^(\\d{4}-\\d{2}-\\d{2})(?:[ T](\\d{1,2}:\\d{2}))?").find(updatedAt.trim())
            ?.let { m -> listOf(m.groupValues[1], m.groupValues[2]).filter { it.isNotEmpty() }.joinToString(" ") }
            ?: updatedAt.trim()

    fun info(label: String): String? = info.firstOrNull { it.first == label }?.second?.takeIf { it.isNotBlank() }

    /** One line such as "2026 · 中國大陸 · 陸劇 · 全26集". */
    val metaLine: String
        get() = listOf("年份", "地區", "類別", "狀態").mapNotNull { info(it) }.joinToString(" · ")

    val episodeName: String get() = episodes.firstOrNull { it.active }?.name.orEmpty()
    val displayTitle: String get() = listOf(title, episodeName).filter { it.isNotBlank() }.joinToString("　")
}

/** One source ("線路") of the current episode, in the site's order. */
data class Line(val index: Int, val sid: Int, val nid: Int, val rawUrl: String) {
    val mode: String get() = GmtvParser.modeOf(rawUrl)
    val name: String get() = "線路 ${index + 1}"
    val supported: Boolean get() = mode != "ns" && (mode != "yt" || rawUrl.matches(HTTP_URL))

    companion object {
        private val HTTP_URL = Regex("^https?://.+", RegexOption.IGNORE_CASE)
    }
}

class StreamException(message: String, val code: Int = 0) : IOException(message)

/** Pure parsing, no network or Android classes: unit-tested with the saved pages. */
object GmtvParser {

    /** Same hosts as the site's player-engine.js modeOf(). */
    private val PARSE_HOSTS = listOf(
        "iqiyi.com", "bilibili.com", "v.qq.com", "sohu.com", "pptv.com",
        "letv.com", "xigua.com", "mgtv.com", "v.youku.com",
    )

    fun modeOf(url: String): String = when {
        "JD-" in url || "JDQM-" in url || "JDHG-" in url -> "jd"
        "qsvip-" in url -> "qs"
        "NS4K-" in url || "NSYS-" in url -> "ns"
        "itdog-" in url -> "lb"
        PARSE_HOSTS.any { it in url } -> "lb"
        else -> "yt"
    }

    fun isWatchUrl(url: String?): Boolean {
        if (url == null) return false
        return try {
            val u = URI(url)
            val host = u.host?.lowercase() ?: return false
            (host.contains("gmtv") || host.contains("gimy")) && (u.path ?: "").startsWith("/watch/")
        } catch (e: Exception) {
            false
        }
    }

    fun parseWatchPage(html: String, pageUrl: String): WatchPage {
        val doc = Jsoup.parse(html, pageUrl)
        val frame = doc.getElementById("player-frame")
        val ep = frame?.attr("data-ep")?.ifEmpty { frame.attr("data-at") }.orEmpty()
        val title = doc.selectFirst("h1.watch-title a")?.text()?.trim().takeUnless { it.isNullOrEmpty() }
            ?: doc.selectFirst("h1.watch-title")?.text()?.trim().takeUnless { it.isNullOrEmpty() }
            ?: doc.title().substringBefore(" - ").trim()
        val episodes = doc.select(".episodes-grid a[href]").mapNotNull { a ->
            val href = a.absUrl("href")
            if (href.isEmpty() || !realHref(a.attr("href"))) null
            else Episode(a.text().trim(), href, a.hasClass("active"))
        }
        val next = doc.selectFirst("a[data-step=next]")?.takeIf { realHref(it.attr("href")) }?.absUrl("href")
        val prev = (doc.selectFirst("a[data-step=prev]")
            ?: doc.select(".updown a").firstOrNull { "上" in it.text() })
            ?.takeIf { realHref(it.attr("href")) }?.absUrl("href")
        val description = doc.selectFirst(".yd-text, .synopsis__text")?.select("p")?.joinToString("\n") { it.text().trim() }
            ?.trim()?.ifEmpty { null }
            ?: doc.selectFirst(".yd-text, .synopsis__text")?.text()?.trim().orEmpty()
        val info = ArrayList<Pair<String, String>>()
        doc.selectFirst("dl.yd-dl, dl.synopsis__list")?.children()?.let { kids ->
            var label: String? = null
            for (k in kids) {
                when (k.tagName()) {
                    "dt" -> label = k.text().trim()
                    "dd" -> label?.let { info += it to k.text().trim(); label = null }
                }
            }
        }
        val updatedAt = doc.select(".watch-meta span").firstOrNull { "更新" in it.selectFirst("strong")?.text().orEmpty() }
            ?.let { span -> span.text().substringAfter(':').substringAfter('：').trim() }.orEmpty()
        // The side list's tabs: 猜你喜歡 / 本週熱播 / 同類推薦 / 最新更新. Find "同類推薦" by its tab label.
        val relatedPanel = doc.select(".rec-tabs [data-rec]").firstOrNull { "同類" in it.text() }?.attr("data-rec")
            ?.let { doc.selectFirst(".recommend-list[data-rec-panel=$it], .rec-list[data-rec-panel=$it]") }
        val related = relatedPanel?.select("a.recommend-item[href], div.rec").orEmpty().mapNotNull { a ->
            val href = if (a.tagName() == "a") a.absUrl("href") else a.selectFirst(".rec__title a[href]")?.absUrl("href").orEmpty()
            val title = a.selectFirst(".recommend-item__title, .rec__title")?.text()?.trim().orEmpty()
            if (href.isEmpty() || title.isEmpty() || !isWatchUrl(href) || href == pageUrl) return@mapNotNull null
            val meta = a.selectFirst(".recommend-item__meta, .rec__meta")?.text().orEmpty()
                .split(Regex("\\s+")).mapNotNull { part -> part.substringAfter(':', "").substringAfter('：').trim().takeIf { it.isNotEmpty() } }
                .joinToString(" · ")
            Related(title, href, a.selectFirst("img")?.absUrl("src")?.takeIf { it.isNotBlank() }, meta)
        }.distinctBy { it.url }
        val poster = frame?.attr("data-pic")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".watch-cover img")?.absUrl("src")?.takeIf { it.isNotBlank() }
        return WatchPage(
            url = pageUrl,
            title = title,
            pk = frame?.attr("data-pk").orEmpty(),
            vodId = Regex("^(\\d+)-\\d+-\\d+$").find(ep)?.groupValues?.get(1)?.toLongOrNull(),
            poster = poster,
            episodes = episodes,
            nextUrl = next?.takeIf { it.isNotEmpty() },
            prevUrl = prev?.takeIf { it.isNotEmpty() },
            description = description,
            info = info,
            updatedAt = updatedAt,
            related = related,
        )
    }

    private fun realHref(h: String): Boolean {
        val t = h.trim()
        return t.isNotEmpty() && !t.startsWith("#") && !t.startsWith("javascript:", ignoreCase = true)
    }

    /** Parses /api.php/pk/q. Throws [StreamException] with the site's error code. */
    fun parseLines(json: String): List<Line> {
        val o = try {
            JSONObject(json.substring(json.indexOf('{').coerceAtLeast(0)))
        } catch (e: Exception) {
            throw StreamException("線路資料格式不正確")
        }
        val c = o.optInt("c")
        if (c != 200) throw StreamException("線路查詢失敗（$c）", c)
        val arr = o.optJSONArray("l") ?: throw StreamException("線路資料格式不正確")
        val out = ArrayList<Line>()
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            val u = l.optString("u")
            if (u.isBlank()) continue
            out.add(Line(out.size, l.optInt("s"), l.optInt("n"), u))
        }
        return out
    }

    /** Parses /ap/<mode>/api.php; returns the m3u8 URL or throws. */
    fun parseResolver(text: String): String {
        val o = try {
            JSONObject(text.substring(text.indexOf('{').coerceAtLeast(0)))
        } catch (e: Exception) {
            throw StreamException("解析線路回應格式不正確")
        }
        val url = o.optString("url")
        if (o.optInt("code") != 200 || !url.matches(Regex("^https?://.+", RegexOption.IGNORE_CASE))) {
            throw StreamException("解析線路失敗（${o.optString("msg").ifBlank { o.optString("code") }}）")
        }
        // The site treats this host as a failed resolution as well.
        if (url.contains("//api.huaqi.pro", ignoreCase = true)) throw StreamException("解析線路失敗")
        return url
    }
}

/** Network side. Blocking calls: run off the main thread. */
class GmtvClient(private val userAgent: String) {

    companion object {
        const val PLAYER_ORIGIN = "https://v.attzy.com"
    }

    /** Loads a watch page and its lines. Retries once when the page key is stale (403). */
    fun load(pageUrl: String): Pair<WatchPage, List<Line>> {
        repeat(2) { attempt ->
            val (finalUrl, html) = get(pageUrl, accept = "text/html")
            val page = GmtvParser.parseWatchPage(html, finalUrl)
            if (page.pk.isEmpty()) throw StreamException("頁面上找不到播放器資訊（網站可能改版）")
            val origin = URI(finalUrl).let { "${it.scheme}://${it.host}" }
            val api = "$origin/api.php/pk/q?k=" + URLEncoder.encode(page.pk, "UTF-8")
            try {
                val (_, json) = get(api, accept = "application/json", referer = finalUrl)
                val lines = GmtvParser.parseLines(json)
                if (lines.isEmpty()) throw StreamException("這一集沒有可用的線路")
                return page to lines
            } catch (e: StreamException) {
                if (e.code == 403 && attempt == 0) return@repeat // key expired: reload the page
                if (e.code == 404) throw StreamException("找不到這一集", 404)
                throw e
            }
        }
        throw StreamException("播放金鑰已失效，請稍後再試")
    }

    /** Only the episode page (for the detail screen); no line lookup. */
    fun fetchPage(pageUrl: String): WatchPage {
        val (finalUrl, html) = get(pageUrl, accept = "text/html")
        val page = GmtvParser.parseWatchPage(html, finalUrl)
        if (page.title.isBlank() && page.episodes.isEmpty()) throw StreamException("讀不到影片資訊（網站可能改版）")
        return page
    }

    /** Turns a line into a playable m3u8 URL. */
    fun resolve(line: Line): String {
        if (!line.supported) throw StreamException("${line.name} 不支援")
        if (line.mode == "yt") return line.rawUrl
        val url = "$PLAYER_ORIGIN/ap/${line.mode}/api.php?url=" + URLEncoder.encode(line.rawUrl, "UTF-8")
        return GmtvParser.parseResolver(get(url, accept = "application/json").second)
    }

    /** Returns (final URL after redirects, body). Error bodies become [StreamException] with the HTTP code. */
    private fun get(url: String, accept: String, referer: String? = null): Pair<String, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent) // required: some hosts reject requests without one
            setRequestProperty("Accept", accept)
            setRequestProperty("Accept-Language", "zh-TW,zh;q=0.9")
            if (referer != null) setRequestProperty("Referer", referer)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                // The pk API answers errors as JSON ({"c":403}); keep its code.
                throw StreamException(
                    when (code) {
                        403 -> "伺服器拒絕存取（403）"
                        404 -> "找不到（404）"
                        else -> "連線失敗（HTTP $code）"
                    },
                    code,
                )
            }
            return conn.url.toString() to body
        } finally {
            conn.disconnect()
        }
    }
}
