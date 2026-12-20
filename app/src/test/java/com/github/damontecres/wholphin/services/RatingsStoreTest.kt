package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.SeerrItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A [RatingsStore] kept in memory, as tests of what uses it need
 */
fun memoryRatingsStore(
    backing: MutableMap<String, String> = mutableMapOf(),
    today: () -> Long = { 100L },
): RatingsStore =
    RatingsStore(
        object : RatingsBacking {
            override fun readAll(): Map<String, String> = backing.toMap()

            override fun write(
                key: String,
                value: String,
            ) {
                backing[key] = value
            }
        },
        today,
    )

class RatingsStoreTest {
    @Test
    fun `kept ratings come back, even in a new store after a restart`() {
        val backing = mutableMapOf<String, String>()
        val ratings = TitleRatings(imdb = 7.8f, rtCritics = 92, rtAudience = 88, rtUrl = "https://www.rottentomatoes.com/m/x")
        memoryRatingsStore(backing).put(SeerrItemType.MOVIE, 5, ratings)

        assertEquals(ratings.copy(day = 100), memoryRatingsStore(backing).get(SeerrItemType.MOVIE, 5))
    }

    @Test
    fun `movies and shows with the same ID are kept apart`() {
        val store = memoryRatingsStore()
        store.put(SeerrItemType.MOVIE, 5, TitleRatings(imdb = 7f))

        assertNull(store.get(SeerrItemType.TV, 5))
    }

    @Test
    fun `scores are kept for good`() {
        var today = 100L
        val store = memoryRatingsStore(today = { today })
        store.put(SeerrItemType.TV, 9, TitleRatings(rtCritics = 40))
        today += 3650

        assertEquals(40, store.get(SeerrItemType.TV, 9)?.rtCritics)
    }

    @Test
    fun `a title with no scores is asked about again after a week`() {
        var today = 100L
        val store = memoryRatingsStore(today = { today })
        store.put(SeerrItemType.MOVIE, 3, TitleRatings())
        today += 7
        assertEquals(TitleRatings(day = 100), store.get(SeerrItemType.MOVIE, 3))
        today += 1
        assertNull(store.get(SeerrItemType.MOVIE, 3))
    }

    @Test
    fun `an unreadable kept rating is skipped`() {
        val store = memoryRatingsStore(mutableMapOf("movie:1" to "not json"))
        assertNull(store.get(SeerrItemType.MOVIE, 1))
    }
}
