package app.gimy.tv

/** The website the app reads. It moved from gmtv.app to gimy.as (see docs/site-migration.md). */
object Site {
    const val URL = "https://gimy.as"

    private val OLD = Regex("^https?://(?:www\\.)?gmtv\\.app(?=/|$)", RegexOption.IGNORE_CASE)

    /** An address on the old domain. Its /watch/ codes do not exist on the new one. */
    fun isOld(url: String?): Boolean = url != null && OLD.containsMatchIn(url)

    /** The show's page by video id (redirects to its /watch/ page). */
    fun vodPage(vodId: Long): String = "$URL/vod/$vodId.html"
}
