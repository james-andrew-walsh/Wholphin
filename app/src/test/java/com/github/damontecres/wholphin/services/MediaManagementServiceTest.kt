package com.github.damontecres.wholphin.services

import android.content.Context
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.LibraryDeleteResponse
import com.github.damontecres.wholphin.data.model.LibraryDeleted
import com.github.damontecres.wholphin.data.model.ServerUserConfig
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.InterfacePreferences
import com.github.damontecres.wholphin.ui.successResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.operations.LibraryApi
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserPolicy
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Test

class MediaManagementServiceTest {
    private val testDispatcher = StandardTestDispatcher()

    private val mockContext = mockk<Context>()
    private val mockApiClient = mockk<ApiClient>()
    private val mockServerRepository = mockk<ServerRepository>()
    private val mockUserPreferencesService = mockk<UserPreferencesService>()
    private val mockQueueService = mockk<QueueService>()
    private val libraryAvailable = MutableStateFlow(true)

    private val mockLibraryApi = mockk<LibraryApi>()

    private val mediaManagementService =
        MediaManagementService(mockContext, mockApiClient, mockServerRepository, mockUserPreferencesService, mockQueueService)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)

        every { mockApiClient.libraryApi } returns mockLibraryApi
        every { mockQueueService.libraryAvailable } returns libraryAvailable
        // Upstream's Jellyfin delete, whichever flavor runs the tests, the Ourflix tests turn it on
        mediaManagementService.libraryDelete = false
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val movie =
        BaseItem(
            BaseItemDto(
                id = UUID.randomUUID(),
                type = BaseItemKind.MOVIE,
                canDelete = true,
            ),
        )
    private val recording =
        BaseItem(
            BaseItemDto(
                id = UUID.randomUUID(),
                type = BaseItemKind.RECORDING,
                canDelete = true,
            ),
        )

    private val movieCannotDelete =
        BaseItem(
            BaseItemDto(
                id = UUID.randomUUID(),
                type = BaseItemKind.MOVIE,
                canDelete = false,
            ),
        )

    private val userWithLiveTv =
        ServerUserConfig(
            id = UUID.randomUUID(),
            policy =
                mockk<UserPolicy> {
                    every { enableLiveTvManagement } returns true
                },
        )

    private val userWithoutLiveTv =
        ServerUserConfig(
            id = UUID.randomUUID(),
            policy =
                mockk<UserPolicy> {
                    every { enableLiveTvManagement } returns false
                },
        )

    private val prefsEnabled =
        AppPreferences
            .newBuilder()
            .apply {
                interfacePreferences =
                    InterfacePreferences
                        .newBuilder()
                        .apply {
                            enableMediaManagement = true
                        }.build()
            }.build()

    private val prefsDisabled =
        AppPreferences
            .newBuilder()
            .apply {
                interfacePreferences =
                    InterfacePreferences
                        .newBuilder()
                        .apply {
                            enableMediaManagement = false
                        }.build()
            }.build()

    @Test
    fun `Test canDelete`() {
        Assert.assertTrue(mediaManagementService.canDelete(movie, prefsEnabled))
        Assert.assertFalse(mediaManagementService.canDelete(movie, prefsDisabled))
        Assert.assertFalse(mediaManagementService.canDelete(movieCannotDelete, prefsEnabled))
    }

    @Test
    fun `Test canDelete recording`() {
        every { mockServerRepository.currentUserDto } returns userWithLiveTv
        Assert.assertTrue(mediaManagementService.canDelete(recording, prefsEnabled))
        Assert.assertFalse(mediaManagementService.canDelete(recording, prefsDisabled))
    }

    @Test
    fun `Test canDelete recording no permission`() {
        every { mockServerRepository.currentUserDto } returns userWithoutLiveTv
        Assert.assertFalse(mediaManagementService.canDelete(recording, prefsEnabled))
        Assert.assertFalse(mediaManagementService.canDelete(recording, prefsDisabled))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Test successful delete`() =
        runTest {
            coEvery { mockLibraryApi.deleteItem(any()) } returns successResponse(Unit)

            val deletedItems = mutableListOf<DeletedItem>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                mediaManagementService.deletedItemFlow.toList(deletedItems)
            }
            val result = mediaManagementService.deleteItem(movie)
            Assert.assertTrue(result is DeleteResult.Success)
            coVerify(exactly = 1) { mockLibraryApi.deleteItem(movie.id) }
            Assert.assertEquals(1, deletedItems.size)
            Assert.assertEquals(deletedItems[0].item.id, movie.id)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Test unsuccessful delete`() =
        runTest {
            coEvery { mockLibraryApi.deleteItem(any()) } throws InvalidStatusException(403)

            val deletedItems = mutableListOf<DeletedItem>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                mediaManagementService.deletedItemFlow.toList(deletedItems)
            }
            val result = mediaManagementService.deleteItem(movie)
            Assert.assertTrue(result is DeleteResult.Error)
            coVerify(exactly = 1) { mockLibraryApi.deleteItem(movie.id) }
            Assert.assertEquals(0, deletedItems.size)
        }

    private fun item(
        type: BaseItemKind,
        canDelete: Boolean = false,
    ) = BaseItem(BaseItemDto(id = UUID.randomUUID(), type = type, canDelete = canDelete))

    @Test
    fun `Ourflix Delete needs only the queue service and a movie, show, season or episode`() {
        mediaManagementService.libraryDelete = true

        listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.EPISODE).forEach {
            // Neither the app's Manage Media setting nor Jellyfin's permission matters
            Assert.assertTrue(it.name, mediaManagementService.canDelete(item(it, canDelete = false), prefsDisabled))
        }
        listOf(BaseItemKind.RECORDING, BaseItemKind.AUDIO, BaseItemKind.BOX_SET, BaseItemKind.PLAYLIST).forEach {
            Assert.assertFalse(it.name, mediaManagementService.canDelete(item(it, canDelete = true), prefsEnabled))
        }

        libraryAvailable.value = false
        Assert.assertFalse(mediaManagementService.canDelete(movie, prefsEnabled))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Ourflix Delete shows and hides with the queue service`() =
        runTest {
            mediaManagementService.libraryDelete = true
            val seen = mutableListOf<Boolean>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                mediaManagementService.collectCanDelete(flowOf(movieCannotDelete)) { seen.add(it) }
            }
            runCurrent()
            libraryAvailable.value = false
            runCurrent()
            libraryAvailable.value = true
            runCurrent()

            Assert.assertEquals(listOf(true, false, true), seen)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Ourflix Delete goes through the queue service, never Jellyfin`() =
        runTest {
            mediaManagementService.libraryDelete = true
            coEvery { mockQueueService.deleteFromLibrary(movie.id) } returns
                QueueResult.Success(LibraryDeleteResponse(LibraryDeleted("Movie", "Made Up", 1, 2, 3)))

            val deletedItems = mutableListOf<DeletedItem>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                mediaManagementService.deletedItemFlow.toList(deletedItems)
            }
            val result = mediaManagementService.deleteItem(movie)

            Assert.assertEquals(DeleteResult.Success, result)
            coVerify(exactly = 1) { mockQueueService.deleteFromLibrary(movie.id) }
            coVerify(exactly = 0) { mockLibraryApi.deleteItem(any()) }
            Assert.assertEquals(listOf(movie.id), deletedItems.map { it.item.id })
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a refused Ourflix delete says why and leaves the item`() =
        runTest {
            mediaManagementService.libraryDelete = true
            coEvery { mockQueueService.deleteFromLibrary(any()) } returns QueueResult.Failure("mismatch")

            val deletedItems = mutableListOf<DeletedItem>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                mediaManagementService.deletedItemFlow.toList(deletedItems)
            }
            val result = mediaManagementService.deleteItem(movie)

            Assert.assertEquals(DeleteResult.LibraryRefused(LibraryDeleteError.MISMATCH), result)
            coVerify(exactly = 0) { mockLibraryApi.deleteItem(any()) }
            Assert.assertTrue(deletedItems.isEmpty())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an Ourflix delete of another type isn't sent`() =
        runTest {
            mediaManagementService.libraryDelete = true

            val result = mediaManagementService.deleteItem(recording)

            Assert.assertEquals(DeleteResult.LibraryRefused(LibraryDeleteError.UNSUPPORTED), result)
            coVerify(exactly = 0) { mockQueueService.deleteFromLibrary(any()) }
            coVerify(exactly = 0) { mockLibraryApi.deleteItem(any()) }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `leaving the page doesn't lose an Ourflix delete`() =
        runTest {
            mediaManagementService.libraryDelete = true
            coEvery { mockQueueService.deleteFromLibrary(any()) } coAnswers {
                delay(10_000)
                QueueResult.Success(LibraryDeleteResponse())
            }
            val job = launch { mediaManagementService.deleteItem(movie) }
            runCurrent()

            job.cancel()
            advanceUntilIdle()

            Assert.assertEquals(listOf(movie.id), mediaManagementService.recentlyDeleted().map { it.item.id })
        }

    @Test
    fun `a delete is recent only for a few minutes, an ID can come back`() =
        runTest {
            mediaManagementService.libraryDelete = true
            coEvery { mockQueueService.deleteFromLibrary(any()) } returns QueueResult.Success(LibraryDeleteResponse())
            mediaManagementService.deleteItem(movie)
            val at = mediaManagementService.recentlyDeleted().single().at

            Assert.assertEquals(1, mediaManagementService.recentlyDeleted(at + 299_000).size)
            Assert.assertTrue(mediaManagementService.recentlyDeleted(at + 301_000).isEmpty())
        }
}
