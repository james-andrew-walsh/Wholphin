package com.github.damontecres.wholphin.ui.discover

import com.github.damontecres.wholphin.data.model.LibraryStats
import com.github.damontecres.wholphin.data.model.MovieStats
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.data.model.LibraryMoves
import com.github.damontecres.wholphin.services.QueueResult
import com.github.damontecres.wholphin.services.QueueService
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.configure
import com.github.damontecres.wholphin.util.reset
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private fun stats(movies: Int) = LibraryStats(movies = MovieStats(count = movies))

@OptIn(ExperimentalCoroutinesApi::class)
class StatsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val queueService = mockk<QueueService>()
    private val navigationManager = mockk<NavigationManager>(relaxed = true)
    private val libraryChanges = MutableStateFlow(0)

    @Before
    fun setUp() {
        WholphinDispatchers.configure(testDispatcher)
        every { queueService.libraryChanges } returns libraryChanges
        every { queueService.moves } returns MutableStateFlow(emptyList())
        coEvery { queueService.refreshMoves() } returns QueueResult.Success(LibraryMoves())
    }

    @After
    fun tearDown() {
        WholphinDispatchers.reset()
    }

    @Test
    fun `each refresh asks the service and replaces the last reading`() =
        runTest(testDispatcher) {
            coEvery { queueService.stats() } returnsMany listOf(QueueResult.Success(stats(277)), QueueResult.Success(stats(276)))
            val viewModel = StatsViewModel(queueService, navigationManager)

            viewModel.refresh()
            assertEquals(DataLoadingState.Success(stats(277)), viewModel.state.value.stats)
            // The page showing again
            viewModel.refresh()

            assertEquals(DataLoadingState.Success(stats(276)), viewModel.state.value.stats)
            assertFalse(viewModel.state.value.refreshFailed)
            coVerify(exactly = 2) { queueService.stats() }
            // The moves too, so that a move that ended shows
            coVerify(exactly = 2) { queueService.refreshMoves() }
        }

    @Test
    fun `a delete from the library fetches the stats again`() =
        runTest(testDispatcher) {
            coEvery { queueService.stats() } returnsMany listOf(QueueResult.Success(stats(277)), QueueResult.Success(stats(276)))
            val viewModel = StatsViewModel(queueService, navigationManager)
            viewModel.refresh()
            advanceUntilIdle()
            coVerify(exactly = 1) { queueService.stats() }

            libraryChanges.value = 1
            advanceUntilIdle()

            coVerify(exactly = 2) { queueService.stats() }
            assertEquals(DataLoadingState.Success(stats(276)), viewModel.state.value.stats)
        }

    @Test
    fun `a tile opens its list`() =
        runTest(testDispatcher) {
            StatsViewModel(queueService, navigationManager).openSizes(BaseItemKind.SERIES)

            verify { navigationManager.navigateTo(Destination.LibrarySizes(BaseItemKind.SERIES)) }
        }

    @Test
    fun `a refresh that fails says the reading is old`() =
        runTest(testDispatcher) {
            coEvery { queueService.stats() } returnsMany listOf(QueueResult.Success(stats(277)), QueueResult.Failure())
            val viewModel = StatsViewModel(queueService, navigationManager)

            viewModel.refresh()
            viewModel.refresh()

            assertEquals(DataLoadingState.Success(stats(277)), viewModel.state.value.stats)
            assertTrue(viewModel.state.value.refreshFailed)
        }
}
