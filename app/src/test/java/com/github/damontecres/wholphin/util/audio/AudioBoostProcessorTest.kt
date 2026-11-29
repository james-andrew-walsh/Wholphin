@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import com.google.common.collect.ImmutableList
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

    private val delegate = mockk<AudioSink>(relaxed = true)

    private fun sink(audioBoost: AudioBoost): AudioSink {
        val sink = delegate
        every { sink.supportsFormat(any()) } returns true
        every { sink.getFormatSupport(any()) } returns AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        every { sink.getFormatOffloadSupport(any()) } returns
            AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        return AudioBoostSink(sink, audioBoost) { it.sampleMimeType != MimeTypes.AUDIO_DTS }
    }

    @Test
    fun `Encoded sound is decoded in the app once the boost has been on`() {
        val audioBoost = AudioBoost(0)
        val sink = sink(audioBoost)
        assertTrue(sink.supportsFormat(ac3))
        assertTrue(sink.getFormatOffloadSupport(ac3).isFormatSupported)

        sink.configure(AudioSinkConfig.Builder(ac3).build())
        // What plays now is not decoded, so it must start again
        assertTrue(audioBoost.setLevel(1))
        assertFalse(sink.supportsFormat(ac3))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(ac3))
        assertFalse(sink.getFormatOffloadSupport(ac3).isFormatSupported)
        assertTrue(sink.supportsFormat(pcm))

        // Never again after that
        assertFalse(audioBoost.setLevel(0))
        assertFalse(sink.supportsFormat(ac3))
        assertFalse(audioBoost.setLevel(1))
    }

    @Test
    fun `Sound the device can't decode is not started again for nothing`() {
        val audioBoost = AudioBoost(0)
        sink(audioBoost).configure(AudioSinkConfig.Builder(dts).build())
        assertFalse(audioBoost.setLevel(1))
    }

    @Test
    fun `Encoded sound the device can't decode is left alone`() {
        val sink = sink(AudioBoost(3))
        assertTrue(sink.supportsFormat(dts))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(dts))
    }

    @Test
    fun `Decoded sound never needs a new start`() {
        val audioBoost = AudioBoost(0)
        sink(audioBoost).configure(AudioSinkConfig.Builder(pcm).build())
        listOf(1, 3, 0, 0, 9).forEach { assertFalse(audioBoost.setLevel(it)) }
        assertEquals(3, audioBoost.level.value)
    }

    @Test
    fun `Turning it on or off configures the output again, between two buffers`() {
        val audioBoost = AudioBoost(0)
        val sink = sink(audioBoost)
        val configs = mutableListOf<AudioSinkConfig>()
        every { delegate.configure(capture(configs)) } returns Unit
        val results = ArrayDeque(listOf(true, false, true, true, true, true))
        every { delegate.handleBuffer(any(), any(), any()) } answers { results.removeFirst() }
        val format = pcm.buildUpon().setEncoderDelay(1_000).build()
        sink.configure(AudioSinkConfig.Builder(format).setPreferredBufferSizeOverride(7).build())

        val buffers = List(5) { ByteBuffer.allocate(4) }
        sink.handleBuffer(buffers[0], 0, 1)
        // Only part of this is handled when it is turned on
        assertFalse(sink.handleBuffer(buffers[1], 1, 1))
        audioBoost.setLevel(2)
        assertTrue(sink.handleBuffer(buffers[1], 1, 1))
        assertEquals(1, configs.size)

        sink.handleBuffer(buffers[2], 2, 1)
        assertEquals(2, configs.size)
        assertEquals(0, configs[1].format.encoderDelay)
        assertEquals(7, configs[1].preferredBufferSizeOverride)

        // Another level does not need it
        audioBoost.setLevel(3)
        sink.handleBuffer(buffers[3], 3, 1)
        assertEquals(2, configs.size)
        audioBoost.setLevel(0)
        sink.handleBuffer(buffers[4], 4, 1)
        assertEquals(3, configs.size)
    }

    @Test
    fun `A real output can be turned on and off while playing`() {
        val audioBoost = AudioBoost(0)
        val pipeline = AudioProcessingPipeline(ImmutableList.of(audioBoost.processor))

        fun configure(): AudioFormat = pipeline.configure(surround).also { pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT) }
        assertEquals(surround, configure())
        assertFalse(pipeline.isOperational)

        audioBoost.setLevel(2)
        assertEquals(stereo, configure())
        assertTrue(pipeline.isOperational)
        val input = sound(surround, 1_000)
        pipeline.queueInput(input)
        assertTrue(pipeline.output.hasRemaining())

        audioBoost.setLevel(0)
        // As the sink does, what is in it comes out before it changes
        assertEquals(surround, pipeline.configure(surround))
        pipeline.queueEndOfStream()
        while (!pipeline.isEnded) pipeline.output.let { it.position(it.limit()) }
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertFalse(pipeline.isOperational)
    }
}
