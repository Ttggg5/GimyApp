package app.gimy.tv.cast

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.gimy.tv.R
import app.gimy.tv.browse.BrowseActivity

/**
 * Keeps the phone serving a downloaded episode to a TV ([PhoneStream]) while
 * the app is in the background or the screen is off. Stops on "停止", when the
 * remote stops playback, or after [IDLE_STOP_MS] without requests from the TV.
 */
class PhoneStreamService : Service() {

    companion object {
        private const val CHANNEL = "phone_stream"
        private const val NOTIFICATION_ID = 1003
        private const val ACTION_STOP = "app.gimy.tv.STOP_PHONE_STREAM"
        private const val IDLE_STOP_MS = 30 * 60_000L

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, PhoneStreamService::class.java)) }
        }

        fun stop(context: Context) {
            PhoneStream.stop()
            runCatching { context.stopService(Intent(context, PhoneStreamService::class.java)) }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val idleCheck = object : Runnable {
        override fun run() {
            if (!PhoneStream.running || SystemClock.elapsedRealtime() - PhoneStream.lastRequestAt > IDLE_STOP_MS) {
                stopSelf()
                return
            }
            main.postDelayed(this, 60_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            PhoneStream.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        acquireLocks()
        main.removeCallbacks(idleCheck)
        main.postDelayed(idleCheck, 60_000)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(idleCheck)
        PhoneStream.stop()
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    /** Wi-Fi and CPU stay awake while the TV reads from the phone. */
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "gimy:phone-stream")?.apply {
                setReferenceCounted(false)
                runCatching { acquire() }
            }
        }
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gimy:phone-stream")?.apply {
                setReferenceCounted(false)
                runCatching { acquire(6 * 60 * 60_000L) }
            }
        }
    }

    private fun notification(): Notification {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.phone_stream_channel))
                .build()
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, PhoneStreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, BrowseActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cast)
            .setContentTitle("正在把下載的影片串流到電視")
            .setContentText("手機和電視要連在同一個 Wi‑Fi，看完可以按「停止」")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_close, "停止", stop)
            .build()
    }
}
