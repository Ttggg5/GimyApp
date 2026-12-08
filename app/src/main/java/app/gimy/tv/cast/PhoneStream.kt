package app.gimy.tv.cast

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import app.gimy.tv.download.DownloadInfo
import app.gimy.tv.download.Downloads
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Casting a downloaded episode: the phone serves it to the TV over the local
 * network, straight from the download storage (no internet needed, same file
 * and same position as on the phone).
 *
 * Phone side: a small HTTP server under a random secret path
 * `http://<phone>:<port>/g/<token>`, local-network clients only, read-only
 * from the download cache (never fetches anything itself):
 *
 *   GET /g/<token>/lookup?url=<episode page>  -> {stream, info} for a downloaded episode, else 404
 *   GET /g/<token>/c/p/<b64 url>              -> a stored HLS playlist, its links rewritten to this server
 *   GET /g/<token>/c/s/<b64 url>[.ext]        -> a stored segment (Range supported)
 *
 * TV side: [lookup] asks the phone before playing an episode page.
 */
@OptIn(UnstableApi::class)
object PhoneStream {

    private const val READ_TIMEOUT_MS = 15_000

    @Volatile private var socket: ServerSocket? = null
    @Volatile private var token = ""
    @Volatile private var app: Context? = null
    /** Last request from the TV (elapsed realtime), for stopping when unused. */
    @Volatile var lastRequestAt = 0L
        private set
    private val pool = Executors.newCachedThreadPool()

    val running: Boolean get() = socket?.isClosed == false

    // ---------------------------------------------------------------------
    // Phone: server
    // ---------------------------------------------------------------------

    /**
     * Starts the server (or keeps the running one) and returns the source URL
     * for a TV; [localIp] is this phone's address towards that TV.
     */
    @Synchronized
    fun start(context: Context, localIp: String): String {
        app = context.applicationContext
        val s = socket?.takeIf { !it.isClosed } ?: ServerSocket().also { s ->
            s.reuseAddress = true
            s.bind(InetSocketAddress(0))
            token = newToken()
            socket = s
            pool.execute { acceptLoop(s) }
        }
        lastRequestAt = SystemClock.elapsedRealtime()
        val host = if (':' in localIp) "[$localIp]" else localIp
        return "http://$host:${s.localPort}/g/$token"
    }

    @Synchronized
    fun stop() {
        runCatching { socket?.close() }
        socket = null
    }

    /** This phone's address as seen on the way to [host]:[port] (the TV). Blocking. */
    fun localAddressTowards(host: String, port: Int): String = Socket().use { s ->
        s.connect(InetSocketAddress(host, port), 3000)
        s.localAddress.hostAddress ?: throw java.io.IOException("no local address")
    }

