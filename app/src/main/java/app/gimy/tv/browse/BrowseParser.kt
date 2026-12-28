package app.gimy.tv.browse

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

/*
 * List pages of gmtv.app (see docs/browse-research.md):
 *   home /, categories /type/<id>.html, filters /show/<12 segments>.html,
 *   ranking /label/top.html, search /search/-------------.html?wd=<kw>.
 * All lists use article.card; ranking li.top-item; search article.search-item.
 */

data class Card(
    val title: String,
    val url: String,
    val poster: String?,
    val badge: String,
    val meta: String,
    val rank: Int? = null,
)

data class Section(val title: String, val moreUrl: String?, val items: List<Card>)

data class FilterOption(val name: String, val url: String, val active: Boolean)

data class FilterRow(val label: String, val options: List<FilterOption>) {
    val selected: FilterOption? get() = options.firstOrNull { it.active }
}

data class ListPage(
    val url: String,
    val title: String,
    val sections: List<Section>,
    val filters: List<FilterRow>,
    val page: Int,
    val nextUrl: String?,
) {
    val items: List<Card> get() = sections.flatMap { it.items }
    val isEmpty: Boolean get() = sections.all { it.items.isEmpty() }
}

object BrowseParser {
    const val SITE = app.gimy.tv.Site.URL
    private const val RATE_LIMIT_MARK = "請不要頻繁操作"

    /** Top-level categories (id -> name), as in the site's navigation. */
    val CATEGORIES = listOf(2 to "電視劇", 1 to "電影", 4 to "動漫", 29 to "綜藝")

    fun searchUrl(keyword: String): String =
        "$SITE/search/-------------.html?wd=" + URLEncoder.encode(keyword.trim(), "UTF-8").replace("+", "%20")

    /** Full, pageable listing of a category (sub-category /type/ pages only have a few pages). */
    fun allUrl(categoryId: Int): String = "$SITE/show/$categoryId-----------.html"

    /** A section's "more" link (/type/<id>.html) as a pageable /show/ listing. */
    fun listingUrl(url: String): String {
        val path = try {
            URI(url).path.orEmpty()
        } catch (e: Exception) {
            return url
        }
        val id = Regex("^/type/(\\d+)(?:-\\d+)?\\.html$").find(path)?.groupValues?.get(1) ?: return url
        return allUrl(id.toInt())
    }

    fun isRateLimited(html: String): Boolean = RATE_LIMIT_MARK in html.take(3000)

    /** Cloudflare challenge page (HTTP 403 with cf-mitigated: challenge, or its markup). */
    fun isChallenge(status: Int, cfMitigated: String?, html: String): Boolean {
        if (cfMitigated.equals("challenge", ignoreCase = true)) return true
        return status in listOf(403, 503) && ("<title>Just a moment" in html || "challenge-platform" in html)
    }

    fun parse(html: String, url: String): ListPage {
        val doc = Jsoup.parse(html, url)
        val sections = ArrayList<Section>()

        for (sec in doc.select("section.section, section.top-col, section.rank__col")) {
            val title = sec.selectFirst("h2")?.text()?.trim().orEmpty()
            val more = sec.selectFirst("a.section__more")?.absUrl("href")?.takeIf { it.isNotEmpty() }
            val cards = sec.select("article.card, li.top-item, li.rank-item").mapNotNull { card(it) }
            sections += Section(title, more, cards)
        }

        // Grids outside a <section>: filter pages and search results.
        val heading = doc.selectFirst(".filter-bar__title span:not(.sub)")?.text()?.trim()
            ?: doc.selectFirst("h1.search-summary, h1.search-title, h1.page-title")?.text()?.trim()
            ?: ""
        val loose = doc.select("article.card, article.search-item")
            .filter { it.closest("section.section") == null }
            .mapNotNull { card(it) }
        val isGridPage = doc.selectFirst(".search-list, .filter-bar, nav.filter") != null
        if (loose.isNotEmpty() || (sections.isEmpty() && isGridPage)) sections += Section(heading, null, loose)

        val filters = doc.select("div.filter-row, div.filter__row").mapNotNull { row ->
            val label = row.selectFirst(".filter-label, .filter__label")?.text()?.trim().orEmpty()
            val options = row.select(".filter-options a[href], .filter__options a[href]").map {
                FilterOption(it.text().trim(), it.absUrl("href"), it.hasClass("active"))
            }
            if (options.isEmpty()) null else FilterRow(label, options)
        }

        val pager = doc.selectFirst("nav.pager")
        val next = pager?.selectFirst("a[rel=next]")?.absUrl("href")?.takeIf { it.isNotEmpty() }
        val current = pager?.selectFirst("span.current")?.text()?.trim()?.toIntOrNull()

        return ListPage(
            url = url,
            title = heading.ifEmpty { doc.title().substringBefore(" - ").trim() },
            sections = sections.filter { it.items.isNotEmpty() || it.title.isNotEmpty() },
            filters = filters,
            page = current ?: pageFromUrl(url),
            nextUrl = next,
        )
    }

    private fun card(e: Element): Card? {
        val thumb = e.selectFirst("a.card__thumb, a.top-item__thumb, a.search-item__thumb")
            ?: e.selectFirst("h3.card__title a[href], h2.search-item__title a[href], .rank-item__title a[href]")
            ?: e.selectFirst("a[href]") ?: return null
        val url = thumb.absUrl("href").ifEmpty { return null }
        val title = (e.selectFirst("h3.card__title, a.top-item__title, h2.search-item__title, h3.rank-item__title")?.text()?.trim())
            .takeUnless { it.isNullOrEmpty() } ?: thumb.attr("aria-label").trim()
        val img = e.selectFirst("img")
        val poster = img?.let { i ->
            listOf("data-src", "data-original", "src").map { i.absUrl(it) }.firstOrNull { it.isNotEmpty() }
        }
        var badge = e.selectFirst("span.card__badge, p.top-item__status, p.rank-item__status")?.text()?.trim().orEmpty()
        val meta: String
        if (e.hasClass("search-item")) {
            // First meta line: "<category> · <year> · <area> · <status>"; the status doubles as the badge.
            meta = e.selectFirst("p.search-item__meta")?.text()?.trim().orEmpty()
            if (badge.isEmpty()) badge = meta.split(" · ").last().trim()
        } else {
            meta = e.selectFirst("p.card__meta, p.top-item__cast, p.rank-item__cast")?.text()?.trim().orEmpty()
        }
        val rank = e.selectFirst(".top-item__rank, .rank-item__num")?.text()?.trim()?.toIntOrNull()
        return Card(title, url, poster, badge, meta, rank)
    }

    /** Page number encoded in the URL (/type/13-2.html, /show/…-2---….html, /search/…). */
    fun pageFromUrl(url: String): Int {
        val path = try {
            URI(url).path.orEmpty()
        } catch (e: Exception) {
            return 1
        }
        Regex("^/type/\\d+-(\\d+)\\.html$").find(path)?.let { return it.groupValues[1].toInt() }
        val m = Regex("^/(?:show|search)/([^/]*)\\.html$").find(path) ?: return 1
        val parts = m.groupValues[1].split('-')
        return when (parts.size) {
            12 -> parts[8].toIntOrNull() ?: 1
            14 -> parts[10].toIntOrNull() ?: 1
            else -> 1
        }
    }
}
