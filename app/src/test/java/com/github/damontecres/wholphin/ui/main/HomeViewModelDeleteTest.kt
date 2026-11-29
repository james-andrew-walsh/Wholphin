package com.github.damontecres.wholphin.ui.main

import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.HomeRowConfig
import com.github.damontecres.wholphin.data.model.ServerUserConfig
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.services.DeletedItem
import com.github.damontecres.wholphin.services.HomePageResolvedSettings
import com.github.damontecres.wholphin.services.HomeRowConfigDisplay
import com.github.damontecres.wholphin.services.HomeSettingsService
import com.github.damontecres.wholphin.services.MediaManagementService
import com.github.damontecres.wholphin.services.NavDrawerService
import com.github.damontecres.wholphin.services.UserPreferencesService
import com.github.damontecres.wholphin.ui.util.StringStringProvider
import com.github.damontecres.wholphin.util.HomeRowLoadingState
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.configure
import com.github.damontecres.wholphin.util.reset
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelDeleteTest {
    private val testDispatcher = StandardTestDispatcher()
    private val userId = UUID.randomUUID()
    private val user = mockk<ServerUserConfig>(relaxed = true)
    private val serverRepository = mockk<ServerRepository>(relaxed = true)
    private val homeSettingsService = mockk<HomeSettingsService>(relaxed = true)
    private val navDrawerService = mockk<NavDrawerService>(relaxed = true)
    private val userPreferencesService = mockk<UserPreferencesService>(relaxed = true)
    private val mediaManagementService = mockk<MediaManagementService>(relaxed = true)
    private val deletedItemFlow = MutableSharedFlow<DeletedItem>(replay = 1)
    private val recent = mutableListOf<DeletedItem>()

    private val seriesId = UUID.randomUUID()
    private val series = item(BaseItemKind.SERIES, seriesId)
    private val episode = item(BaseItemKind.EPISODE, seriesId = seriesId)
    private val otherEpisode = item(BaseItemKind.EPISODE, seriesId = UUID.randomUUID())
    private val movie = item(BaseItemKind.MOVIE)
    private val otherMovie = item(BaseItemKind.MOVIE)

    private val resume = HomeRowConfig.ContinueWatching()
    private val nextUp = HomeRowConfig.NextUp()
    private val recentMovies = HomeRowConfig.RecentlyAdded(UUID.randomUUID())
    private val recentShows = HomeRowConfig.RecentlyAdded(UUID.randomUUID())
    private val rows = listOf(resume, nextUp, recentMovies, recentShows)

    // What the server returns, which can lag behind a delete
    private val server =
        mapOf<HomeRowConfig, List<BaseItem>>(
            resume to listOf(movie, episode, otherEpisode),
            nextUp to listOf(episode, otherEpisode),
            recentMovies to listOf(movie, otherMovie),
            recentShows to listOf(series),
        )

    private fun item(
        type: BaseItemKind,
        id: UUID = UUID.randomUUID(),
        seriesId: UUID? = null,
    ) = BaseItem(BaseItemDto(id = id, type = type, seriesId = seriesId))

    @Before
    fun setUp() {
        WholphinDispatchers.configure(testDispatcher)
        every { user.id } returns userId
        every { serverRepository.currentUserDto } returns user
        every { serverRepository.currentUserDtoFlow } returns MutableStateFlow(user)
        every { homeSettingsService.currentSettings } returns
            MutableStateFlow(
                HomePageResolvedSettings(
                    userId,
                    rows.mapIndexed { index, row -> HomeRowConfigDisplay(index, StringStringProvider("Row $index"), row) },
                ),
            )
        coEvery {
            homeSettingsService.fetchDataForRow(any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            HomeRowLoadingState.Success(StringStringProvider("Row"), server.getValue(firstArg()))
        }
        coEvery { navDrawerService.getAllUserLibraries(any(), any()) } returns emptyList()
        coEvery { userPreferencesService.getCurrent() } returns UserPreferences(AppPreferences.getDefaultInstance(), null)
        every { mediaManagementService.deletedItemFlow } returns deletedItemFlow
        every { mediaManagementService.recentlyDeleted(any()) } answers { recent.toList() }
    }

    @After
    fun tearDown() {
        WholphinDispatchers.reset()
    }

    private fun createViewModel() =
        HomeViewModel(
            context = mockk(relaxed = true),
            navigationManager = mockk(relaxed = true),
            serverRepository = serverRepository,
            serverReportService = mockk(relaxed = true),
            navDrawerService = navDrawerService,
            homeSettingsService = homeSettingsService,
            favoriteWatchManager = mockk(relaxed = true),
            datePlayedService = mockk(relaxed = true),
            backdropService = mockk(relaxed = true),
            userPreferencesService = userPreferencesService,
            mediaManagementService = mediaManagementService,
            latestNextUpService = mockk(relaxed = true),
        )

    private fun HomeViewModel.items() = state.value.homeRows.map { (it as HomeRowLoadingState.Success).items }

    private suspend fun delete(item: BaseItem) {
        val deleted = DeletedItem(item)
        recent.add(deleted)
        deletedItemFlow.emit(deleted)
    }

    private fun verifyFetches(count: Int) =
        coVerify(exactly = count) {
            homeSettingsService.fetchDataForRow(any(), any(), any(), any(), any(), any(), any(), any())
        }

    @Test
    fun `a deleted movie leaves every row, then the rows are fetched again`() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()
            assertEquals(listOf(movie, otherMovie), viewModel.items()[2])
            verifyFetches(4)

            // The server still returns it
            delete(movie)
            advanceUntilIdle()

            verifyFetches(8)
            assertEquals(
                listOf(listOf(episode, otherEpisode), listOf(episode, otherEpisode), listOf(otherMovie), listOf(series)),
                viewModel.items(),
            )
        }

    @Test
    fun `a deleted series takes its episodes out of Continue watching and Next up`() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            delete(series)
            advanceUntilIdle()

            assertEquals(
                listOf(listOf(movie, otherEpisode), listOf(otherEpisode), listOf(movie, otherMovie), emptyList()),
                viewModel.items(),
            )
        }

    @Test
    fun `a delete from before the page existed doesn't fetch twice`() =
        runTest(testDispatcher) {
            val old = DeletedItem(movie, at = System.currentTimeMillis() - 60_000)
            recent.add(old)
            deletedItemFlow.emit(old)

            val viewModel = createViewModel()
            advanceUntilIdle()

            verifyFetches(4)
            assertEquals(listOf(otherMovie), viewModel.items()[2])
        }

    @Test
    fun `once no longer recent, a title the server returns shows again`() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()
            delete(movie)
            advanceUntilIdle()

            recent.clear()
            viewModel.init()
            advanceUntilIdle()

            assertEquals(listOf(movie, otherMovie), viewModel.items()[2])
        }
}
