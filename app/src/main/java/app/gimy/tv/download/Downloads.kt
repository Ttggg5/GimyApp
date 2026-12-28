package app.gimy.tv.download

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.NotificationUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import app.gimy.tv.AppUa
import app.gimy.tv.R
import app.gimy.tv.SiteAliases
import app.gimy.tv.browse.BrowseActivity
import app.gimy.tv.player.AdFilter
import app.gimy.tv.player.AdSkippingDataSource
import app.gimy.tv.player.GmtvClient
import app.gimy.tv.player.PlaybackStore
import app.gimy.tv.player.StreamException
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Offline viewing (phones). Episodes are HLS streams: Media3's DownloadManager
 * stores the playlists and segments in a cache in the app's own storage, and
 * the player reads that cache, so a downloaded episode plays without network.
 *
 * Playlists are downloaded through [AdSkippingDataSource], so the stored copy
 * is already without the ad segments (and they are never downloaded).
 *
 * Download id = the episode page URL; the request's data is a [DownloadInfo].
 */
@OptIn(UnstableApi::class)
object Downloads {

    const val CHANNEL = "downloads"
    const val PREF_WIFI_ONLY = "download_wifi_only"
    private const val PREFS = "gimy"
    private const val STOP_PAUSED = 1
    private const val MIN_FREE_BYTES = 300L shl 20
    private const val MAX_LINES_TRIED = 4

    private var app: Context? = null
    private var cache: SimpleCache? = null
    private var manager: DownloadManager? = null
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    /** Retries with another line: added once the old download (and its data) is removed. */
    private val pendingAdds = HashMap<String, DownloadRequest>()

    // ---------------------------------------------------------------------
    // Set-up
    // ---------------------------------------------------------------------

    fun cache(context: Context): SimpleCache = synchronized(this) { ensure(context); cache!! }

    fun manager(context: Context): DownloadManager = synchronized(this) { ensure(context); manager!! }

