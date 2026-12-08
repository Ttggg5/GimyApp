package app.gimy.tv.download

import android.app.Notification
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import app.gimy.tv.R

/** Runs the downloads in the background with a progress notification. */
@OptIn(UnstableApi::class)
class GimyDownloadService : DownloadService(
    1001,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    Downloads.CHANNEL,
    R.string.download_channel,
    0,
) {
    private val helper by lazy { DownloadNotificationHelper(this, Downloads.CHANNEL) }

    override fun getDownloadManager(): DownloadManager = Downloads.manager(this)

    // Restarts the downloads when the network comes back (e.g. Wi-Fi), also after a reboot.
    override fun getScheduler(): Scheduler = PlatformScheduler(this, 1002)

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val message = when {
            notMetRequirements and Requirements.NETWORK_UNMETERED != 0 -> "等待 Wi‑Fi 連線"
            notMetRequirements != 0 -> "等待網路連線"
            else -> downloads.firstOrNull { it.state == Download.STATE_DOWNLOADING }?.let { d ->
                Downloads.info(d)?.let { "${it.title} ${it.displayName}" }
            }
        }
        return helper.buildProgressNotification(
            this, R.drawable.ic_download, Downloads.openDownloadsIntent(this), message, downloads, notMetRequirements,
        )
    }
}