    private fun newToken(): String {
        val b = ByteArray(18)
        SecureRandom().nextBytes(b)
        return b64(b)
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (e: Exception) { break }
            pool.execute { runCatching { handle(c) }; runCatching { c.close() } }
        }
    }

    private fun handle(sock: Socket) {
        sock.soTimeout = READ_TIMEOUT_MS
        val out = sock.getOutputStream()
        if (!CastServer.isLocal(sock.inetAddress)) return status(out, 403)
        val input = BufferedInputStream(sock.getInputStream())
        val requestLine = readLine(input) ?: return
        var range: String? = null
        while (true) {
            val h = readLine(input) ?: break
            if (h.isEmpty()) break
            if (h.startsWith("Range:", ignoreCase = true)) range = h.substringAfter(':').trim()
        }
        val parts = requestLine.split(' ')
        if (parts.size < 2 || parts[0] != "GET") return status(out, 405)
        val prefix = "/g/$token/"
        val target = parts[1]
        if (token.isEmpty() || !target.startsWith(prefix)) return status(out, 404)
        lastRequestAt = SystemClock.elapsedRealtime()
        val rest = target.removePrefix(prefix)
        val ctx = app ?: return status(out, 503)
        when {
            rest.startsWith("lookup?") -> lookupResponse(ctx, out, rest.substringAfter('?'))
            rest.startsWith("c/p/") -> servePlaylist(ctx, out, decode(rest.removePrefix("c/p/")) ?: return status(out, 404))
            rest.startsWith("c/s/") -> serveSegment(ctx, out, decode(rest.removePrefix("c/s/").substringBefore('.')) ?: return status(out, 404), range)
            else -> status(out, 404)
        }
    }

    private fun lookupResponse(ctx: Context, out: OutputStream, query: String) {
        val url = query.split('&').firstOrNull { it.startsWith("url=") }?.substringAfter('=')
            ?.let { URLDecoder.decode(it, "UTF-8") } ?: return status(out, 400)
        val d = Downloads.completed(ctx, url) ?: return status(out, 404)
        val info = Downloads.info(d) ?: return status(out, 404)
        val json = JSONObject()
            .put("stream", "/g/$token/c/p/" + b64(d.request.uri.toString().toByteArray()))
            .put("info", JSONObject(String(info.toJson(), Charsets.UTF_8)))
        send(out, 200, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun cacheSource(ctx: Context) = CacheDataSource.Factory()
        .setCache(Downloads.cache(ctx))
        .setUpstreamDataSourceFactory(PlaceholderDataSource.FACTORY) // stored data only
        .setCacheWriteDataSinkFactory(null)
        .createDataSource()

    private fun servePlaylist(ctx: Context, out: OutputStream, url: String) {
        val ds = cacheSource(ctx)
        val (text, base) = try {
            ds.open(DataSpec(Uri.parse(url)))
            String(DataSourceUtil.readToEnd(ds), Charsets.UTF_8) to (ds.uri?.toString() ?: url) // after redirects, as when downloaded
        } catch (e: Exception) {
            return status(out, 404)
        } finally {
            runCatching { ds.close() }
        }
        send(out, 200, "application/vnd.apple.mpegurl", rewrite(text, base, "/g/$token").toByteArray(Charsets.UTF_8))
    }

    private fun serveSegment(ctx: Context, out: OutputStream, url: String, range: String?) {
        val total = runCatching { ContentMetadata.getContentLength(Downloads.cache(ctx).getContentMetadata(url)) }
            .getOrDefault(C.LENGTH_UNSET.toLong())
        var start = 0L
        var end = -1L // inclusive, -1 = to the end
        if (range != null && range.startsWith("bytes=")) {
            val r = range.removePrefix("bytes=").substringBefore(',')
            start = r.substringBefore('-').toLongOrNull() ?: 0L
            end = r.substringAfter('-', "").toLongOrNull() ?: -1L
        }
        if (total >= 0 && start >= total && total > 0) return status(out, 416)
        val length = when {
            end >= start -> end - start + 1
            total >= 0 -> total - start
            else -> C.LENGTH_UNSET.toLong()
        }
        val ds = cacheSource(ctx)
        try {
            ds.open(DataSpec.Builder().setUri(url).setPosition(start).setLength(length).build())
        } catch (e: Exception) {
            runCatching { ds.close() }
            return status(out, 404)
        }
        try {
            val partial = range != null
            val head = StringBuilder()
                .append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                .append("Content-Type: ${contentType(url)}\r\n")
                .append("Accept-Ranges: bytes\r\n")
            if (length >= 0) head.append("Content-Length: $length\r\n")
            if (partial && length >= 0) head.append("Content-Range: bytes $start-${start + length - 1}/${if (total >= 0) total else "*"}\r\n")
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray(Charsets.US_ASCII))
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
            }
            out.flush()
        } finally {
            runCatching { ds.close() }
        }
    }

    private fun contentType(url: String) = when (ext(url)) {
        ".ts" -> "video/mp2t"
        ".aac" -> "audio/aac"
        ".mp4", ".m4s" -> "video/mp4"
        else -> "application/octet-stream"
    }

    // ---------------------------------------------------------------------
    // Playlists
    // ---------------------------------------------------------------------

    private val URI_ATTR = Regex("URI=\"([^\"]*)\"")

    /**
     * Points every link of an HLS playlist (variants, renditions, segments,
     * keys, init segments) to this server under [prefix]; relative links are
     * resolved against [base] exactly like the downloader did (the cache keys).
     */
    fun rewrite(text: String, base: String, prefix: String): String {
        var nextIsPlaylist = false
        return text.lines().joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> line
                t.startsWith("#") -> {
                    if (t.startsWith("#EXT-X-STREAM-INF")) nextIsPlaylist = true
                    val playlistTag = t.startsWith("#EXT-X-MEDIA:") || t.startsWith("#EXT-X-I-FRAME-STREAM-INF")
                    URI_ATTR.replace(line) { m ->
                        "URI=\"" + link(UriUtil.resolve(base, m.groupValues[1]), playlistTag, prefix) + "\""
                    }
                }
                else -> link(UriUtil.resolve(base, t), nextIsPlaylist, prefix).also { nextIsPlaylist = false }
            }
        }
    }

    private fun link(url: String, playlist: Boolean, prefix: String): String {
        val id = b64(url.toByteArray(Charsets.UTF_8))
        return if (playlist) "$prefix/c/p/$id" else "$prefix/c/s/$id${ext(url)}"
    }

    /** ".ts" etc. (helps the TV's player pick the format), or "". */
    private fun ext(url: String): String {
        val path = runCatching { URI(url).path }.getOrNull() ?: url.substringBefore('?')
        val e = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return if (e.length in 1..4 && e.all { it.isLetterOrDigit() }) ".$e" else ""
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun decode(s: String): String? = runCatching {
        String(Base64.decode(s, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
    }.getOrNull()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

    // ---------------------------------------------------------------------
    // HTTP helpers
    // ---------------------------------------------------------------------

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 8192) return null
        }
    }

    private fun status(out: OutputStream, code: Int) =
        send(out, code, "text/plain; charset=utf-8", code.toString().toByteArray())

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val reason = when (code) {
            200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"
            416 -> "Range Not Satisfiable"; else -> "Error"
        }
        runCatching {
            out.write("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
        }
    }

    // ---------------------------------------------------------------------
    // TV: client
    // ---------------------------------------------------------------------

    /** A downloaded episode the phone can stream: absolute playlist URL and what the phone knows about it. */
    data class Remote(val streamUrl: String, val info: DownloadInfo)

    /** Asks the phone at [source] for episode page [pageUrl]; null when it does not have it. Blocking. */
    fun lookup(source: String, pageUrl: String): Remote? {
        val c = (URL("$source/lookup?url=" + URLEncoder.encode(pageUrl, "UTF-8")).openConnection() as HttpURLConnection).apply {
            connectTimeout = 3000
            readTimeout = 5000
        }
        try {
            if (c.responseCode != 200) return null
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val info = DownloadInfo.parse(json.getJSONObject("info").toString().toByteArray(Charsets.UTF_8)) ?: return null
            return Remote(URI(source).resolve(json.getString("stream")).toString(), info)
        } finally {
            c.disconnect()
        }
    }
}
