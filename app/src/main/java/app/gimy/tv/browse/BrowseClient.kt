package app.gimy.tv.browse

import android.webkit.CookieManager
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Cloudflare asks for a browser check (search pages): verify in a WebView, then retry. */
class ChallengeException(val url: String) : IOException("需要通過安全驗證")

/** HTTP 404: e.g. a listing page past the last one (gimy.as). */
class NotFoundException : IOException("找不到頁面（404）")

/** The site allows one search every 5 seconds. */
class RateLimitedException : IOException("搜尋太頻繁，請稍後再試")

/**
 * Fetches and parses list pages. Blocking: call off the main thread.
 *
 * Home, category, filter and ranking pages need nothing special. Search pages
 * are behind a Cloudflare managed challenge: they work with the WebView's
 * `cf_clearance` cookie *and the exact same User-Agent* (see docs/browse-research.md).
 */
class BrowseClient(private val userAgent: String) {

    private data class Cached(val page: ListPage, val at: Long)

    companion object {
        private val cache = LinkedHashMap<String, Cached>()
        private const val CACHE_MS = 5 * 60 * 1000L
        private const val CACHE_MAX = 40
    }

    fun load(url: String, useCache: Boolean = true): ListPage {
        if (useCache) synchronized(cache) {
            cache[url]?.takeIf { System.currentTimeMillis() - it.at < CACHE_MS }?.let { return it.page }
        }
        val search = isSearch(url)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
            setRequestProperty("Accept-Language", "zh-TW,zh;q=0.9")
            if (search) clearanceCookie(url)?.let { setRequestProperty("Cookie", it) }
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (BrowseParser.isChallenge(code, conn.getHeaderField("cf-mitigated"), body)) throw ChallengeException(url)
            if (code == 404) throw NotFoundException()
            if (code !in 200..299) throw IOException("連線失敗（HTTP $code）")
            if (search && BrowseParser.isRateLimited(body)) throw RateLimitedException()
            val page = BrowseParser.parse(body, conn.url.toString())
            if (!search) synchronized(cache) {
                cache[url] = Cached(page, System.currentTimeMillis())
                while (cache.size > CACHE_MAX) cache.remove(cache.keys.first())
            }
            return page
        } finally {
            conn.disconnect()
        }
    }

    /** Parses HTML that the verification WebView already loaded. */
    fun parseHtml(html: String, url: String): ListPage {
        if (BrowseParser.isRateLimited(html)) throw RateLimitedException()
        return BrowseParser.parse(html, url)
    }

    private fun isSearch(url: String): Boolean = url.contains("/search") || url.contains("wd=")

    /** Only cf_clearance: the PHP session cookie is what the 5 s search limit is tied to. */
    private fun clearanceCookie(url: String): String? =
        try {
            CookieManager.getInstance().getCookie(url)
                ?.split(';')?.map { it.trim() }
                ?.firstOrNull { it.startsWith("cf_clearance=") }
        } catch (e: Exception) {
            null
        }
}