    private fun ensure(context: Context) {
        val a = context.applicationContext
        SiteAliases.load(a) // downloads from before the site moved
        if (app === a && manager != null) return
        // Only after a new Application object in the same process (tests).
        runCatching { manager?.release() }
        runCatching { cache?.release() }
        app = a
        val db = StandaloneDatabaseProvider(a)
        val c = SimpleCache(File(a.filesDir, "downloads"), NoOpCacheEvictor(), db)
        val upstream = AdSkippingDataSource.Factory(http(a), { adFilterOn(a) }) { _, _ -> }
        val m = DownloadManager(a, db, c, upstream, Executors.newFixedThreadPool(3))
        m.maxParallelDownloads = 2
        m.requirements = requirements(a)
        m.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(dm: DownloadManager, download: Download, finalException: Exception?) {
                when (download.state) {
                    Download.STATE_COMPLETED -> notifyDone(a, download, failed = false)
                    Download.STATE_FAILED -> notifyDone(a, download, failed = true)
                }
            }

            override fun onDownloadRemoved(dm: DownloadManager, download: Download) {
                pendingAdds.remove(download.request.id)?.let {
                    dm.addDownload(it)
                    startService(a)
                }
            }
        })
        cache = c
        manager = m
    }

    private fun http(context: Context) = DefaultHttpDataSource.Factory()
        .setUserAgent(AppUa.get(context))
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(30_000)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun adFilterOn(context: Context) = prefs(context).getBoolean(AdFilter.PREF, true)

    /**
     * The player's data source: downloaded data comes from the cache, the rest
     * from [upstream] (nothing is written: watching does not fill the storage).
     */
    fun playerDataSource(context: Context, upstream: DataSource.Factory): DataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache(context))
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** Reads downloaded data only (never the network): export, phone-to-TV streaming. */
    fun offlineDataSource(context: Context): DataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache(context))
            .setUpstreamDataSourceFactory(androidx.media3.datasource.PlaceholderDataSource.FACTORY)
            .setCacheWriteDataSinkFactory(null)

    fun startService(context: Context) {
        // Not allowed from the background on new Android versions: the queued
        // downloads then start the next time the app is opened.
        runCatching { DownloadService.start(context, GimyDownloadService::class.java) }
    }

    // ---------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------

    fun wifiOnly(context: Context) = prefs(context).getBoolean(PREF_WIFI_ONLY, true)

    fun setWifiOnly(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(PREF_WIFI_ONLY, on).apply()
        manager(context).requirements = requirements(context)
        startService(context)
    }

    private fun requirements(context: Context) =
        Requirements(if (wifiOnly(context)) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)

    // ---------------------------------------------------------------------
    // Queries
    // ---------------------------------------------------------------------

    /** By episode page; also finds a download made under the site's old address. */
    fun get(context: Context, url: String): Download? {
        val m = manager(context)
        fun byId(id: String): Download? = m.currentDownloads.firstOrNull { it.request.id == id }
            ?: runCatching { m.downloadIndex.getDownload(id) }.getOrNull()
        return byId(url) ?: SiteAliases.old(url)?.let(::byId)
    }

    /** The download id for an episode page (see [get]). */
    private fun idOf(context: Context, url: String): String = get(context, url)?.request?.id ?: url

    fun completed(context: Context, id: String): Download? = get(context, id)?.takeIf { it.state == Download.STATE_COMPLETED }

    /** Every download, with live progress for the ones in progress. */
    fun all(context: Context): List<Download> {
        val m = manager(context)
        val out = LinkedHashMap<String, Download>()
        runCatching {
            m.downloadIndex.getDownloads().use { c -> while (c.moveToNext()) out[c.download.request.id] = c.download }
        }
        m.currentDownloads.forEach { out[it.request.id] = it }
        return out.values.toList()
    }

    fun info(d: Download): DownloadInfo? =
        DownloadInfo.parse(d.request.data)?.rebased { SiteAliases.current(it) }

    fun usedBytes(context: Context): Long = runCatching { cache(context).cacheSpace }.getOrDefault(0L)

    fun freeBytes(context: Context): Long = context.filesDir.usableSpace

    /** Not met right now (e.g. waiting for Wi-Fi), 0 if downloads can run. */
    fun notMet(context: Context): Int = manager(context).notMetRequirements

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun statusText(context: Context, d: Download): String {
        val pct = d.percentDownloaded.takeIf { it != C.PERCENTAGE_UNSET.toFloat() && it >= 0 }?.toInt()
        val progress = listOfNotNull(pct?.let { "$it%" }, d.bytesDownloaded.takeIf { it > 0 }?.let(::formatSize)).joinToString(" · ")
        val waiting = if (notMet(context) and Requirements.NETWORK_UNMETERED != 0) "等待 Wi‑Fi" else "等待網路"
        return when (d.state) {
            Download.STATE_COMPLETED -> "已下載 · ${formatSize(d.bytesDownloaded)}"
            Download.STATE_DOWNLOADING -> "下載中 $progress".trim()
            Download.STATE_QUEUED -> if (notMet(context) != 0) waiting else "排隊中"
            Download.STATE_STOPPED -> "已暫停 $progress".trim()
            Download.STATE_FAILED -> "下載失敗"
            Download.STATE_REMOVING -> "刪除中…"
            Download.STATE_RESTARTING -> "準備重新下載…"
            else -> ""
        }
    }

    fun formatSize(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format("%.1f GB", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> "${bytes shr 20} MB"
        else -> "${(bytes shr 10).coerceAtLeast(0)} KB"
    }

    // ---------------------------------------------------------------------
    // Actions
    // ---------------------------------------------------------------------

    fun pause(context: Context, url: String) = manager(context).setStopReason(idOf(context, url), STOP_PAUSED)

    fun resume(context: Context, url: String) {
        manager(context).setStopReason(idOf(context, url), Download.STOP_REASON_NONE)
        startService(context)
    }

    fun remove(context: Context, url: String) {
        val id = idOf(context, url)
        pendingAdds.remove(id)
        manager(context).removeDownload(id)
        startService(context)
    }

    /** Downloads [streamUrl] as episode [info] (replaces an unfinished download of it). */
    fun enqueue(context: Context, info: DownloadInfo, streamUrl: String) {
        val a = context.applicationContext
        val request = DownloadRequest.Builder(info.url, Uri.parse(streamUrl))
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .setData(info.toJson())
            .build()
        main.post {
            val m = manager(a)
            val old = get(a, info.url)
            if (old != null && (old.request.uri != request.uri || old.request.id != request.id)) {
                // Another line (or an id from the old site): drop the old data first, then add (see onDownloadRemoved).
                pendingAdds[old.request.id] = request
                m.removeDownload(old.request.id)
            } else {
                m.addDownload(request)
            }
            startService(a)
        }
    }

    /**
     * Adds episodes [urls] (episode pages): looks up each one's lines and
     * downloads the first that works. Skips episodes already downloaded or in
     * progress. [done] gets a message for the user (main thread).
     */
    fun add(context: Context, urls: List<String>, done: (String) -> Unit) {
        val a = context.applicationContext
        io.execute {
            var added = 0
            var lastName = ""
            var error: String? = null
            for (saved in urls) {
                val url = SiteAliases.current(saved) // a retry may pass an old-site id
                val existing = get(a, url)
                if (existing != null && existing.state != Download.STATE_FAILED) continue
                if (freeBytes(a) < MIN_FREE_BYTES) {
                    error = "儲存空間不足"
                    break
                }
                val tried = existing?.let(::info)?.tried.orEmpty()
                runCatching { resolve(a, url, tried) }.fold(
                    onSuccess = { (info, stream) ->
                        enqueue(a, info, stream)
                        added++
                        lastName = info.displayName
                    },
                    onFailure = { error = it.message ?: "無法取得影片" },
                )
            }
            val failed = urls.size - added
            val wait = if (added > 0 && notMetNow(a)) "，連上 Wi‑Fi 後開始" else ""
            val msg = when {
                added == 0 && error != null -> "無法下載：$error"
                added == 0 -> "已在下載清單中"
                urls.size == 1 -> "已加入下載：$lastName$wait"
                error != null && failed > 0 -> "已加入 $added 集到下載$wait（有 $failed 集無法下載）"
                else -> "已加入 $added 集到下載$wait"
            }
            main.post { done(msg) }
        }
    }

    /** Retries a failed download with another line. */
    fun retry(context: Context, d: Download, done: (String) -> Unit) = add(context, listOf(d.request.id), done)

    private fun notMetNow(context: Context): Boolean {
        if (!wifiOnly(context)) return false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return true) ?: return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Episode page -> (info, m3u8 URL of a line that answers). Blocking. */
    private fun resolve(context: Context, url: String, tried: List<Int>): Pair<DownloadInfo, String> {
        val ua = AppUa.get(context)
        val client = GmtvClient(ua)
        val (page, lines) = client.load(url)
        val order = DownloadInfo.lineOrder(lines, PlaybackStore(context).preferredSid(page.vodId), adFilterOn(context), tried)
        var last: Exception? = null
        for (i in order.take(MAX_LINES_TRIED)) {
            try {
                val stream = client.resolve(lines[i])
                probe(stream, ua)
                // The id stays the URL the app asked for (what the screens look up).
                return DownloadInfo.of(page.copy(url = url), lines[i].sid, tried) to stream
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: StreamException("這一集沒有 App 支援的線路")
    }

    /** The playlist must answer with an HLS playlist. */
    private fun probe(url: String, ua: String) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", ua)
            if (conn.responseCode !in 200..299) throw StreamException("線路無法連線（HTTP ${conn.responseCode}）")
            val head = ByteArray(64)
            val n = conn.inputStream.use { it.read(head) }
            if (n <= 0 || !String(head, 0, n, Charsets.UTF_8).trimStart('﻿', ' ', '\r', '\n').startsWith("#EXTM3U")) {
                throw StreamException("線路回應的不是影片")
            }
        } finally {
            conn.disconnect()
        }
    }

    // ---------------------------------------------------------------------
    // Notifications
    // ---------------------------------------------------------------------

    fun openDownloadsIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 7,
        Intent(context, BrowseActivity::class.java)
            .putExtra(BrowseActivity.EXTRA_DOWNLOADS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notifyDone(context: Context, d: Download, failed: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val i = info(d)
        val name = listOfNotNull(i?.title, i?.displayName).joinToString(" ")
        NotificationUtil.createNotificationChannel(context, CHANNEL, R.string.download_channel, 0, NotificationUtil.IMPORTANCE_LOW)
        val helper = DownloadNotificationHelper(context, CHANNEL)
        val n = if (failed) helper.buildDownloadFailedNotification(context, R.drawable.ic_download, openDownloadsIntent(context), "下載失敗：$name")
        else helper.buildDownloadCompletedNotification(context, R.drawable.ic_download, openDownloadsIntent(context), "下載完成：$name")
        runCatching { NotificationManagerCompat.from(context).notify(d.request.id.hashCode(), n) }
    }

    /** Android 13+: ask once for notifications (download progress). */
    fun askNotificationPermission(activity: Activity) {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = prefs(activity)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 41)
    }
}
