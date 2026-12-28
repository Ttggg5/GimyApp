package app.gimy.tv.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue

/** A device that can receive (another Gimy TV on the local network). */
data class CastDevice(val name: String, val host: String, val port: Int) {
    val base: String get() = "http://$host:$port"
}

/** "Play on another device", sending side: finds devices and talks to them. Blocking calls: off the main thread. */
object CastClient {

    /** Looks for devices for [timeoutMs] and returns what was found (on the main thread). */
    fun discover(context: Context, timeoutMs: Long = 3000, done: (List<CastDevice>) -> Unit): () -> Unit {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val main = Handler(Looper.getMainLooper())
        val found = LinkedHashMap<String, CastDevice>()
        val queue = ConcurrentLinkedQueue<NsdServiceInfo>()
        var resolving = false
        var finished = false

        fun resolveNext() {
            if (resolving || finished) return
            val info = queue.poll() ?: return
            resolving = true
            @Suppress("DEPRECATION")
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                    main.post { resolving = false; resolveNext() }
                }

                override fun onServiceResolved(i: NsdServiceInfo) {
                    val host = i.host?.hostAddress
                    main.post {
                        if (host != null) found[i.serviceName] = CastDevice(i.serviceName, host, i.port)
                        resolving = false
                        resolveNext()
                    }
                }
            })
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!info.serviceType.startsWith("_gimytv")) return
                queue.add(info)
                main.post { resolveNext() }
            }
        }
        runCatching { nsd.discoverServices(CastServer.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
        val finish = {
            if (!finished) {
                finished = true
                runCatching { nsd.stopServiceDiscovery(listener) }
                done(found.values.toList())
            }
        }
        main.postDelayed(finish, timeoutMs)
        return { finished = true; runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    /** "192.168.1.20" or "192.168.1.20:8765". */
    fun parseAddress(text: String): CastDevice? {
        val t = text.trim().removePrefix("http://").trimEnd('/')
        if (t.isEmpty()) return null
        val host = t.substringBefore(':')
        val port = t.substringAfter(':', "").toIntOrNull() ?: CastServer.DEFAULT_PORT
        if (!Regex("^[0-9a-zA-Z.\\-]+$").matches(host) || port !in 1..65535) return null
        return CastDevice(host, host, port)
    }

    fun info(d: CastDevice): JSONObject = request(d, "GET", "/info", null)

    fun play(d: CastDevice, pageUrl: String, positionMs: Long, source: String? = null) =
        request(d, "POST", "/play", JSONObject().put("url", pageUrl).put("position", positionMs).apply { if (source != null) put("source", source) })

    fun status(d: CastDevice): JSONObject = request(d, "GET", "/status", null)

    fun control(d: CastDevice, action: String, value: Long = 0) =
        request(d, "POST", "/control", JSONObject().put("action", action).put("value", value))

    /** POST /sync: the HTTP status matters (403 = not allowed yet, 404 = the TV's app is too old). */
    fun sync(d: CastDevice, body: JSONObject): Pair<Int, JSONObject> {
        val c = (URL(d.base + "/sync").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 3000
            readTimeout = 8000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to runCatching { JSONObject(text) }.getOrElse { JSONObject() }
        } finally {
            c.disconnect()
        }
    }

    private fun request(d: CastDevice, method: String, path: String, body: JSONObject?): JSONObject {
        val c = (URL(d.base + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3000
            readTimeout = 5000
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (code !in 200..299) throw java.io.IOException(json.optString("error").ifBlank { "HTTP $code" })
            return json
        } finally {
            c.disconnect()
        }
    }
}
