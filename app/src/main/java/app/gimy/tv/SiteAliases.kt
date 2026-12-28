package app.gimy.tv

import android.content.Context

/**
 * Old episode page URL (gmtv.app) -> the same episode on the current site.
 * Filled by [SiteMigration]. Downloads keep their old ids (renaming would
 * delete the files), so they are looked up through this.
 */
object SiteAliases {
    private const val PREFS = "site_aliases"

    private var map: Map<String, String>? = null
    private var reverse: Map<String, String> = emptyMap()
    private var owner: Context? = null

    @Synchronized
    fun load(context: Context) {
        val app = context.applicationContext
        if (map != null && owner === app) return
        owner = app
        set(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap())
    }

    @Synchronized
    fun add(context: Context, aliases: Map<String, String>) {
        load(context)
        val edit = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        aliases.forEach { (old, new) -> edit.putString(old, new) }
        edit.apply()
        set(map.orEmpty() + aliases)
    }

    private fun set(m: Map<String, String>) {
        map = m
        reverse = m.entries.associate { (old, new) -> new to old }
    }

    /** The current address of [url] (unchanged when there is no alias). */
    @Synchronized
    fun current(url: String): String = map?.get(url) ?: url

    /** The old address [url] replaced, or null. */
    @Synchronized
    fun old(url: String): String? = reverse[url]
}
