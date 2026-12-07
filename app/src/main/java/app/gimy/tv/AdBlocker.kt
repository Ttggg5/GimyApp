package app.gimy.tv

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/** Very small host-based blocker for common ad / pop-under networks. */
object AdBlocker {
    private val blocked = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "google-analytics.com", "googletagservices.com", "adnxs.com", "amazon-adsystem.com",
        "popads.net", "popcash.net", "propellerads.com", "propellerclick.com", "exoclick.com",
        "exosrv.com", "juicyads.com", "trafficjunky.net", "adsterra.com", "adsterratools.com",
        "hilltopads.net", "mgid.com", "taboola.com", "outbrain.com", "clickadu.com",
        "onclickads.net", "onclkds.com", "a-ads.com", "adcash.com", "pubmatic.com",
        "rubiconproject.com", "criteo.com", "criteo.net", "casalemedia.com", "openx.net",
        "adform.net", "bidswitch.net", "smartadserver.com", "zedo.com", "revcontent.com",
        "admaven.com", "ad-maven.com", "galaksion.com", "richpush.co", "pushnami.com",
        "monetag.com", "highperformanceformat.com", "profitablecpmrate.com", "realsrv.com",
        "cnzz.com", "51.la", "pos.baidu.com", "cpro.baidu.com", "hm.baidu.com",
        "tanx.com", "mmstat.com", "adsafeprotected.com", "moatads.com", "yieldmo.com",
        // Seen on gmtv.app (2026-12):
        // <script src="//ads.superad.cc/www/delivery/asyncjs.php"> on every watch page.
        "superad.cc",
        // Monetag "iclick" pop-under, loaded only for phones / touch screens via
        // /template/gimytv/js/mt11.js -> llvpn.com/tag.min.js -> my.rtmark.net, luugy.com.
        "llvpn.com", "rtmark.net", "luugy.com",
    )

    /**
     * Ad loaders served from the site itself. gmtv.app's mt11.js is nothing but
     * the Monetag tag above; the number is bumped from time to time.
     */
    private val blockedPaths = listOf(
        Regex("^/template/[^/]+/js/mt\\d+\\.js$"),
    )

    /**
     * Keep these OUT of the lists: the site (gmtv.app), its images
     * (*.1777cdn.com), the player (v.attzy.com) and the video hosts
     * (e.g. jimaoys94.com playlists, super.ffzy-online6.com segments).
     */
    fun isAd(url: Uri): Boolean {
        if (isAd(url.host)) return true
        val path = url.path ?: return false
        return blockedPaths.any { it.matches(path) }
    }

    fun isAd(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        var h = host.lowercase()
        while (true) {
            if (h in blocked) return true
            val dot = h.indexOf('.')
            if (dot < 0 || dot == h.lastIndexOf('.')) return false
            h = h.substring(dot + 1)
        }
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
}
