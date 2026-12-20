package com.github.damontecres.wholphin.services

import android.content.Context
import android.content.SharedPreferences
import com.github.damontecres.wholphin.data.model.CoverRatings
import com.github.damontecres.wholphin.data.model.SeerrItemType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

// A title with no scores yet may get them, so ask about it again after this long
private const val EMPTY_KEPT_DAYS = 7L

/**
 * What IMDb and Rotten Tomatoes say about a title, as kept by [RatingsStore]
 *
 * @param day when it was kept, as an epoch day
 */
@Serializable
data class TitleRatings(
    val imdb: Float? = null,
    val imdbUrl: String? = null,
    val rtCritics: Int? = null,
    val rtAudience: Int? = null,
    val rtUrl: String? = null,
    val day: Long = 0,
) {
    val isEmpty: Boolean get() = imdb == null && rtCritics == null

    fun cover(): CoverRatings = CoverRatings(imdb = imdb, rottenTomatoes = rtCritics)
}

/**
 * Where kept ratings are written, so tests don't need Android
 */
interface RatingsBacking {
    fun readAll(): Map<String, String>

    fun write(
        key: String,
        value: String,
    )
}

private class PreferencesBacking(
    private val preferences: SharedPreferences,
) : RatingsBacking {
    override fun readAll(): Map<String, String> = preferences.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    override fun write(
        key: String,
        value: String,
    ) {
        preferences.edit().putString(key, value).apply()
    }
}

/**
 * Ratings once found are kept on the device for good, so covers, the Discover header and the
 * details page all show them without asking Seerr again, even after the app restarts
 *
 * Only a title with no scores is asked about again, after [EMPTY_KEPT_DAYS].
 */
@Singleton
class RatingsStore internal constructor(
    private val backing: RatingsBacking,
    private val today: () -> Long,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        PreferencesBacking(context.getSharedPreferences("title_ratings", Context.MODE_PRIVATE)),
        { LocalDate.now().toEpochDay() },
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val kept: MutableMap<String, TitleRatings> by lazy {
        backing
            .readAll()
            .mapNotNull { (key, value) ->
                try {
                    key to json.decodeFromString(TitleRatings.serializer(), value)
                } catch (ex: Exception) {
                    Timber.w("Unreadable kept rating for %s", key)
                    null
                }
            }.toMap(HashMap())
    }

    /**
     * @return null if nothing is kept, or only an empty answer old enough to ask again
     */
    fun get(
        type: SeerrItemType,
        tmdbId: Int,
    ): TitleRatings? {
        val ratings = synchronized(this) { kept[key(type, tmdbId)] } ?: return null
        return ratings.takeUnless { it.isEmpty && today() - it.day > EMPTY_KEPT_DAYS }
    }

    fun put(
        type: SeerrItemType,
        tmdbId: Int,
        ratings: TitleRatings,
    ): TitleRatings {
        val dated = ratings.copy(day = today())
        val key = key(type, tmdbId)
        synchronized(this) { kept[key] = dated }
        backing.write(key, json.encodeToString(TitleRatings.serializer(), dated))
        return dated
    }

    private fun key(
        type: SeerrItemType,
        tmdbId: Int,
    ) = "${type.name.lowercase()}:$tmdbId"
}
