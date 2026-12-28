package app.gimy.tv.sync

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.gimy.tv.cast.CastClient
import app.gimy.tv.cast.CastDevice
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.Executors

/** Phone side: send what is here to the TV, take back the merged result. */
object SyncClient {
    private const val PREFS = "sync"
    private const val AUTO_EVERY_MS = 30_000L
    private const val PAIR_TRIES = 30      // x 2 s: time to press 允許 on the TV

    enum class Result { DONE, DENIED, NOT_PAIRED, OLD_TV, UNREACHABLE }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var lastAutoAt = 0L

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** This phone's secret for the TVs that allowed it. */
    private fun key(context: Context): String = prefs(context).getString("key", null) ?: ByteArray(24)
        .also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }
        .also { prefs(context).edit().putString("key", it).apply() }

    fun savedTv(context: Context): CastDevice? {
        val p = prefs(context)
        val host = p.getString("host", null) ?: return null
        return CastDevice(p.getString("name", null) ?: host, host, p.getInt("port", 0))
    }

    fun lastSyncAt(context: Context): Long = prefs(context).getLong("at", 0L)

    private fun save(context: Context, tv: CastDevice) = prefs(context).edit()
        .putString("name", tv.name).putString("host", tv.host).putInt("port", tv.port)
        .putLong("at", System.currentTimeMillis()).apply()

    fun forget(context: Context) = prefs(context).edit().remove("host").remove("name").remove("port").remove("at").apply()

    /** One exchange. Blocking. [ask]: the TV may show the question; [again]: even after a "no". */
    fun exchange(context: Context, tv: CastDevice, ask: Boolean, again: Boolean = false): Pair<Result, Boolean> {
        val body = JSONObject()
            .put("key", key(context))
            .put("name", Build.MODEL)
            .put("ask", ask)
            .put("again", again)
        return try {
            // First without any data: only a TV that allows this phone answers "send it" (400 data).
            var (code, reply) = CastClient.sync(tv, body)
            if (code == 400 && reply.optString("error") == "data") {
                body.put("data", SyncData.export(context))
                CastClient.sync(tv, body).let { code = it.first; reply = it.second }
            }
            when {
                code == 200 -> {
                    val changed = SyncData.merge(context, reply.getJSONObject("data"))
                    save(context, tv)
                    Result.DONE to changed
                }
                code == 403 && reply.optString("error") == "denied" -> Result.DENIED to false
                code == 403 -> Result.NOT_PAIRED to false
                code == 404 -> Result.OLD_TV to false
                else -> Result.UNREACHABLE to false
            }
        } catch (e: Exception) {
            Result.UNREACHABLE to false
        }
    }

    /** The user chose [tv]: ask it, wait for "允許", sync. [done] gets (result, changed) on the main thread. */
    fun pair(context: Context, tv: CastDevice, waiting: () -> Unit, done: (Result, Boolean) -> Unit) {
        val app = context.applicationContext
        io.execute {
            var r = exchange(app, tv, ask = true, again = true)
            if (r.first == Result.NOT_PAIRED) main.post(waiting)
            var tries = 0
            while (r.first == Result.NOT_PAIRED && tries++ < PAIR_TRIES) {
                Thread.sleep(2000)
                r = exchange(app, tv, ask = false)
            }
            main.post { done(r.first, r.second) }
        }
    }

    /**
     * Quietly, when the app comes to the front: sync with the paired TV if it
     * is reachable (the app must be open there). Its address may have changed,
     * so it is looked up again by name when the old one does not answer.
     */
    fun auto(context: Context, force: Boolean = false, done: (Result, Boolean) -> Unit) {
        val app = context.applicationContext
        val tv = savedTv(app) ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && lastAutoAt != 0L && now - lastAutoAt < AUTO_EVERY_MS) return
        lastAutoAt = now
        io.execute {
            val r = exchange(app, tv, ask = false)
            if (r.first != Result.UNREACHABLE) {
                main.post { done(r.first, r.second) }
                return@execute
            }
            main.post {
                CastClient.discover(app) { found ->
                    val moved = found.firstOrNull { it.name == tv.name && (it.host != tv.host || it.port != tv.port) }
                    if (moved == null) done(Result.UNREACHABLE, false)
                    else io.execute {
                        // Same TV at a new address: keep the pairing.
                        prefs(app).edit().putString("host", moved.host).putInt("port", moved.port).apply()
                        val again = exchange(app, moved, ask = false)
                        main.post { done(again.first, again.second) }
                    }
                }
            }
        }
    }
}
