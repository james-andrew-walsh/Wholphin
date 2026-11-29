package com.github.damontecres.wholphin.util.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How strongly [AudioBoostDsp] works. All values are in decibels unless noted.
 *
 * @property targetDb the speech level the automatic gain aims for
 * @property maxGainDb the most the automatic gain may add
 * @property centerDb lift of the center, where dialogue is mixed
 * @property sidesDb change of everything that is not the center
 * @property presenceDb lift of the frequencies that make consonants clear
 * @property rumbleDb change of the lowest frequencies of the center
 * @property ratio how hard what is louder than the speech is held back, 1 is not at all
 */
data class AudioBoostParams(
    val targetDb: Float,
    val maxGainDb: Float,
    val centerDb: Float,
    val sidesDb: Float,
    val presenceDb: Float,
    val rumbleDb: Float,
    val ratio: Float,
) {
    companion object {
        const val MAX_LEVEL = 3

        private val LEVELS =
            listOf(
                AudioBoostParams(-27f, 0f, 0f, 0f, 0f, 0f, 1f),
                AudioBoostParams(-24f, 6f, 1f, -0.5f, 1.5f, -1f, 2f),
                AudioBoostParams(-21f, 10f, 2f, -1f, 2.5f, -2f, 3f),
                AudioBoostParams(-18f, 14f, 3f, -2f, 3.5f, -3f, 4f),
            )

        fun forLevel(level: Int): AudioBoostParams = LEVELS[level.coerceIn(0, MAX_LEVEL)]
    }
}

/**
 * Makes quiet sound louder and loud sound less so, led by the speech. It works on the decoded
 * samples, so it is the same on every device and whatever the sound is played through.
 *
 * - Any layout is mixed to stereo, as a center (where dialogue is) and the rest
 * - The center is lifted a little and its speech frequencies made clearer
 * - An automatic gain brings the speech to a target level. It is measured on the speech frequencies of
 * the center, barely follows sound that is not speech and holds during silence, so it neither turns
 * up the noise in a pause nor turns the dialogue down because of an explosion
 * - A compressor holds back what is then louder than the speech
 * - A limiter that looks ahead keeps every sample below full scale
 *
 * The output is [latencyFrames] behind the input. Not thread safe.
 */
