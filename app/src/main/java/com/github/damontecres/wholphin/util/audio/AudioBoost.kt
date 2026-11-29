@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.nio.ByteBuffer

/**
 * The audio boost of one player, see [AudioBoostDsp] for what it does
 */
class AudioBoost(
    initialLevel: Int,
) {
    private val _level = MutableStateFlow(initialLevel.coerceIn(0, AudioBoostParams.MAX_LEVEL))

    /** 0 is off */
    val level: StateFlow<Int> = _level.asStateFlow()

    val meter = AudioBoostMeter()

    val processor = AudioBoostProcessor(meter) { _level.value }

    /**
     * Change the level, which is heard within about a second
     *
     * @return whether the player must be prepared again, because the boost was turned on or off and
     * that changes what is sent to the audio output
     */
    fun setLevel(level: Int): Boolean {
        val previous = _level.value
        _level.value = level.coerceIn(0, AudioBoostParams.MAX_LEVEL)
        return (previous > 0) != (_level.value > 0)
    }

    /**
     * @param sink must use [processor]
     */
    fun wrap(
        context: Context,
        sink: AudioSink,
    ): AudioSink = AudioBoostSink(sink, this) { hasDecoder(context, it) }
}

/**
 * While the boost is on, refuses encoded sound such as Dolby Digital so that it is decoded in the app,
 * where it can be processed. If the device can't decode it, it goes to the audio output as usual.
 */
class AudioBoostSink(
    sink: AudioSink,
    private val audioBoost: AudioBoost,
    private val hasDecoder: (Format) -> Boolean,
) : ForwardingAudioSink(sink) {
    private val enabled get() = audioBoost.level.value > 0

    private fun mustDecode(format: Format): Boolean = enabled && format.sampleMimeType != MimeTypes.AUDIO_RAW && hasDecoder(format)

    override fun supportsFormat(format: Format): Boolean = !mustDecode(format) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (mustDecode(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (enabled) AudioOffloadSupport.DEFAULT_UNSUPPORTED else super.getFormatOffloadSupport(format)

    private var lastBuffer: ByteBuffer? = null

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        // The same buffer is offered again until all of it is handled
        if (lastBuffer !== buffer) {
            lastBuffer = buffer
            audioBoost.processor.setInputTime(presentationTimeUs)
        }
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (handled) lastBuffer = null
        return handled
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
        super.getCurrentPositionUs(sourceEnded).also {
            if (it != AudioSink.CURRENT_POSITION_NOT_SET) audioBoost.meter.setPosition(it)
        }

    override fun flush() {
        lastBuffer = null
        super.flush()
    }

    override fun reset() {
        lastBuffer = null
        super.reset()
    }
}

private fun hasDecoder(
    context: Context,
    format: Format,
): Boolean =
    try {
        MediaCodecUtil
            .getDecoderInfosSoftMatch(MediaCodecSelector.DEFAULT, format, false, false)
            .any { it.isFormatSupported(context, format) }
    } catch (e: MediaCodecUtil.DecoderQueryException) {
        Timber.w(e, "Could not look up decoders for %s", format.sampleMimeType)
        false
    }
