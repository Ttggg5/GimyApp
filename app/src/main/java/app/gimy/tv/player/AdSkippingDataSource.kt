package app.gimy.tv.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream

/**
 * Passes everything through, except HLS playlists: those are read whole and
 * run through [AdFilter] (when [enabled]) before the player parses them.
 */
@OptIn(UnstableApi::class)
class AdSkippingDataSource(
    private val upstream: DataSource,
    private val enabled: () -> Boolean,
    private val onFiltered: (segments: Int, seconds: Double) -> Unit,
) : DataSource {

    class Factory(
        private val upstream: DataSource.Factory,
        private val enabled: () -> Boolean,
        private val onFiltered: (Int, Double) -> Unit,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = AdSkippingDataSource(upstream.createDataSource(), enabled, onFiltered)
    }

    companion object {
        private const val MAX_PLAYLIST_BYTES = 8 shl 20
    }

    private var buffer: ByteArray? = null
    private var readPos = 0

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        buffer = null
        val length = upstream.open(dataSpec)
        val path = dataSpec.uri.path.orEmpty().lowercase()
        val whole = dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()
        if (!enabled() || !whole || !(path.endsWith(".m3u8") || path.endsWith(".m3u"))) return length

        val out = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        while (true) {
            val n = upstream.read(chunk, 0, chunk.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(chunk, 0, n)
            if (out.size() > MAX_PLAYLIST_BYTES) break
        }
        var bytes = out.toByteArray()
        val base = (upstream.uri ?: dataSpec.uri).toString() // after redirects: relative URIs resolve here
        val result = runCatching { AdFilter.filter(String(bytes, Charsets.UTF_8), base) }.getOrNull()
        if (result != null && result.removedSegments > 0) {
            bytes = result.text.toByteArray(Charsets.UTF_8)
            onFiltered(result.removedSegments, result.removedSeconds)
        }
        buffer = bytes
        readPos = 0
        return bytes.size.toLong()
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        val b = buffer ?: return upstream.read(target, offset, length)
        if (length == 0) return 0
        if (readPos >= b.size) return C.RESULT_END_OF_INPUT
        val n = minOf(length, b.size - readPos)
        System.arraycopy(b, readPos, target, offset, n)
        readPos += n
        return n
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        buffer = null
        upstream.close()
    }
}
