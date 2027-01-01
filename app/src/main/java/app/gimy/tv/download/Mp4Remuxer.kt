package app.gimy.tv.download

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Puts a downloaded HLS stream (MPEG-TS segments) into an MP4 file without
 * decoding anything: the H.264 / H.265 frames and audio packets are copied.
 *
 * Not Media3 Transformer: it stops with "Format changes are not supported"
 * when the parts between discontinuities differ (resolution, sample rate,
 * an ad that was not filtered), which real lines do. Here the video's
 * settings travel inside the stream, so a change of resolution just plays.
 * A short part whose sound is in another format (an inserted ad) is left out.
 */
@OptIn(UnstableApi::class)
class Mp4Remuxer(
    private val source: DataSource.Factory,
    private val cancelled: () -> Boolean = { false },
    private val progress: (Int) -> Unit = {},
) {
    /** A reason that can be shown to the user. */
    class Unsupported(message: String) : IOException(message)

    class Cancelled : IOException("已取消")

    private class Part(val urls: List<DataSpec>, val durationUs: Long)

    private class Sample(val video: Boolean, val timeUs: Long, val flags: Int, val data: ByteArray)

    private companion object {
        /** Longer parts are never left out. */
        const val MAX_SKIPPED_US = 120_000_000L
        const val PENDING_SAMPLES = 150
    }

    /**
     * Streams with frame delimiters are read as the player reads them; one
     * without them needs the reader to find the frames itself (which would cut
     * delimited frames in two). Decided from the first part.
     */
    private var findFrames = false

    private var segmentsDone = 0
    private var segmentsTotal = 1
    private var lastPercent = -1

    /** Blocking. [playlistUrl]: the address the download was made from. */
    fun remux(playlistUrl: Uri, out: File) {
        val parts = parts(playlistUrl)
        segmentsTotal = parts.sumOf { it.urls.size }

        // The main format is that of the longest part (the first one may be an ad).
        val main = parts.maxByOrNull { it.durationUs }!!
        var probe = probe(main)
        if (probe.videoFrames == 0) {
            findFrames = true
            probe = probe(main)
        }
        val reference = probe.formats
        val videoFormat = reference.first ?: throw Unsupported("影片裡找不到影像")
        val audioFormat = reference.second
        // Checked here: the muxer would only fail at the very end.
        if (videoFormat.sampleMimeType !in Mp4Muxer.SUPPORTED_VIDEO_SAMPLE_MIME_TYPES) throw Unsupported(cannot("影像", videoFormat))
        if (audioFormat != null && audioFormat.sampleMimeType !in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES) throw Unsupported(cannot("聲音", audioFormat))

        FileOutputStream(out).use { stream ->
            val muxer = Mp4Muxer.Builder(stream).build()
            var complete = false
            try {
                val writer = Writer(muxer, videoFormat, audioFormat)
                for (part in parts) {
                    val own = if (part === main) reference else probe(part).formats
                    if (!fits(own, reference)) {
                        if (part.durationUs > MAX_SKIPPED_US) throw Unsupported("影片中途換了聲音或編碼格式")
                        advance(part.urls.size)
                        continue
                    }
                    copy(part, writer)
                }
                if (writer.videoSamples == 0) throw Unsupported("影片裡沒有可用的畫面")
                complete = true
            } finally {
                // Keep the real error when closing a half-written file fails too.
                if (complete) muxer.close() else runCatching { muxer.close() }
            }
        }
    }

    private fun cannot(what: String, format: Format) = "${what}格式（${format.sampleMimeType?.substringAfter('/')?.uppercase()}）不支援匯出"

    private fun fits(part: Pair<Format?, Format?>, main: Pair<Format?, Format?>): Boolean {
        val (video, audio) = part
        val mainAudio = main.second
        if (video != null && video.sampleMimeType != main.first?.sampleMimeType) return false
        return audio == null || mainAudio == null || (audio.sampleMimeType == mainAudio.sampleMimeType &&
            audio.sampleRate == mainAudio.sampleRate && audio.channelCount == mainAudio.channelCount)
    }

    // ---------------------------------------------------------------------
    // Playlist
    // ---------------------------------------------------------------------

    private fun bytes(spec: DataSpec): Pair<ByteArray, Uri> {
        val ds = source.createDataSource()
        val input = DataSourceInputStream(ds, spec)
        return try {
            input.open()
            input.readBytes() to (ds.uri ?: spec.uri) // after redirects, as when downloaded
        } finally {
            input.close()
        }
    }

    private fun parts(url: Uri): List<Part> {
        val (text, base) = bytes(DataSpec(url))
        val playlist = HlsPlaylistParser().parse(base, text.inputStream())
        if (playlist is HlsMultivariantPlaylist) {
            // The best quality that was downloaded.
            val variants = playlist.variants.sortedByDescending { it.format.bitrate }
            if (playlist.audios.any { it.url != null }) throw Unsupported("聲音和影像分開的格式不支援匯出")
            var error: Exception? = null
            for (v in variants) {
                try {
                    return parts(v.url)
                } catch (e: Unsupported) {
                    throw e
                } catch (e: Exception) {
                    error = e
                }
            }
            throw error ?: Unsupported("播放清單是空的")
        }
        playlist as HlsMediaPlaylist
        if (playlist.segments.isEmpty()) throw Unsupported("播放清單是空的")
        return playlist.segments.groupBy { it.relativeDiscontinuitySequence }.values.map { segments ->
            Part(
                segments.map { s ->
                    if (s.fullSegmentEncryptionKeyUri != null) throw Unsupported("加密的影片不支援匯出")
                    if (s.initializationSegment != null) throw Unsupported("這種影片格式（fMP4）不支援匯出")
                    val spec = DataSpec.Builder().setUri(UriUtil.resolveToUri(base.toString(), s.url))
                    if (s.byteRangeLength != C.LENGTH_UNSET.toLong()) spec.setPosition(s.byteRangeOffset).setLength(s.byteRangeLength)
                    spec.build()
                },
                segments.sumOf { it.durationUs },
            )
        }
    }

    // ---------------------------------------------------------------------
    // MPEG-TS -> samples
    // ---------------------------------------------------------------------

    /** The segments of a part as one stream. */
    private inner class Segments(private val specs: List<DataSpec>, private val counted: Boolean) : DataReader {
        private var next = 0
        private var current: ByteArray? = null
        private var position = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            var data = current
            while (data == null || position >= data.size) {
                if (data != null && counted) advance(1)
                current = null
                if (next >= specs.size) return C.RESULT_END_OF_INPUT
                if (cancelled()) throw Cancelled()
                data = bytes(specs[next++]).first
                current = data
                position = 0
            }
            val n = minOf(length, data.size - position)
            System.arraycopy(data, position, buffer, offset, n)
            position += n
            return n
        }
    }

    /** One track of the TS: collects bytes, hands out whole frames. */
    private class Track(private val onFormat: (Format) -> Unit, private val onSample: (Long, Int, ByteArray) -> Unit) : TrackOutput {
        private var buffer = ByteArray(1 shl 18)
        private var size = 0

        private fun room(more: Int) {
            if (size + more > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + more))
        }

        override fun format(format: Format) = onFormat(format)

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            room(length)
            val n = input.read(buffer, size, length)
            if (n > 0) size += n
            return n
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            room(length)
            data.readBytes(buffer, size, length)
            size += length
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val end = this.size - offset
            val start = end - size
            if (start < 0) return
            onSample(timeUs, flags, buffer.copyOfRange(start, end))
            System.arraycopy(buffer, end, buffer, 0, offset)
            this.size = offset
        }
    }

    /** Runs the TS extractor over [reader] until [stop] or the end. */
    private fun extract(reader: DataReader, onFormat: (Boolean, Format) -> Unit, onSample: (Sample) -> Unit, stop: () -> Boolean) {
        var flags = DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
        if (findFrames) flags = flags or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        val extractor = TsExtractor(TsExtractor.MODE_HLS, TimestampAdjuster(0), DefaultTsPayloadReaderFactory(flags))
        extractor.init(object : ExtractorOutput {
            private var videoId = -1
            private var audioId = -1

            override fun track(id: Int, type: Int): TrackOutput {
                if (type == C.TRACK_TYPE_VIDEO && videoId == -1) videoId = id
                if (type == C.TRACK_TYPE_AUDIO && audioId == -1) audioId = id
                if (id != videoId && id != audioId) return androidx.media3.extractor.DiscardingTrackOutput()
                val video = id == videoId
                return Track({ onFormat(video, it) }) { t, flags, data -> onSample(Sample(video, t, flags, data)) }
            }

            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        val input = DefaultExtractorInput(reader, 0, C.LENGTH_UNSET.toLong())
        val holder = PositionHolder()
        try {
            while (!stop() && extractor.read(input, holder) != Extractor.RESULT_END_OF_INPUT) Unit
        } finally {
            extractor.release()
        }
    }

    private class Probe(val formats: Pair<Format?, Format?>, val videoFrames: Int)

    /** Video and audio format of a part, read from its first segment. */
    private fun probe(part: Part): Probe {
        var video: Format? = null
        var audio: Format? = null
        var frames = 0
        extract(
            Segments(part.urls.take(1), counted = false),
            { isVideo, f -> if (isVideo) { if (f.initializationData.isNotEmpty()) video = f } else if (f.sampleRate > 0) audio = f },
            { if (it.video) frames++ },
        ) { video != null && audio != null && frames > 0 }
        return Probe(video to audio, frames)
    }

    // ---------------------------------------------------------------------
    // Samples -> MP4
    // ---------------------------------------------------------------------

    private class Writer(private val muxer: Mp4Muxer, videoFormat: Format, audioFormat: Format?) {
        private val video = muxer.addTrack(videoFormat)
        private val audio = audioFormat?.let { muxer.addTrack(it) }
        private val audioFrameUs = audioFormat?.let { 1024L * 1_000_000 / it.sampleRate } ?: 0L
        private var videoFrameUs = 40_000L
        private var lastVideoUs = Long.MIN_VALUE
        private var lastAudioUs = Long.MIN_VALUE
        var endUs = 0L
            private set
        var videoSamples = 0
            private set

        fun write(s: Sample, timeUs: Long) {
            if (s.video) {
                val step = timeUs - lastVideoUs
                if (lastVideoUs != Long.MIN_VALUE && step in 8_000..100_000) videoFrameUs = step
                lastVideoUs = timeUs
                videoSamples++
                endUs = maxOf(endUs, timeUs + videoFrameUs)
            } else {
                if (audio == null || timeUs <= lastAudioUs) return // must only go forward
                lastAudioUs = timeUs
                endUs = maxOf(endUs, timeUs + audioFrameUs)
            }
            muxer.writeSampleData(if (s.video) video else audio!!, ByteBuffer.wrap(s.data), BufferInfo(timeUs, s.data.size, s.flags and C.BUFFER_FLAG_KEY_FRAME))
        }

        val hasAudio: Boolean get() = audio != null
    }

    /** Copies a part; its clock starts where the previous part ended. */
    private fun copy(part: Part, writer: Writer) {
        val startUs = writer.endUs
        val pending = ArrayList<Sample>()
        var shift: Long? = null

        fun flush() {
            if (pending.isEmpty()) return
            val offset = startUs - pending.minOf { it.timeUs }
            shift = offset
            pending.forEach { writer.write(it, it.timeUs + offset) }
            pending.clear()
        }

        extract(Segments(part.urls, counted = true), { _, _ -> }, { s ->
            val offset = shift
            if (offset != null) writer.write(s, s.timeUs + offset)
            else {
                pending += s
                // Enough to know the earliest time of both tracks.
                if (pending.size >= PENDING_SAMPLES || (writer.hasAudio && pending.size >= 4 && pending.any { it.video } && pending.any { !it.video })) flush()
            }
        }) { false }
        flush()
    }

    private fun advance(segments: Int) {
        segmentsDone += segments
        val percent = (segmentsDone * 100 / segmentsTotal).coerceIn(0, 99)
        if (percent != lastPercent) {
            lastPercent = percent
            progress(percent)
        }
    }
}
