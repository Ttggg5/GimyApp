package app.gimy.tv.download

import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import app.gimy.tv.R
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Exports downloaded episodes as .mp4 files in Movies/GimyTV (visible to the
 * gallery and other players). The stored HLS (already without the ad
 * segments) is repackaged by Media3 Transformer: H.264 / AAC are copied into
 * MP4 without re-encoding; other audio is converted. Offline: reads only the
 * download. One episode at a time, with a progress notification.
 */
@OptIn(UnstableApi::class)
class ExportService : Service() {

    companion object {
        private const val CHANNEL = "export"
        private const val NOTIFICATION_ID = 1004
        private const val EXTRA_IDS = "ids"
        private const val EXTRA_CANCEL = "cancel"
        const val FOLDER = "GimyTV"

        /** Download id -> export progress in % (-1 = waiting), for the downloads list. */
        val progress = ConcurrentHashMap<String, Int>()

        fun start(context: Context, ids: List<String>) {
            ids.forEach { progress.putIfAbsent(it, -1) }
            ContextCompat.startForegroundService(
                context, Intent(context, ExportService::class.java).putStringArrayListExtra(EXTRA_IDS, ArrayList(ids)),
            )
        }

        fun cancel(context: Context, id: String) {
            if (progress.remove(id) == null) return
            runCatching { context.startService(Intent(context, ExportService::class.java).putExtra(EXTRA_CANCEL, id)) }
        }

        fun statusText(id: String): String? = progress[id]?.let { if (it < 0) "等待匯出成 MP4" else "匯出 MP4 中 $it%" }

        /** "兩京十五日 第03集.mp4"; a film is just its title. */
        fun fileName(info: DownloadInfo): String {
            val base = if (info.episodes.size <= 1) info.title else "${info.title} ${info.displayName}"
            val clean = base.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').ifBlank { "Gimy" }
            return clean.take(120) + ".mp4"
        }

        /** API 28 and older write to shared storage with this permission. */
        fun needsStoragePermission() = Build.VERSION.SDK_INT < 29
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val queue = ArrayDeque<String>()
    private var transformer: Transformer? = null
    private var currentId: String? = null
    private var currentName = ""
    private var saving = false
    private val holder = ProgressHolder()

    private val tick = object : Runnable {
        override fun run() {
            val t = transformer ?: return
            val id = currentId ?: return
            if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                progress[id] = holder.progress
                notifyProgress()
            }
            main.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, progressNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        intent?.getStringExtra(EXTRA_CANCEL)?.let { id ->
            queue.remove(id)
            if (id == currentId) {
                transformer?.cancel()
                finishCurrent()
                next()
            } else if (transformer == null && !saving && queue.isEmpty()) stopAll()
            return START_NOT_STICKY
        }
        intent?.getStringArrayListExtra(EXTRA_IDS)?.forEach { id ->
            if (id != currentId && id !in queue) queue.addLast(id)
        }
        if (transformer == null && !saving) next()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        transformer?.cancel()
        transformer = null
        progress.clear()
        io.shutdown()
        super.onDestroy()
    }

    private fun next() {
        val id = queue.removeFirstOrNull() ?: return stopAll()
        val d = Downloads.completed(this, id)
        val info = d?.let(Downloads::info)
        if (d == null || info == null || !progress.containsKey(id)) {
            progress.remove(id)
            return next()
        }
        currentId = id
        currentName = fileName(info)
        val temp = tempFile()
        temp.parentFile?.mkdirs()
        temp.delete()
        // Room for the temporary file and its copy in Movies.
        if (cacheDir.usableSpace < d.bytesDownloaded + (64L shl 20)) {
            notifyDone(null, "空間不足，無法匯出「${currentName}」")
            finishCurrent()
            return next()
        }
        val sources = DefaultMediaSourceFactory(Downloads.offlineDataSource(this))
        val t = Transformer.Builder(this)
            .setAssetLoaderFactory(
                DefaultAssetLoaderFactory(this, DefaultDecoderFactory.Builder(this).build(), Clock.DEFAULT, sources, DataSourceBitmapLoader(this))
            )
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = onExported(id, temp)

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    temp.delete()
                    notifyDone(null, "無法匯出「${currentName}」（${exportException.errorCodeName}）")
                    finishCurrent()
                    next()
                }
            })
            .build()
        transformer = t
        progress[id] = 0
        notifyProgress()
        t.start(d.request.toMediaItem(), temp.path)
        main.postDelayed(tick, 1000)
    }

    private fun tempFile() = File(cacheDir, "export/current.mp4")

    /** Moves the finished file to Movies/GimyTV (off the main thread). */
    private fun onExported(id: String, temp: File) {
        transformer = null
        saving = true
        progress[id] = 100
        val name = currentName
        io.execute {
            val r = runCatching { save(temp, name) }
            temp.delete()
            main.post {
                saving = false
                r.fold(
                    onSuccess = { uri -> notifyDone(uri, "已匯出「$name」到「影片/$FOLDER」") },
                    onFailure = { notifyDone(null, "無法儲存「$name」：${it.message ?: "錯誤"}") },
                )
                finishCurrent()
                next()
            }
        }
    }

    private fun save(temp: File, name: String): Uri {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + FOLDER)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw java.io.IOException("無法建立檔案")
            try {
                resolver.openOutputStream(uri)?.use { out -> temp.inputStream().use { it.copyTo(out, 1 shl 20) } }
                    ?: throw java.io.IOException("無法寫入檔案")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return uri
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), FOLDER).apply { mkdirs() }
        var out = File(dir, name)
        var n = 1
        while (out.exists()) out = File(dir, name.removeSuffix(".mp4") + " ($n).mp4").also { n++ }
        temp.copyTo(out)
        MediaScannerConnection.scanFile(this, arrayOf(out.path), arrayOf("video/mp4"), null)
        return FileProvider.getUriForFile(this, "$packageName.fileprovider", out)
    }

    private fun finishCurrent() {
        main.removeCallbacks(tick)
        currentId?.let { progress.remove(it) }
        currentId = null
        transformer = null
    }

    private fun stopAll() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---------------------------------------------------------------------
    // Notifications
    // ---------------------------------------------------------------------

    private fun channel() {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.export_channel))
                .build()
        )
    }

    private fun progressNotification(): android.app.Notification {
        channel()
        val pct = currentId?.let { progress[it] }?.coerceAtLeast(0) ?: 0
        val waiting = queue.size
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(if (currentId != null) "正在匯出 MP4：$currentName" else "正在準備匯出 MP4")
            .setContentText(if (waiting > 0) "$pct%，還有 $waiting 集等待中" else "$pct%")
            .setProgress(100, pct, currentId == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(Downloads.openDownloadsIntent(this))
            .build()
    }

    private fun notifyProgress() {
        if (!canNotify()) return
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, progressNotification()) }
    }

    private fun notifyDone(uri: Uri?, text: String) {
        main.post { android.widget.Toast.makeText(applicationContext, text, android.widget.Toast.LENGTH_LONG).show() }
        if (!canNotify()) return
        channel()
        val open = uri?.let {
            PendingIntent.getActivity(
                this, it.hashCode(),
                Intent(Intent.ACTION_VIEW).setDataAndType(it, "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(if (uri != null) R.drawable.ic_download_done else R.drawable.ic_error)
            .setContentTitle(if (uri != null) "匯出完成" else "匯出失敗")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .apply { if (open != null) setContentIntent(open) }
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(text.hashCode(), n) }
    }

    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
}
