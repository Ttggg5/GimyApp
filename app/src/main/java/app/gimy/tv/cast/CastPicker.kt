package app.gimy.tv.cast

import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import app.gimy.tv.R
import app.gimy.tv.ui.OptionSheet
import java.util.concurrent.Executors

/** Finds a device and starts [pageUrl] on it, then opens the remote control. */
object CastPicker {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun show(activity: Activity, pageUrl: String, positionMs: Long, onStarted: () -> Unit = {}) {
        var searching: Dialog? = null
        val cancel = CastClient.discover(activity) { devices ->
            searching?.dismiss()
            if (activity.isFinishing) return@discover
            val options = devices.map { d ->
                OptionSheet.Option(d.name, R.drawable.ic_cast, detail = d.host) { start(activity, d, pageUrl, positionMs, onStarted) }
            } + OptionSheet.Option("輸入電視的 IP 位址…", R.drawable.ic_text_size) { askAddress(activity, pageUrl, positionMs, onStarted) }
            OptionSheet.show(
                activity, "在其他裝置播放",
                if (devices.isEmpty()) "找不到裝置。請在電視上打開 Gimy TV，並確認和這支手機連在同一個 Wi-Fi。" else null,
                options,
            )
        }
        searching = OptionSheet.show(activity, "在其他裝置播放", "正在尋找同一個 Wi-Fi 上的 Gimy TV…",
            listOf(OptionSheet.Option("取消", R.drawable.ic_close) { cancel() }))
    }

    private fun askAddress(activity: Activity, pageUrl: String, positionMs: Long, onStarted: () -> Unit) {
        OptionSheet.input(
            activity, "電視的 IP 位址", "例如 192.168.1.20（電視：更多 → 在其他裝置播放）",
            imeAction = EditorInfo.IME_ACTION_GO,
            actions = listOf(
                OptionSheet.InputAction("取消") {},
                OptionSheet.InputAction("連線", R.drawable.ic_cast, primary = true) { text ->
                    val d = CastClient.parseAddress(text)
                    if (d == null) Toast.makeText(activity, "位址格式不正確", Toast.LENGTH_SHORT).show()
                    else start(activity, d, pageUrl, positionMs, onStarted)
                },
            ),
        )
    }

    private fun start(activity: Activity, device: CastDevice, pageUrl: String, positionMs: Long, onStarted: () -> Unit) {
        Toast.makeText(activity, "正在連線 ${device.name}…", Toast.LENGTH_SHORT).show()
        io.execute {
            val r = runCatching {
                val info = CastClient.info(device)
                val named = device.copy(name = info.optString("name").ifBlank { device.name })
                // Downloaded on this phone: the TV plays the phone's copy over Wi-Fi.
                val source = if (app.gimy.tv.download.Downloads.completed(activity, pageUrl) != null) {
                    val ip = PhoneStream.localAddressTowards(named.host, named.port)
                    PhoneStream.start(activity, ip).also { PhoneStreamService.start(activity.applicationContext) }
                } else null
                CastClient.play(named, pageUrl, positionMs, source)
                named to (source != null)
            }
            main.post {
                if (activity.isFinishing) return@post
                r.fold(
                    onSuccess = { (d, fromPhone) ->
                        if (fromPhone) Toast.makeText(activity, "電視正在播放這支手機下載的影片（不需要網路）", Toast.LENGTH_LONG).show()
                        activity.startActivity(RemoteControlActivity.intent(activity, d))
                        onStarted()
                    },
                    onFailure = {
                        Toast.makeText(activity, "連不上 ${device.name}：${it.message ?: "錯誤"}", Toast.LENGTH_LONG).show()
                    },
                )
            }
        }
    }
}
