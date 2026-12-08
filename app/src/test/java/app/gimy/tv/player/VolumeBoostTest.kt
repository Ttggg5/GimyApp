package app.gimy.tv.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class VolumeBoostTest {

    private fun pcm(samples: ShortArray): ByteBuffer =
        ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder()).also { b ->
            samples.forEach { b.putShort(it) }
            b.flip()
        }

    private fun run(p: VolumeBoost, samples: ShortArray): ShortArray {
        p.queueInput(pcm(samples))
        val out = p.output.order(ByteOrder.nativeOrder())
        return ShortArray(out.remaining() / 2) { out.short }
    }

    private fun boost(db: Int) = VolumeBoost().apply {
        gainDb = db
        configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        flush()
    }

    @Test
    fun offPassesThrough() {
        val input = ShortArray(400) { ((it * 97) % 20000 - 10000).toShort() }
        assertTrue(input.contentEquals(run(boost(0), input)))
    }

    @Test
    fun quietAudioGetsLouder() {
        val input = ShortArray(400) { if (it % 2 == 0) 1000 else -1000 }
        val out = run(boost(6), input)
        // +6 dB is about twice as loud.
        assertTrue(out.all { abs(abs(it.toInt()) - 1995) <= 2 })
    }

    @Test
    fun loudPartsAreLimitedNotClipped() {
        val input = ShortArray(4000) { if (it % 2 == 0) 30000 else -30000 }
        val out = run(boost(12), input)
        val max = out.maxOf { abs(it.toInt()) }
        assertTrue("peak $max", max <= 32000 && max >= 31000)
    }

    @Test
    fun gainChangesWhilePlaying() {
        val p = boost(0)
        val input = ShortArray(200) { 1000 }
        assertEquals(1000, run(p, input).last().toInt())
        p.gainDb = 12
        // Rises smoothly to +12 dB (about x4): there after two seconds of audio.
        var last = 0
        repeat(100) { last = run(p, ShortArray(1920) { 1000 }).last().toInt() }
        assertTrue("got $last", last in 3900..3990)
    }

    @Test
    fun otherFormatsAreLeftAlone() {
        val p = VolumeBoost().apply { gainDb = 6 }
        p.configure(AudioFormat(48_000, 2, C.ENCODING_AC3))
        assertTrue(!p.isActive)
    }
}
