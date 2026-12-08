package app.gimy.tv.cast

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import app.gimy.tv.R
import app.gimy.tv.player.formatTime
import org.json.JSONObject
import java.util.concurrent.Executors

/** The phone as a remote for an episode playing on another device. */
class RemoteControlActivity : AppCompatActivity() {

    companion object {
        fun intent(context: Context, d: CastDevice): Intent = Intent(context, RemoteControlActivity::class.java)
            .putExtra("name", d.name).putExtra("host", d.host).putExtra("port", d.port)
    }

    private lateinit var device: CastDevice
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var duration = 0L
    private var dragging = false
    private var failures = 0

    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var seek: SeekBar
    private lateinit var position: TextView
    private lateinit var durationView: TextView
    private lateinit var play: ImageButton

    private val poll = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_remote)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        device = CastDevice(intent.getStringExtra("name").orEmpty(), intent.getStringExtra("host").orEmpty(), intent.getIntExtra("port", CastServer.DEFAULT_PORT))
        findViewById<TextView>(R.id.device).text = "正在 ${device.name} 上播放"
        title = findViewById(R.id.title)
        subtitle = findViewById(R.id.subtitle)
        seek = findViewById(R.id.seek)
        position = findViewById(R.id.position)
        durationView = findViewById(R.id.duration)
        play = findViewById(R.id.play)

        findViewById<View>(R.id.back).setOnClickListener { finish() }
        play.setOnClickListener { send("toggle") }
        findViewById<View>(R.id.rew).setOnClickListener { send("seek", -10_000) }
        findViewById<View>(R.id.fwd).setOnClickListener { send("seek", 10_000) }
        findViewById<View>(R.id.prev).setOnClickListener { send("prev") }
        findViewById<View>(R.id.next).setOnClickListener { send("next") }
        findViewById<View>(R.id.stop).setOnClickListener {
            send("stop")
            PhoneStreamService.stop(applicationContext) // was streaming a downloaded episode
            finish()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser && duration > 0) position.text = formatTime(duration * p / 1000)
            }

            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }

            override fun onStopTrackingTouch(s: SeekBar) {
                dragging = false
                if (duration > 0) send("seekTo", duration * s.progress / 1000)
            }
        })
    }

    override fun onStart() {
        super.onStart()
        main.post(poll)
    }

    override fun onStop() {
        main.removeCallbacks(poll)
        super.onStop()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun send(action: String, value: Long = 0) {
        io.execute {
            val r = runCatching { CastClient.control(device, action, value) }
            main.post {
                if (r.isFailure && !isFinishing) Toast.makeText(this, "電視沒有回應：${r.exceptionOrNull()?.message}", Toast.LENGTH_SHORT).show()
                else refresh()
            }
        }
    }

    private fun refresh() {
        io.execute {
            val r = runCatching { CastClient.status(device) }
            main.post { if (!isFinishing) show(r.getOrNull()) }
        }
    }

    private fun show(s: JSONObject?) {
        if (s == null) {
            if (++failures == 5) subtitle.text = "連不上電視（請確認電視上的 Gimy TV 還開著）"
            return
        }
        failures = 0
        if (!s.optBoolean("active")) {
            title.text = "電視上沒有在播放"
            subtitle.text = "可以從影片頁再按一次「投放」"
            return
        }
        title.text = s.optString("title")
        subtitle.text = listOf(s.optString("episode"), s.optString("line"))
            .filter { it.isNotBlank() }.joinToString(" · ") + if (s.optBoolean("loading")) "（載入中…）" else ""
        duration = s.optLong("duration")
        val pos = s.optLong("position")
        if (!dragging) {
            seek.progress = if (duration > 0) (pos * 1000 / duration).toInt() else 0
            position.text = formatTime(pos)
        }
        durationView.text = if (duration > 0) formatTime(duration) else "--:--"
        play.setImageResource(if (s.optBoolean("playing")) R.drawable.ic_pause else R.drawable.ic_play)
        findViewById<View>(R.id.next).isEnabled = s.optBoolean("hasNext")
        findViewById<View>(R.id.next).alpha = if (s.optBoolean("hasNext")) 1f else 0.35f
        findViewById<View>(R.id.prev).isEnabled = s.optBoolean("hasPrev")
        findViewById<View>(R.id.prev).alpha = if (s.optBoolean("hasPrev")) 1f else 0.35f
    }
}