class AudioBoostDsp(
    private val sampleRate: Int,
    private val channelCount: Int,
    params: AudioBoostParams,
) {
    /**
     * Receives the level of the dialogue, [BLOCKS_PER_SECOND] times a second
     */
    fun interface MeterListener {
        /**
         * @param beforeDb the level of the input, full scale being 0
         * @param afterDb the level with what the boost is doing to it
         */
        fun onLevel(
            beforeDb: Float,
            afterDb: Float,
        )
    }

    var meterListener: MeterListener? = null

    private val centerTone = List(2) { Biquad() }
    private val detectorFilters = List(2) { Biquad() }
    private val sidechainLeft = Biquad()
    private val sidechainRight = Biquad()
    private val limiter = LookaheadLimiter(max(1, sampleRate * LOOKAHEAD_MS / 1000), sampleRate)

    private var centerGain = 1f
    private var sidesGain = 1f
    private var compressorThresholdDb = 0f

    // Automatic gain. This is kept on a reset, it is still the same title after a seek
    private var speechDb = TYPICAL_SPEECH_DB
    private var gainDb = 0f
    private var catchingUp = false
    private val blockFrames = max(1, sampleRate / BLOCKS_PER_SECOND)
    private val blockSeconds = blockFrames / sampleRate.toFloat()
    private var blockPosition = 0
    private var speechEnergy = 0.0
    private var totalEnergy = 0.0

    // Compressor
    private val attack = smoothing(0.005f)
    private val release = smoothing(0.2f)
    private var envelope = 0f
    private var stepPosition = 0
    private var gain = 1f
    private var gainStep = 0f

    val latencyFrames: Int get() = limiter.latencyFrames

    /** The gain the automatic gain is applying now */
    val automaticGainDb: Float get() = gainDb

    var params: AudioBoostParams = params
        set(value) {
            if (field != value) {
                field = value
                applyParams()
                // The change was asked for, so get there without the usual patience
                catchingUp = true
            }
        }

    init {
        require(sampleRate > 0)
        require(channelCount in 1..MAX_CHANNELS)
        detectorFilters[0].highPass(250f, 0.7f, sampleRate)
        detectorFilters[1].lowPass(4000f, 0.7f, sampleRate)
        sidechainLeft.highPass(120f, 0.7f, sampleRate)
        sidechainRight.highPass(120f, 0.7f, sampleRate)
        applyParams()
        gainDb = wantedGainDb()
        gain = dbToLinear(gainDb)
    }

    private fun applyParams() {
        // Stereo has no center channel, what is in both channels also holds music. So go easier on it
        val amount = if (hasCenterChannel(channelCount)) 1f else 0.5f
        centerGain = dbToLinear(params.centerDb * amount)
        sidesGain = dbToLinear(params.sidesDb * amount)
        centerTone[0].peaking(2500f, 0.8f, params.presenceDb, sampleRate)
        centerTone[1].lowShelf(150f, params.rumbleDb, sampleRate)
        compressorThresholdDb = params.targetDb + COMPRESSOR_HEADROOM_DB
    }

    private fun smoothing(seconds: Float): Float = 1f - exp(-1f / (seconds * sampleRate))

    private fun wantedGainDb(): Float = (params.targetDb - speechDb).coerceIn(0f, params.maxGainDb)

    /** Forget the sound so far, such as for a seek */
    fun reset() {
        centerTone.forEach { it.reset() }
        detectorFilters.forEach { it.reset() }
        sidechainLeft.reset()
        sidechainRight.reset()
        limiter.reset()
        blockPosition = 0
        speechEnergy = 0.0
        totalEnergy = 0.0
        envelope = 0f
        stepPosition = 0
        gain = dbToLinear(gainDb)
        gainStep = 0f
    }

    /**
     * Process one frame, full scale being -1 to 1
     *
     * @param input the frame's samples in Android's channel order
     * @param output receives the left and right samples
     */
    fun process(
        input: FloatArray,
        output: FloatArray,
    ) {
        var center = 0f
        var left = 0f
        var right = 0f
        if (channelCount == 1) {
            center = input[0]
        } else {
            left = input[0]
            right = input[1]
            var rearLeft = 0f
            var rearRight = 0f
            var lfe = 0f
            when (channelCount) {
                4 -> {
                    rearLeft = input[2]
                    rearRight = input[3]
                }

                5 -> {
                    rearLeft = input[3]
                    rearRight = input[4]
                }

                6, 7, 8 -> {
                    lfe = input[3]
                    rearLeft = input[4]
                    rearRight = input[5]
                }
            }
            if (channelCount == 7) {
                rearLeft += input[6] * MINUS_3_DB
                rearRight += input[6] * MINUS_3_DB
            } else if (channelCount == 8) {
                rearLeft += input[6]
                rearRight += input[7]
            }
            left += rearLeft * MINUS_3_DB + lfe * 0.5f
            right += rearRight * MINUS_3_DB + lfe * 0.5f
            if (hasCenterChannel(channelCount)) {
                center = input[2] * MINUS_3_DB
            } else {
                // The center is what is in both
                center = (left + right) * 0.5f
                left -= center
                right -= center
            }
        }

        measure(center, left, right)

        center = centerTone[1].process(centerTone[0].process(center)) * centerGain
        left = center + left * sidesGain
        right = center + right * sidesGain

        val currentGain = compress(left, right)
        limiter.process(left * currentGain, right * currentGain, output)
    }

    /** Follow the level of the speech */
    private fun measure(
        center: Float,
        left: Float,
        right: Float,
    ) {
        val speech = detectorFilters[1].process(detectorFilters[0].process(center))
        speechEnergy += speech * speech
        totalEnergy += center * center + (left * left + right * right) * 0.5f
        if (++blockPosition < blockFrames) return

        val speechPower = speechEnergy / blockFrames
        val totalPower = totalEnergy / blockFrames
        blockPosition = 0
        speechEnergy = 0.0
        totalEnergy = 0.0

        val levelDb = powerToDb(speechPower)
        meterListener?.onLevel(
            levelDb,
            levelDb + linearToDb(gain * centerGain * limiter.gain),
        )

        if (levelDb > SILENCE_DB) {
            val likeSpeech = speechPower > totalPower * SPEECH_SHARE
            if (levelDb > speechDb) {
                // A rising level is followed faster, so the gain is out of the way of loud speech
                follow(levelDb, if (likeSpeech) 0.6f else 20f)
            } else if (likeSpeech) {
                if (levelDb > speechDb - PAUSE_DB) {
                    follow(levelDb, 4f)
                } else {
                    // Probably a pause in the speech, or else the speech has become much quieter
                    speechDb -= PAUSE_FALL_DB_PER_SECOND * blockSeconds
                }
            }
        }

        val wanted = wantedGainDb()
        val rise = if (catchingUp) CATCH_UP_DB_PER_SECOND else GAIN_RISE_DB_PER_SECOND
        val fall = if (catchingUp) CATCH_UP_DB_PER_SECOND else GAIN_FALL_DB_PER_SECOND
        gainDb += (wanted - gainDb).coerceIn(-fall * blockSeconds, rise * blockSeconds)
        if (abs(wanted - gainDb) < 0.1f) catchingUp = false
    }

    private fun follow(
        levelDb: Float,
        seconds: Float,
    ) {
        speechDb += (levelDb - speechDb) * (1f - exp(-blockSeconds / seconds))
    }

    /** The gain for this frame: the automatic gain less what the compressor takes off */
    private fun compress(
        left: Float,
        right: Float,
    ): Float {
        val l = sidechainLeft.process(left)
        val r = sidechainRight.process(right)
        val power = max(l * l, r * r)
        envelope += (power - envelope) * if (power > envelope) attack else release
        if (stepPosition == 0) {
            val over = powerToDb(envelope.toDouble()) + gainDb - compressorThresholdDb
            val slope = 1f / params.ratio - 1f
            val reductionDb =
                when {
                    over <= -KNEE_DB / 2 -> 0f
                    over >= KNEE_DB / 2 -> over * slope
                    else -> slope * (over + KNEE_DB / 2) * (over + KNEE_DB / 2) / (2 * KNEE_DB)
                }
            gainStep = (dbToLinear(gainDb + reductionDb) - gain) / STEP_FRAMES
        }
        gain += gainStep
        if (++stepPosition == STEP_FRAMES) stepPosition = 0
        return gain
    }

    companion object {
        const val MAX_CHANNELS = 8

        /** Just under full scale */
        const val CEILING = 0.89f

        const val BLOCKS_PER_SECOND = 50

        private const val LOOKAHEAD_MS = 5
        private const val STEP_FRAMES = 16
        private const val MINUS_3_DB = 0.7071f
        private const val KNEE_DB = 6f
        private const val COMPRESSOR_HEADROOM_DB = 6f

        /** Where dialogue usually sits in a film, measured on the speech frequencies */
        private const val TYPICAL_SPEECH_DB = -30f
        private const val SILENCE_DB = -55f
        private const val PAUSE_DB = 10f
        private const val PAUSE_FALL_DB_PER_SECOND = 1.5f
        private const val SPEECH_SHARE = 0.35
        private const val GAIN_RISE_DB_PER_SECOND = 3f
        private const val GAIN_FALL_DB_PER_SECOND = 12f
        private const val CATCH_UP_DB_PER_SECOND = 30f

        private fun hasCenterChannel(channelCount: Int) = channelCount == 3 || channelCount >= 5

        private fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)

        private fun linearToDb(gain: Float): Float = 20f * log10(max(gain, 1e-6f))

        private fun powerToDb(power: Double): Float = (10.0 * log10(max(power, 1e-12))).toFloat()
    }
}

