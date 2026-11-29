package com.github.damontecres.wholphin.util.audio

/**
 * Level of the dialogue, full scale being 0 dB
 */
data class AudioBoostLevels(
    val beforeDb: Float,
    val afterDb: Float,
)

/**
 * Keeps the levels of the sound that has been processed, until that sound is heard
 *
 * Sound is processed well before it is heard, the audio output may hold a second of it. Every level has
 * the time of its sound in the stream, so [current] is the level of what is heard now.
 *
 * Written by the playback thread and read by the UI.
 */
class AudioBoostMeter {
    private val times = LongArray(CAPACITY)
    private val before = FloatArray(CAPACITY)
    private val after = FloatArray(CAPACITY)
    private var count = 0
    private var next = 0
    private var positionUs = Long.MIN_VALUE

    @Synchronized
    fun add(
        timeUs: Long,
        beforeDb: Float,
        afterDb: Float,
    ) {
        times[next] = timeUs
        before[next] = beforeDb
        after[next] = afterDb
        next = (next + 1) % CAPACITY
        if (count < CAPACITY) count++
    }

    /** Set where in the stream the sound that is heard now is */
    @Synchronized
    fun setPosition(timeUs: Long) {
        positionUs = timeUs
    }

    @Synchronized
    fun clear() {
        count = 0
        positionUs = Long.MIN_VALUE
    }

    /** The level of what is heard now, or null if it is not known */
    @Synchronized
    fun current(): AudioBoostLevels? {
        if (positionUs == Long.MIN_VALUE) return null
        for (i in 1..count) {
            val index = (next - i + CAPACITY) % CAPACITY
            val age = positionUs - times[index]
            if (age >= 0) {
                return AudioBoostLevels(before[index], after[index]).takeIf { age < MAX_AGE_US }
            }
        }
        return null
    }

    companion object {
        /** More than any audio output holds, at [AudioBoostDsp.BLOCKS_PER_SECOND] */
        private const val CAPACITY = 1024

        private const val MAX_AGE_US = 250_000L
    }
}
