package app.gimy.tv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/**
 * "音量增強": many streams are mastered quietly. Raises the volume by [gainDb]
 * in the player's audio path, with a peak limiter so loud parts are turned
 * down just enough instead of clipping (instant attack, ~0.3 s release).
 * The gain can change while playing.
 */
@OptIn(UnstableApi::class)
class VolumeBoost : BaseAudioProcessor() {

    companion object {
        /** Preference ("gimy" prefs): boost in dB, 0 = off. */
        const val PREF = "volume_boost_db"

        /** Slider range: 0 (off) … [MAX_DB], 1 dB steps. */
        const val MAX_DB = 15
        private const val LIMIT = 0.97f // just below full scale
        private const val RELEASE_SECONDS = 0.3

        fun savedDb(context: Context): Int =
            context.getSharedPreferences("gimy", Context.MODE_PRIVATE).getInt(PREF, 0).coerceIn(0, MAX_DB)

        fun save(context: Context, db: Int) =
            context.getSharedPreferences("gimy", Context.MODE_PRIVATE).edit().putInt(PREF, db).apply()

        fun label(db: Int): String = if (db <= 0) "關" else "+$db dB"

        /**
         * Binds `view_volume_slider` to [initial] dB; [onChange] gets every step
         * (live, while dragging or with left / right on a remote).
         */
        fun bindSlider(view: android.view.View, initial: Int, textColor: Int, onChange: (Int) -> Unit) {
            val value = view.findViewById<android.widget.TextView>(app.gimy.tv.R.id.volumeValue)
            val seek = view.findViewById<android.widget.SeekBar>(app.gimy.tv.R.id.volumeSeek)
            listOf(app.gimy.tv.R.id.volumeValue, app.gimy.tv.R.id.volumeMin, app.gimy.tv.R.id.volumeMax, app.gimy.tv.R.id.volumeHint)
                .forEach { view.findViewById<android.widget.TextView>(it).setTextColor(textColor) }
            seek.max = MAX_DB
            seek.keyProgressIncrement = 1
            seek.progress = initial.coerceIn(0, MAX_DB)
            value.text = label(seek.progress)
            seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                    value.text = label(progress)
                    if (fromUser) onChange(progress)
                }

                override fun onStartTrackingTouch(s: android.widget.SeekBar) = Unit
                override fun onStopTrackingTouch(s: android.widget.SeekBar) = Unit
            })
        }

        fun factor(db: Int): Float = 10.0.pow(db / 20.0).toFloat()
    }

    @Volatile private var gain = 1f
    private var current = 1f      // gain applied now (lower while limiting)
    private var release = 1f      // per-frame step back towards [gain]

    var gainDb: Int = 0
        set(value) {
            field = value
            gain = factor(value)
        }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            return AudioFormat.NOT_SET // e.g. passthrough: leave it alone
        }
        release = (1 - exp(-1.0 / (RELEASE_SECONDS * inputAudioFormat.sampleRate))).toFloat()
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val format = inputAudioFormat
        val float = format.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (float) 4 else 2
        val channels = format.channelCount.coerceAtLeast(1)
        val frameBytes = channels * bytesPerSample
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val frames = input.remaining() / frameBytes
        val out = replaceOutputBuffer(frames * frameBytes)
        val target = gain
        if (target == 1f && current == 1f) {
            // Off: copy as is.
            val end = input.position() + frames * frameBytes
            val slice = input.duplicate().also { it.limit(end) }
            out.put(slice)
            input.position(input.limit())
            out.flip()
            return
        }
        val frame = FloatArray(channels)
        repeat(frames) {
            var peak = 0f
            for (c in 0 until channels) {
                val v = if (float) input.float else input.short / 32768f
                frame[c] = v
                peak = maxOf(peak, abs(v))
            }
            val desired = if (peak * target > LIMIT) LIMIT / peak else target
            current = if (desired < current) desired else current + (desired - current) * release
            for (c in 0 until channels) {
                val v = (frame[c] * current).coerceIn(-1f, 1f)
                if (float) out.putFloat(v) else out.putShort((v * 32767f).toInt().toShort())
            }
        }
        input.position(input.limit()) // a partial frame (never expected) is dropped
        out.flip()
    }

    override fun onFlush() {
        current = gain
    }

    override fun onReset() {
        current = 1f
    }
}