/** Second order filter, the coefficients are from the Audio EQ Cookbook */
private class Biquad {
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f
    private var z1 = 0f
    private var z2 = 0f

    fun reset() {
        z1 = 0f
        z2 = 0f
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        // Values this small are inaudible and slow to compute with
        if (abs(z1) < 1e-15f) z1 = 0f
        if (abs(z2) < 1e-15f) z2 = 0f
        return y
    }

    fun highPass(
        frequency: Float,
        q: Float,
        sampleRate: Int,
    ) = angle(frequency, sampleRate) { cosine, sine ->
        val alpha = sine / (2 * q)
        set((1 + cosine) / 2, -(1 + cosine), (1 + cosine) / 2, 1 + alpha, -2 * cosine, 1 - alpha)
    }

    fun lowPass(
        frequency: Float,
        q: Float,
        sampleRate: Int,
    ) = angle(frequency, sampleRate) { cosine, sine ->
        val alpha = sine / (2 * q)
        set((1 - cosine) / 2, 1 - cosine, (1 - cosine) / 2, 1 + alpha, -2 * cosine, 1 - alpha)
    }

    fun peaking(
        frequency: Float,
        q: Float,
        db: Float,
        sampleRate: Int,
    ) = angle(frequency, sampleRate) { cosine, sine ->
        val alpha = sine / (2 * q)
        val a = 10.0.pow(db / 40.0)
        set(1 + alpha * a, -2 * cosine, 1 - alpha * a, 1 + alpha / a, -2 * cosine, 1 - alpha / a)
    }

