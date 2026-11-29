@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class AudioBoostProcessorTest {
    private var level = 2
    private val meter = AudioBoostMeter()
    private var processor = AudioBoostProcessor(meter) { level }

    private val stereo = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
    private val surround = AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT)

    private fun start(format: AudioFormat) {
        processor.configure(format)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }

    private fun sound(
        format: AudioFormat,
        frames: Int,
        firstFrame: Int = 0,
    ): ByteBuffer =
        ByteBuffer.allocateDirect(frames * format.bytesPerFrame).order(ByteOrder.nativeOrder()).apply {
            repeat(frames) { frame ->
                val sample = (3000 * sin(2 * PI * 700 * (firstFrame + frame) / format.sampleRate)).toInt().toShort()
                repeat(format.channelCount) { putShort(sample) }
            }
            flip()
        }

    private fun drain(): List<Short> {
        val output = processor.output
        return buildList { while (output.hasRemaining()) add(output.getShort()) }
    }

    private fun process(
        format: AudioFormat,
        vararg frames: Int,
    ): List<Short> {
        start(format)
        val result = mutableListOf<Short>()
        var frame = 0
        frames.forEach {
            val input = sound(format, it, frame)
            frame += it
            processor.queueInput(input)
            assertFalse(input.hasRemaining())
            result += drain()
        }
        processor.queueEndOfStream()
        result += drain()
        assertTrue(processor.isEnded)
        return result
    }

    @Test
    fun `Off is inactive`() {
        level = 0
        start(stereo)
        assertFalse(processor.isActive)
    }

    @Test
    fun `Surround becomes stereo`() {
        assertEquals(stereo, processor.configure(surround))
        assertTrue(processor.isActive)
    }

    @Test
    fun `Sound that can't be processed is left alone`() {
        processor.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        assertFalse(processor.isActive)
        processor.configure(AudioFormat(48_000, 12, C.ENCODING_PCM_16BIT))
        assertFalse(processor.isActive)
    }

    @Test
    fun `The output is as long as the input`() {
        assertEquals(2 * 10_000, process(stereo, 10_000).size)
        assertEquals(2 * 10_000, process(surround, 10_000).size)
        // Shorter than the delay
        assertEquals(2 * 100, process(stereo, 100).size)
        assertEquals(0, process(stereo).size)
    }

    @Test
    fun `The output is in step with the input`() {
        val output = process(stereo, 9_600)
        val input = sound(stereo, 9_600).asShortBuffer()
        // Where the input is zero and rising, so is the output, give or take the filters
        val crossing = (1 until 9_600).last { input.get(2 * (it - 1)) < 0 && input.get(2 * it) >= 0 && it < 9_000 }
        assertTrue((crossing - 4..crossing + 4).any { output[2 * (it - 1)] < 0 && output[2 * it] >= 0 })
    }

    @Test
    fun `The size of the buffers makes no difference`() {
        val one = process(surround, 5_000)
        processor = AudioBoostProcessor(meter) { level }
        assertEquals(one, process(surround, 1, 7, 992, 3_000, 1_000))
    }

    @Test
    fun `Turning it on after it was off works with the same format`() {
        level = 0
        start(stereo)
        level = 1
        start(stereo)
        processor.queueInput(sound(stereo, 1_000))
        assertEquals(2 * (1_000 - 240), drain().size)
    }

    @Test
    fun `Nothing from before a seek is heard after it`() {
        start(stereo)
        processor.queueInput(sound(stereo, 1_000))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertFalse(processor.output.hasRemaining())
        val silence = ByteBuffer.allocateDirect(1_000 * stereo.bytesPerFrame).order(ByteOrder.nativeOrder())
        processor.queueInput(silence)
        assertEquals(List<Short>(2 * 760) { 0 }, drain())
    }

    @Test
    fun `The meter follows what is heard`() {
        start(stereo)
        assertNull(meter.current())
        processor.setInputTime(1_000_000)
        processor.queueInput(sound(stereo, 48_000))
        assertNull(meter.current())
        // Processed already, but not heard yet
        meter.setPosition(900_000)
        assertNull(meter.current())
        meter.setPosition(1_500_000)
        val levels = meter.current()!!
        assertTrue("$levels", levels.afterDb > levels.beforeDb)
        meter.setPosition(5_000_000)
        assertNull(meter.current())
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        meter.setPosition(1_500_000)
        assertNull(meter.current())
    }

    private val ac3 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build()
    private val dts = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS).build()
    private val pcm =
        Format
            .Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build()

    private fun sink(audioBoost: AudioBoost): AudioSink {
        val sink = mockk<AudioSink>()
        every { sink.supportsFormat(any()) } returns true
        every { sink.getFormatSupport(any()) } returns AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        every { sink.getFormatOffloadSupport(any()) } returns
            AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        return AudioBoostSink(sink, audioBoost) { it.sampleMimeType != MimeTypes.AUDIO_DTS }
    }

    @Test
    fun `Encoded sound is decoded in the app only while the boost is on`() {
        val audioBoost = AudioBoost(0)
        val sink = sink(audioBoost)
        assertTrue(sink.supportsFormat(ac3))
        assertTrue(sink.getFormatOffloadSupport(ac3).isFormatSupported)

        assertTrue(audioBoost.setLevel(1))
        assertFalse(sink.supportsFormat(ac3))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(ac3))
        assertFalse(sink.getFormatOffloadSupport(ac3).isFormatSupported)
        assertTrue(sink.supportsFormat(pcm))
    }

    @Test
    fun `Encoded sound the device can't decode is left alone`() {
        val sink = sink(AudioBoost(3))
        assertTrue(sink.supportsFormat(dts))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(dts))
    }

    @Test
    fun `Only turning it on or off needs a new start`() {
        val audioBoost = AudioBoost(1)
        assertFalse(audioBoost.setLevel(3))
        assertTrue(audioBoost.setLevel(0))
        assertFalse(audioBoost.setLevel(0))
        assertTrue(audioBoost.setLevel(9))
        assertEquals(3, audioBoost.level.value)
    }
}
