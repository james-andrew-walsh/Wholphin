package com.github.damontecres.wholphin.data.model

import com.github.damontecres.wholphin.api.seerr.infrastructure.ClientException
import com.github.damontecres.wholphin.api.seerr.infrastructure.ServerException
import com.github.damontecres.wholphin.services.Fetched
import com.github.damontecres.wholphin.services.fetchRating
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverRatingsTest {
    private val allCovers = { _: Int -> true }

    @Test
    fun `the row below the screen comes first, then the screen from the bottom up`() {
        assertEquals(
            listOf(3, 2, 1, 0, 4),
            coverRatingRows(listOf(0, 1, 2), allCovers, rowCount = 10),
        )
    }

    @Test
    fun `the row above comes last once scrolled down`() {
        assertEquals(
            listOf(6, 5, 4, 7, 3),
            coverRatingRows(listOf(4, 5), allCovers, rowCount = 10),
        )
    }

    @Test
    fun `rows without covers are skipped but still mark the screen's edges`() {
        // Row 3 is genres, row 4 decades
        val covers = { row: Int -> row != 3 && row != 4 }
        assertEquals(
            listOf(5, 2, 1, 6, 0),
            coverRatingRows(listOf(1, 2, 3), covers, rowCount = 8),
        )
    }

    @Test
    fun `no rows past the last one`() {
        assertEquals(listOf(9, 8, 7), coverRatingRows(listOf(8, 9), allCovers, rowCount = 10))
    }

    @Test
    fun `nothing on screen gets nothing`() {
        assertEquals(emptyList<Int>(), coverRatingRows(emptyList(), allCovers, rowCount = 10))
    }

    @Test
    fun `covers on screen left to right, then two to the right, then one to the left`() {
        assertEquals(
            listOf(3, 4, 5, 6, 7, 8, 2),
            coverRatingColumns(3..6, count = 20, perScreen = 4),
        )
    }

    @Test
    fun `a row not on screen is taken to be at its start`() {
        assertEquals(listOf(0, 1, 2, 3, 4), coverRatingColumns(null, count = 20, perScreen = 3))
    }

    @Test
    fun `covers past either end of the row are left out`() {
        assertEquals(listOf(0, 1, 2), coverRatingColumns(0..5, count = 3, perScreen = 6))
        assertEquals(emptyList<Int>(), coverRatingColumns(null, count = 0, perScreen = 6))
    }

    @Test
    fun `fresh from 60 percent`() {
        assertEquals(true, CoverRatings(rottenTomatoes = 60).rottenTomatoesFresh)
        assertEquals(false, CoverRatings(rottenTomatoes = 59).rottenTomatoesFresh)
        assertNull(CoverRatings(imdb = 7.1f).rottenTomatoesFresh)
    }

    @Test
    fun `no rating is different from a failed request`() =
        runBlocking {
            assertEquals(Fetched.Found(5), fetchRating { 5 })
            assertEquals(Fetched.Missing, fetchRating { throw ClientException("none", 404) })
            assertEquals(Fetched.Failed, fetchRating { throw ClientException("bad", 400) })
            assertEquals(Fetched.Failed, fetchRating { throw ServerException("down", 500) })
            assertEquals(Fetched.Failed, fetchRating { throw java.io.IOException("timeout") })
        }
}
