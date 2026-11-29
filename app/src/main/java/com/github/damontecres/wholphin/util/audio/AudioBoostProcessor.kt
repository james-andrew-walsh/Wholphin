@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Runs [AudioBoostDsp] on the decoded sound before it goes to the audio output
 *
 * Inactive, so without any effect, if the level is 0 when the output is configured. The output has as
 * many frames as the input and is in step with it: the delay is dropped from the start and added to the
 * end.
 *
 * Used from the playback thread.
 *
 * @param getLevel the current level
 */
class AudioBoostProcessor(
    private val meter: AudioBoostMeter,
    private val getLevel: () -> Int,
) : BaseAudioProcessor() {
    private var dsp: AudioBoostDsp? = null
    private var dspFormat: AudioFormat = AudioFormat.NOT_SET
    private var samples = FloatArray(0)
    private val frame = FloatArray(2)
    private var framesToDrop = 0
    private var queuedAny = false

    // The time in the stream of the sound being processed
    private var bufferTimeUs = 0L
    private var framesInBuffer = 0L

    /** Set the time in the stream of the next input */
    fun setInputTime(timeUs: Long) {
        bufferTimeUs = timeUs
        framesInBuffer = 0L
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (getLevel() <= 0 ||
            inputAudioFormat.encoding != C.ENCODING_PCM_16BIT ||
            inputAudioFormat.channelCount !in 1..AudioBoostDsp.MAX_CHANNELS
        ) {
            AudioFormat.NOT_SET
        } else {
            AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
        }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val dsp = checkNotNull(this.dsp)
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        if (frames == 0) return
        queuedAny = true
        dsp.params = AudioBoostParams.forLevel(getLevel())
        val output = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame)
        repeat(frames) {
            for (channel in samples.indices) {
                samples[channel] = inputBuffer.getShort() / FULL_SCALE
            }
            framesInBuffer++
            dsp.process(samples, frame)
            output.putFrame()
        }
        output.flip()
    }

    override fun onQueueEndOfStream() {
        val dsp = this.dsp ?: return
        if (!queuedAny) return
        queuedAny = false
        // The last of the sound is still in the delay
        samples.fill(0f)
        val output = replaceOutputBuffer(dsp.latencyFrames * outputAudioFormat.bytesPerFrame)
        repeat(dsp.latencyFrames) {
            dsp.process(samples, frame)
            output.putFrame()
        }
        output.flip()
    }

    private fun ByteBuffer.putFrame() {
        if (framesToDrop > 0) {
            framesToDrop--
            return
        }
        putShort((frame[0] * FULL_SCALE).roundToInt().toShort())
        putShort((frame[1] * FULL_SCALE).roundToInt().toShort())
    }

    override fun onFlush() {
        meter.clear()
        if (!isActive) {
            dsp = null
        } else if (dsp == null || dspFormat != inputAudioFormat) {
            val format = inputAudioFormat
            dspFormat = format
            samples = FloatArray(format.channelCount)
            dsp =
                AudioBoostDsp(
                    format.sampleRate,
                    format.channelCount,
                    AudioBoostParams.forLevel(getLevel()),
                ).apply {
                    meterListener =
                        AudioBoostDsp.MeterListener { beforeDb, afterDb ->
                            val offsetUs = framesInBuffer * C.MICROS_PER_SECOND / format.sampleRate
                            meter.add(bufferTimeUs + offsetUs, beforeDb, afterDb)
                        }
                }
        } else {
            dsp?.reset()
        }
        framesToDrop = dsp?.latencyFrames ?: 0
        queuedAny = false
        framesInBuffer = 0L
    }

    override fun onReset() {
        meter.clear()
        dsp = null
        dspFormat = AudioFormat.NOT_SET
    }

    companion object {
        private const val FULL_SCALE = 32768f
    }
}
