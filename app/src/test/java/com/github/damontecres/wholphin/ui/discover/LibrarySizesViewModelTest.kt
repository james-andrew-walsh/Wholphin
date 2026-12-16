package com.github.damontecres.wholphin.ui.discover

import android.content.Context
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.LibrarySizeItem
import com.github.damontecres.wholphin.data.model.LibrarySizes
import com.github.damontecres.wholphin.services.DeletedItem
import com.github.damontecres.wholphin.services.MediaManagementService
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

private fun item(n: Int) = LibrarySizeItem(id = "%032x".format(n), name = "Film $n", bytes = 1000L - n)

private fun deleted(n: Int) = DeletedItem(BaseItem(BaseItemDto(id = item(n).itemId!!, type = BaseItemKind.MOVIE)))

@OptIn(ExperimentalCoroutinesApi::class)
class LibrarySizesViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val context = mockk<Context>(relaxed = true)
    private val queueService = mockk<QueueService>()
    private val mediaManagementService = mockk<MediaManagementService>()
    private val navigationManager = mockk<NavigationManager>(relaxed = true)
    private val libraryChanges = MutableStateFlow(0)
    private val deletedItems = MutableSharedFlow<DeletedItem>(replay = 1)

    @Before
    fun setUp() {
        WholphinDispatchers.configure(testDispatcher)
        every { queueService.libraryChanges } returns libraryChanges
        every { queueService.moves } returns MutableStateFlow(emptyList())
        coEvery { queueService.refreshMoves() } returns QueueResult.Success(LibraryMoves())
        every { queueService.latestStats } returns MutableStateFlow(null)
        every { mediaManagementService.deletedItemFlow } returns deletedItems
        every { mediaManagementService.recentlyDeleted(any()) } returns emptyList()
        returns(item(1), item(2), item(3))
    }

    @After
    fun tearDown() {
        WholphinDispatchers.reset()
    }

    private fun returns(vararg items: LibrarySizeItem) {
        coEvery { queueService.librarySizes(any()) } returns QueueResult.Success(LibrarySizes(items.toList()))
    }

    private fun viewModel(type: BaseItemKind = BaseItemKind.MOVIE) =
        LibrarySizesViewModel(context, queueService, mediaManagementService, navigationManager, type)

    private fun LibrarySizesViewModel.names() = (state.value.items as DataLoadingState.Success).data.map { it.name }

    @Test
    fun `lists what the service sends, in its order`() =
        runTest(testDispatcher) {
            val viewModel = viewModel(BaseItemKind.SERIES)
            viewModel.refresh()

            assertEquals(listOf("Film 1", "Film 2", "Film 3"), viewModel.names())
            coVerify(exactly = 1) { queueService.librarySizes(BaseItemKind.SERIES) }
        }

    @Test
    fun `an item without a usable ID, or listed twice, is left out`() =
        runTest(testDispatcher) {
            returns(item(1), LibrarySizeItem(id = "nope", name = "Odd"), item(1), item(2))
            val viewModel = viewModel()
            viewModel.refresh()

            assertEquals(listOf("Film 1", "Film 2"), viewModel.names())
        }

    @Test
    fun `a deleted item goes at once`() =
        runTest(testDispatcher) {
            val viewModel = viewModel()
            viewModel.refresh()
            deletedItems.emit(deleted(2))
            advanceUntilIdle()

            assertEquals(listOf("Film 1", "Film 3"), viewModel.names())
        }

    @Test
    fun `a delete fetches the list again, without what the service may still have`() =
        runTest(testDispatcher) {
            val viewModel = viewModel()
            viewModel.refresh()
            advanceUntilIdle()
            every { mediaManagementService.recentlyDeleted(any()) } returns listOf(deleted(1))
            libraryChanges.value = 1
            advanceUntilIdle()

            assertEquals(listOf("Film 2", "Film 3"), viewModel.names())
            coVerify(exactly = 2) { queueService.librarySizes(any()) }
        }

    @Test
    fun `a refresh that fails keeps the list and says so`() =
        runTest(testDispatcher) {
            val viewModel = viewModel()
            viewModel.refresh()
            coEvery { queueService.librarySizes(any()) } returns QueueResult.Failure()
            viewModel.refresh()

            assertEquals(3, viewModel.names().size)
            assertTrue(viewModel.state.value.refreshFailed)
        }

    @Test
    fun `nothing to show is an error`() =
        runTest(testDispatcher) {
            coEvery { queueService.librarySizes(any()) } returns QueueResult.Failure("not_found")
            val viewModel = viewModel()
            viewModel.refresh()

            assertTrue(viewModel.state.value.items is DataLoadingState.Error)
            assertFalse(viewModel.state.value.refreshFailed)
        }

    @Test
    fun `opens the item`() =
        runTest(testDispatcher) {
            viewModel(BaseItemKind.SERIES).open(item(2))

            verify { navigationManager.navigateTo(Destination.MediaItem(UUID(0, 2), BaseItemKind.SERIES)) }
        }
}