    fun lowShelf(
        frequency: Float,
        db: Float,
        sampleRate: Int,
    ) = angle(frequency, sampleRate) { cosine, sine ->
        val a = 10.0.pow(db / 40.0)
        val beta = sqrt(2 * a) * sine
        set(
            a * ((a + 1) - (a - 1) * cosine + beta),
            2 * a * ((a - 1) - (a + 1) * cosine),
            a * ((a + 1) - (a - 1) * cosine - beta),
            (a + 1) + (a - 1) * cosine + beta,
            -2 * ((a - 1) + (a + 1) * cosine),
            (a + 1) + (a - 1) * cosine - beta,
        )
    }

    private inline fun angle(
        frequency: Float,
        sampleRate: Int,
        block: (cosine: Double, sine: Double) -> Unit,
    ) {
        // A filter can't be above half the sample rate
        val w = 2 * PI * min(frequency.toDouble(), sampleRate * 0.45) / sampleRate
        block(cos(w), sin(w))
    }

    private fun set(
        b0: Double,
        b1: Double,
        b2: Double,
        a0: Double,
        a1: Double,
        a2: Double,
    ) {
        this.b0 = (b0 / a0).toFloat()
        this.b1 = (b1 / a0).toFloat()
        this.b2 = (b2 / a0).toFloat()
        this.a1 = (a1 / a0).toFloat()
        this.a2 = (a2 / a0).toFloat()
    }
}

/**
 * Turns the gain down before a peak arrives, so that no sample is above [AudioBoostDsp.CEILING]
 *
 * Each sample is delayed by [latencyFrames]. Its gain is an average over the delay, of values that
 * each are the lowest one needed by any sample still in the delay.
 */
private class LookaheadLimiter(
    val latencyFrames: Int,
    sampleRate: Int,
) {
    private val recovery = 1f - exp(-1f / (0.1f * sampleRate))
    private val delayLeft = FloatArray(latencyFrames)
    private val delayRight = FloatArray(latencyFrames)
    private val averaged = FloatArray(latencyFrames)
    private var sum = 0.0
    private var position = 0
    private var held = 1f

    // The lowest gains in the window, increasing from the head
    private val window = latencyFrames + 1
    private val minimums = FloatArray(window + 1)
    private val minimumFrames = LongArray(window + 1)
    private var head = 0
    private var size = 0
    private var frame = 0L

    /** The gain of the last sample */
    var gain = 1f
        private set

    init {
        reset()
    }

    fun reset() {
        delayLeft.fill(0f)
        delayRight.fill(0f)
        averaged.fill(1f)
        sum = latencyFrames.toDouble()
        position = 0
        held = 1f
        gain = 1f
        head = 0
        size = 0
        frame = 0L
    }

    fun process(
        left: Float,
        right: Float,
        output: FloatArray,
    ) {
        val peak = max(abs(left), abs(right))
        val needed = if (peak > AudioBoostDsp.CEILING) AudioBoostDsp.CEILING / peak else 1f

        while (size > 0 && minimums[(head + size - 1) % minimums.size] >= needed) size--
        val tail = (head + size) % minimums.size
        minimums[tail] = needed
        minimumFrames[tail] = frame
        size++
        if (minimumFrames[head] <= frame - window) {
            head = (head + 1) % minimums.size
            size--
        }
        frame++

        held = min(minimums[head], held + (1f - held) * recovery)
        sum += held - averaged[position]
        averaged[position] = held

        gain = min(1f, (sum / latencyFrames).toFloat())
        output[0] = (delayLeft[position] * gain).coerceIn(-AudioBoostDsp.CEILING, AudioBoostDsp.CEILING)
        output[1] = (delayRight[position] * gain).coerceIn(-AudioBoostDsp.CEILING, AudioBoostDsp.CEILING)
        delayLeft[position] = left
        delayRight[position] = right
        if (++position == latencyFrames) position = 0
    }
}
