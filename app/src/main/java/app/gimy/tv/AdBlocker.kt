package app.gimy.tv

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
    )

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
