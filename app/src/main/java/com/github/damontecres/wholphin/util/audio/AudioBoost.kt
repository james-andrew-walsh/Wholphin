@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.util.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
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
     * Whether encoded sound must be decoded in the app. Stays so once the boost has been on, because
     * changing it needs the player to be prepared again.
     */
    @Volatile
    internal var decode = initialLevel > 0
        private set

    /** Whether what is playing goes to the audio output encoded, and could be decoded instead */
    @Volatile
    internal var playingEncoded = false

    /**
     * Change the level, which is heard within about a second
     *
     * @return whether the player must be prepared again, because the sound has been going to the audio
     * output encoded and must be decoded now
     */
    fun setLevel(level: Int): Boolean {
        _level.value = level.coerceIn(0, AudioBoostParams.MAX_LEVEL)
        if (_level.value == 0 || decode) return false
        decode = true
        return playingEncoded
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
 * Once the boost has been on, refuses encoded sound such as Dolby Digital so that it is decoded in the
 * app, where it can be processed. If the device can't decode it, it goes to the audio output as usual.
 *
 * Turning the boost on or off only configures the audio output again, the player goes on.
 */
class AudioBoostSink(
    sink: AudioSink,
    private val audioBoost: AudioBoost,
    private val hasDecoder: (Format) -> Boolean,
) : ForwardingAudioSink(sink) {
    private val enabled get() = audioBoost.level.value > 0

    private var lastBuffer: ByteBuffer? = null
    private var config: AudioSinkConfig? = null
    private var configuredEnabled = false

    private fun isEncoded(format: Format) = format.sampleMimeType != MimeTypes.AUDIO_RAW

    private fun mustDecode(format: Format): Boolean = audioBoost.decode && isEncoded(format) && hasDecoder(format)

    override fun supportsFormat(format: Format): Boolean = !mustDecode(format) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (mustDecode(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (mustDecode(format)) AudioOffloadSupport.DEFAULT_UNSUPPORTED else super.getFormatOffloadSupport(format)

    override fun configure(audioSinkConfig: AudioSinkConfig) {
        config = audioSinkConfig
        configuredEnabled = enabled
        audioBoost.playingEncoded = isEncoded(audioSinkConfig.format) && hasDecoder(audioSinkConfig.format)
        super.configure(audioSinkConfig)
    }

    /** If the boost was turned on or off, configure again for it. Must be between two buffers. */
    private fun maybeConfigure() {
        val config = this.config ?: return
        if (enabled == configuredEnabled || isEncoded(config.format)) return
        configuredEnabled = enabled
        // This is in the middle of the stream, there is nothing to trim off the start
        val builder =
            AudioSinkConfig
                .Builder(
                    config.format
                        .buildUpon()
                        .setEncoderDelay(0)
                        .build(),
                ).setPreferredBufferSizeOverride(config.preferredBufferSizeOverride)
                .setOutputChannelMapping(config.outputChannelMapping)
                .setTimeline(config.timeline)
                .setMediaPeriodId(config.mediaPeriodId)
        try {
            super.configure(builder.build())
        } catch (e: AudioSink.ConfigurationException) {
            Timber.w(e, "Could not configure for the audio boost")
        }
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        // The same buffer is offered again until all of it is handled
        if (lastBuffer !== buffer) {
            lastBuffer = buffer
            maybeConfigure()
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
        config = null
        audioBoost.playingEncoded = false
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
