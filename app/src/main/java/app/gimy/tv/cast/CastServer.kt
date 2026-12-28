package app.gimy.tv.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** What the receiving device's player offers to a remote (implemented by PlayerActivity). */
interface RemotePlayer {
    fun remoteStatus(): JSONObject
    fun remoteControl(action: String, value: Long)
    /** [source]: the phone streams this episode itself (a downloaded one, see [PhoneStream]); null = from the site. */
    fun remoteLoad(url: String, positionMs: Long, source: String?)
}

/**
 * "Play on another device", receiving side: a tiny HTTP server on the local
 * network, announced with DNS-SD as [SERVICE_TYPE]. Runs while the app is in
 * the foreground on a TV (see GimyApplication). Only answers devices on the
 * local network (private / link-local / loopback addresses).
 *
 *   GET  /info     -> {name, version, playing}
 *   GET  /status   -> the player's state (or {playing:false})
 *   POST /play     {url, position, source?} -> plays an episode page natively
 *                  (source: the phone serves its downloaded copy, see PhoneStream)
 *   POST /control  {action, value}      -> toggle / play / pause / seek / seekTo / next / prev / stop
 *   POST /sync     {key, name, ask, data} -> favourites / history with a paired phone (see sync/SyncHost)
 */
class CastServer(
    private val context: Context,
    private val onPlay: (url: String, positionMs: Long, source: String?) -> Unit,
) {
    companion object {
        const val SERVICE_TYPE = "_gimytv._tcp."
        const val DEFAULT_PORT = 8765
        private const val MAX_BODY = 1 shl 20

        /** The player currently shown (set by PlayerActivity). */
        @Volatile var player: RemotePlayer? = null

        fun deviceName(): String = "Gimy TV（${Build.MODEL}）"

        fun isLocal(addr: InetAddress): Boolean =
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress

        /** IPv4 addresses of this device on the local network (shown so a phone can connect by hand). */
        fun localAddresses(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { it.isSiteLocalAddress }
                .map { it.hostAddress.orEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Answers POST /sync on the main thread: (HTTP status, body). */
    var onSync: ((JSONObject) -> Pair<Int, JSONObject>)? = null

    private val main = Handler(Looper.getMainLooper())
    private var socket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private var nsdListener: NsdManager.RegistrationListener? = null
    val port: Int get() = socket?.localPort ?: -1

    /** Starts listening (fixed port when free) and announces the service. */
    fun start(announce: Boolean = true) {
        if (socket != null) return
        val s = try {
            ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(DEFAULT_PORT)) }
        } catch (e: Exception) {
            ServerSocket(0)
        }
        socket = s
        pool.execute {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: Exception) { break }
                pool.execute { handle(c) }
            }
        }
        if (announce) register(s.localPort)
    }

    fun stop() {
        nsdListener?.let { l ->
            runCatching { (context.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(l) }
        }
        nsdListener = null
        runCatching { socket?.close() }
        socket = null
    }

    private fun register(port: Int) {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = deviceName()
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        nsdListener = l
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    private fun handle(c: Socket) {
        c.use { sock ->
            sock.soTimeout = 5000
            if (!isLocal(sock.inetAddress)) return respond(sock, 403, JSONObject().put("error", "local network only"))
            val input = BufferedInputStream(sock.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return respond(sock, 400, JSONObject().put("error", "bad request"))
            val method = parts[0]
            val path = parts[1].substringBefore('?')
            var length = 0
            while (true) {
                val h = readLine(input) ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", ignoreCase = true)) length = h.substringAfter(':').trim().toIntOrNull() ?: 0
            }
            if (length > MAX_BODY) return respond(sock, 400, JSONObject().put("error", "too large"))
            val body = if (length > 0) {
                val buf = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(buf, read, length - read)
                    if (n < 0) break
                    read += n
                }
                runCatching { JSONObject(String(buf, 0, read, Charsets.UTF_8)) }.getOrElse { JSONObject() }
            } else JSONObject()

            when ("$method $path") {
                "GET /info" -> respond(sock, 200, JSONObject()
                    .put("name", deviceName())
                    .put("app", "gimy-tv")
                    .put("playing", player != null))
                "GET /status" -> respond(sock, 200, onMain { player?.remoteStatus() } ?: JSONObject().put("active", false))
                "POST /play" -> {
                    val url = body.optString("url")
                    if (url.isBlank()) return respond(sock, 400, JSONObject().put("error", "url"))
                    val pos = body.optLong("position", 0L)
                    // Only a phone on the local network, plain http.
                    val source = body.optString("source").takeIf { s ->
                        s.startsWith("http://") && runCatching { isLocal(InetAddress.getByName(java.net.URI(s).host)) }.getOrDefault(false)
                    }
                    onMain {
                        val p = player
                        if (p != null) p.remoteLoad(url, pos, source) else onPlay(url, pos, source)
                    }
                    respond(sock, 200, JSONObject().put("ok", true))
                }
                "POST /control" -> {
                    val action = body.optString("action")
                    val value = body.optLong("value", 0L)
                    val ok = onMain { player?.let { it.remoteControl(action, value); true } } ?: false
                    respond(sock, if (ok) 200 else 409, JSONObject().put("ok", ok))
                }
                "POST /sync" -> {
                    val handler = onSync ?: return respond(sock, 404, JSONObject().put("error", "not found"))
                    val (code, reply) = onMain { handler(body) } ?: (500 to JSONObject().put("error", "busy"))
                    respond(sock, code, reply)
                }
                else -> respond(sock, 404, JSONObject().put("error", "not found"))
            }
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString("UTF-8")
            if (b == '\n'.code) return out.toString("UTF-8").trimEnd('\r')
            out.write(b)
            if (out.size() > 8192) return null
        }
    }

    /** Runs [block] on the main thread and waits for its result (max 3 s). */
    private fun <T> onMain(block: () -> T?): T? {
        val latch = java.util.concurrent.CountDownLatch(1)
        var result: T? = null
        main.post {
            result = runCatching(block).getOrNull()
            latch.countDown()
        }
        latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
        return result
    }

    private fun respond(sock: Socket, code: Int, json: JSONObject) {
        val body = json.toString().toByteArray(Charsets.UTF_8)
        val status = when (code) { 200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 409 -> "Conflict"; else -> "Error" }
        val head = "HTTP/1.1 $code $status\r\nContent-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        runCatching {
            val out = sock.getOutputStream()
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
        }
    }
}
