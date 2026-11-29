package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.ui.search.SearchResult
import com.github.damontecres.wholphin.ui.search.withoutDeleted
import com.github.damontecres.wholphin.ui.util.StringStringProvider
import com.github.damontecres.wholphin.util.ApiRequestPager
import com.github.damontecres.wholphin.util.HomeRowLoadingState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DeletedItemsTest {
    private val seriesId = UUID.randomUUID()
    private val seasonId = UUID.randomUUID()

    private fun item(
        type: BaseItemKind,
        id: UUID = UUID.randomUUID(),
        seriesId: UUID? = null,
        seasonId: UUID? = null,
    ) = BaseItem(BaseItemDto(id = id, type = type, seriesId = seriesId, seasonId = seasonId))

    private val series = item(BaseItemKind.SERIES, seriesId)
    private val season = item(BaseItemKind.SEASON, seasonId, seriesId = seriesId)
    private val episode = item(BaseItemKind.EPISODE, seriesId = seriesId, seasonId = seasonId)
    private val otherSeason = item(BaseItemKind.EPISODE, seriesId = seriesId, seasonId = UUID.randomUUID())
    private val otherShow = item(BaseItemKind.EPISODE, seriesId = UUID.randomUUID(), seasonId = UUID.randomUUID())
    private val movie = item(BaseItemKind.MOVIE)
    private val all = listOf(series, season, episode, otherSeason, otherShow, movie)

    private fun left(deleted: BaseItem) = all.withoutDeleted(listOf(DeletedItem(deleted)))

    @Test
    fun `a series takes its seasons and episodes with it`() {
        assertEquals(listOf(otherShow, movie), left(series))
    }

    @Test
    fun `a season takes only its own episodes`() {
        assertEquals(listOf(series, otherSeason, otherShow, movie), left(season))
    }

    @Test
    fun `an episode or a movie takes only itself`() {
        assertEquals(listOf(series, season, otherSeason, otherShow, movie), left(episode))
        assertEquals(listOf(series, season, episode, otherSeason, otherShow), left(movie))
    }

    @Test
    fun `an item is known by its ID, not its instance`() {
        assertTrue(DeletedItem(movie).removes(item(BaseItemKind.MOVIE, movie.id)))
        assertFalse(DeletedItem(movie).removes(item(BaseItemKind.MOVIE)))
    }

    @Test
    fun `slots not fetched yet stay`() {
        assertEquals(listOf(null, episode), listOf(null, movie, episode).withoutDeleted(listOf(DeletedItem(movie))))
    }

    @Test
    fun `a row drops what was deleted and nothing else about it changes`() {
        val row = HomeRowLoadingState.Success(StringStringProvider("Row"), listOf(movie, episode))

        assertEquals(row.copy(items = listOf(episode)), row.withoutDeleted(listOf(DeletedItem(movie))))
        assertSame(row, row.withoutDeleted(listOf(DeletedItem(otherShow))))
        assertSame(row, row.withoutDeleted(emptyList()))
    }

    @Test
    fun `a row that isn't loaded is left alone`() {
        val row = HomeRowLoadingState.Loading(StringStringProvider("Row"))

        assertSame(row, row.withoutDeleted(listOf(DeletedItem(movie))))
    }

    @Test
    fun `a list that pages is fetched again, and a failure leaves it`() =
        runTest {
            val pager = mockk<ApiRequestPager<Any>>()
            coEvery { pager.refreshPagesAfter(0) } throws IOException("Made up")
            val row = HomeRowLoadingState.Success(StringStringProvider("Row"), pager)

            row.refreshIfPaged()

            coVerify(exactly = 1) { pager.refreshPagesAfter(0) }
            assertSame(row, row.withoutDeleted(listOf(DeletedItem(movie))))
        }

    @Test
    fun `search results drop what was deleted`() {
        assertEquals(
            SearchResult.Success(listOf(movie)),
            SearchResult.Success(listOf(series, movie)).withoutDeleted(DeletedItem(series)),
        )
        assertEquals(SearchResult.Searching, SearchResult.Searching.withoutDeleted(DeletedItem(series)))
    }
}
