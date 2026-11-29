package com.github.damontecres.wholphin.util.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class AudioBoostDspTest {
    private val rate = 48_000

    private fun dsp(
        level: Int,
        channels: Int = 2,
        sampleRate: Int = rate,
    ) = AudioBoostDsp(sampleRate, channels, AudioBoostParams.forLevel(level))

    private fun linear(db: Double) = 10.0.pow(db / 20).toFloat()

    /** Several tones in the range of a voice, at this RMS level */
    private fun voice(
        frame: Int,
        rmsDb: Double,
    ): Float {
        val tones = doubleArrayOf(310.0, 620.0, 1130.0, 1870.0, 2600.0)
        val sum = tones.sumOf { sin(2 * PI * it * frame / rate) }
        return (linear(rmsDb) * sum * sqrt(2.0 / tones.size)).toFloat()
    }

    private fun rumble(
        frame: Int,
        rmsDb: Double,
    ): Float = (linear(rmsDb) * sqrt(2.0) * sin(2 * PI * 60 * frame / rate)).toFloat()

    /** The RMS level in dB of the left output over the frames from [from] */
    private fun AudioBoostDsp.run(
        frames: Int,
        channels: Int = 2,
        from: Int = frames / 2,
        sample: (frame: Int, channel: Int) -> Float,
    ): Double {
        val input = FloatArray(channels)
        val output = FloatArray(2)
        var energy = 0.0
        repeat(frames) { frame ->
            for (channel in 0 until channels) input[channel] = sample(frame, channel)
            process(input, output)
            assertTrue(output.all { it.isFinite() && abs(it) <= AudioBoostDsp.CEILING })
            if (frame >= from) energy += output[0] * output[0]
        }
        return 10 * log10(energy / (frames - from) + 1e-12)
    }

    @Test
    fun `Quiet dialogue gets louder with each level`() {
        val levels = (0..3).map { level -> dsp(level).run(rate * 10) { frame, _ -> voice(frame, -38.0) } }
        assertEquals(-38.0, levels[0], 0.5)
        assertTrue("$levels", levels[1] > levels[0] + 5)
        assertTrue("$levels", levels[2] > levels[1] + 3)
        assertTrue("$levels", levels[3] > levels[2] + 3)
    }

    @Test
    fun `The gap between quiet and loud gets smaller with each level`() {
        val gaps =
            (0..3).map { level ->
                val dsp = dsp(level, 6)
                val quiet = dsp.run(rate * 10, 6) { frame, channel -> if (channel == 2) voice(frame, -32.0) else 0f }
                val loud = dsp.run(rate * 3, 6, rate) { frame, channel -> if (channel < 2) voice(frame, -10.0) else 0f }
                loud - quiet
            }
        (1..3).forEach { assertTrue("$gaps", gaps[it] < gaps[it - 1] - 2) }
    }

    @Test
    fun `Nothing is ever over the ceiling`() {
        val random = Random(1)
        (1..8).forEach { channels ->
            (0..3).forEach { level ->
                dsp(level, channels).run(rate, channels) { frame, _ ->
                    // Full scale noise with sudden starts
                    if (frame / 4000 % 2 == 0) 0f else random.nextFloat() * 2 - 1
                }
            }
        }
    }

    @Test
    fun `Silence stays silent`() {
        (1..3).forEach { assertTrue(dsp(it).run(rate * 5) { _, _ -> 0f } < -100) }
    }

    @Test
    fun `Noise in a pause is not turned up`() {
        val dsp = dsp(3)
        dsp.run(rate * 10) { frame, _ -> voice(frame, -28.0) }
        val before = dsp.automaticGainDb
        dsp.run(rate * 20) { frame, _ -> voice(frame, -60.0) }
        assertEquals(before, dsp.automaticGainDb, 0.2f)
    }

    @Test
    fun `An explosion does not turn the dialogue down`() {
        val dsp = dsp(2, 6)
        dsp.run(rate * 10, 6) { frame, channel -> if (channel == 2) voice(frame, -32.0) else 0f }
        val before = dsp.automaticGainDb
        dsp.run(rate * 4, 6) { frame, channel ->
            when (channel) {
                0, 1 -> rumble(frame, -8.0)
                2 -> rumble(frame, -20.0)
                3 -> rumble(frame, -6.0)
                else -> 0f
            }
        }
        assertEquals(before, dsp.automaticGainDb, 1f)
    }

    @Test
    fun `Dialogue that is loud already is not turned up`() {
        val dsp = dsp(3)
        dsp.run(rate * 10) { frame, _ -> voice(frame, -12.0) }
        assertTrue("${dsp.automaticGainDb}", dsp.automaticGainDb < 1)
    }

    @Test
    fun `The center is favored over the other channels`() {
        val center = dsp(3, 6).run(rate * 2, 6) { frame, channel -> if (channel == 2) voice(frame, -40.0) else 0f }
        // As loud as the center is when it is mixed to both sides
        val side = dsp(3, 6).run(rate * 2, 6) { frame, channel -> if (channel < 2) voice(frame, -43.0) else 0f }
        assertTrue("$center $side", center > side + 3)
    }

    @Test
    fun `Both sides of stereo are kept apart`() {
        val dsp = dsp(2)
        val input = FloatArray(2)
        val output = FloatArray(2)
        var left = 0.0
        var right = 0.0
        repeat(rate) { frame ->
            input[0] = voice(frame, -30.0)
            dsp.process(input, output)
            left += output[0] * output[0]
            right += output[1] * output[1]
        }
        assertTrue(left > right * 10)
    }

    @Test
    fun `A new level is reached quickly`() {
        val dsp = dsp(1)
        dsp.run(rate * 5) { frame, _ -> voice(frame, -38.0) }
        assertEquals(6f, dsp.automaticGainDb, 0.2f)
        dsp.params = AudioBoostParams.forLevel(3)
        dsp.run(rate) { frame, _ -> voice(frame, -38.0) }
        assertEquals(14f, dsp.automaticGainDb, 0.2f)
    }

    @Test
    fun `The meter shows the dialogue before and after`() {
        val dsp = dsp(2)
        var calls = 0
        var before = 0f
        var after = 0f
        dsp.meterListener =
            AudioBoostDsp.MeterListener { b, a ->
                calls++
                before = b
                after = a
            }
        dsp.run(rate * 10) { frame, _ -> voice(frame, -36.0) }
        assertEquals(10 * AudioBoostDsp.BLOCKS_PER_SECOND, calls)
        assertEquals(-36f, before, 2f)
        assertTrue("$before $after", after > before + 8)
    }

    @Test
    fun `Other sample rates work`() {
        listOf(8_000, 22_050, 44_100, 96_000, 192_000).forEach { sampleRate ->
            (1..3).forEach { level ->
                val gain = dsp(level, 2, sampleRate).run(sampleRate) { frame, _ -> voice(frame, -40.0) }
                assertTrue("$sampleRate $level $gain", gain > -40 && gain < -10)
            }
        }
    }
}
