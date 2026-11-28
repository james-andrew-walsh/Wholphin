package com.github.damontecres.wholphin.ui.discover

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.test.core.app.ApplicationProvider
import com.github.damontecres.wholphin.BuildConfig
import com.github.damontecres.wholphin.api.seerr.MoviesApi
import com.github.damontecres.wholphin.api.seerr.SeerrApiClient
import com.github.damontecres.wholphin.api.seerr.model.MovieDetails
import com.github.damontecres.wholphin.api.seerr.model.RelatedVideo
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.SeerrAvailability
import com.github.damontecres.wholphin.data.model.SeerrItemType
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.services.DiscoverTrailerLauncher
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.SeerrSearchResult
import com.github.damontecres.wholphin.services.SeerrService
import com.github.damontecres.wholphin.test.TestActivity
import com.github.damontecres.wholphin.ui.detail.discover.DiscoverItemGridPage
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.theme.WholphinTheme
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.WholphinDispatchers
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val VIDEO = "aaaaaaaaaaa"
private const val PLAYER = "player"
private val TRAILER = Destination.TrailerPlayer(listOf(VIDEO), "Official Trailer")

/**
 * Long presses with real key events, then goes back from a stand-in for the trailer player
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@Config(application = HiltTestApplication::class, sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class DiscoverLongPressTest {
    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val addActivityToRobolectricRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                super.starting(description)
                val appContext: Application = ApplicationProvider.getApplicationContext()
                val activityInfo =
                    ActivityInfo().apply {
                        name = TestActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 2)
    val composeTestRule = createAndroidComposeRule<TestActivity>()

    private val items = List(30) { item(it + 1) }
    private val moviesApi = mockk<MoviesApi>()
    private val seerrService =
        mockk<SeerrService>(relaxed = true) {
            every { api } returns
                mockk<SeerrApiClient>(relaxed = true) {
                    every { moviesApi } returns this@DiscoverLongPressTest.moviesApi
                }
            coEvery { trendingMoviesWeek(any()) } returns items
            coEvery { upcomingMovies(any()) } returns items.map { it.copy(id = it.id + 100) }
            coEvery { discoverMoviesBy(any(), any()) } returns items.map { it.copy(id = it.id + 200) }
        }
    private val navigationManager =
        NavigationManager().apply {
            backStack = mutableStateListOf(Destination.Home(), Destination.Discover)
        }
    private val launcher = DiscoverTrailerLauncher(seerrService, navigationManager)
    private val scope: CoroutineScope = MainScope()

    @Before
    fun setUp() {
        assumeTrue(BuildConfig.IN_APP_TRAILERS_ENABLED)
        WholphinDispatchers.IO = Dispatchers.Unconfined
        WholphinDispatchers.Default = Dispatchers.Unconfined
        val details =
            mockk<MovieDetails> {
                every { relatedVideos } returns
                    listOf(
                        RelatedVideo(
                            name = "Official Trailer",
                            type = RelatedVideo.Type.TRAILER,
                            url = "https://www.youtube.com/watch?v=$VIDEO",
                            site = "YouTube",
                        ),
                    )
            }
        coEvery { moviesApi.movieMovieIdGet(any(), any()) } returns details
    }

    @After
    fun tearDown() {
        scope.cancel()
        WholphinDispatchers.IO = Dispatchers.IO
        WholphinDispatchers.Default = Dispatchers.Default
    }

    private fun item(id: Int) =
        DiscoverItem(
            id = id,
            type = SeerrItemType.MOVIE,
            title = "Item $id",
            subtitle = null,
            overview = null,
            availability = SeerrAvailability.UNKNOWN,
            releaseDate = null,
            posterUrl = null,
            backDropUrl = null,
            logoUrl = null,
            jellyfinItemId = null,
        )

    private fun setPage(page: @Composable () -> Unit) {
        composeTestRule.setContent {
            WholphinTheme {
                NavDisplay(
                    backStack = navigationManager.backStack,
                    onBack = { navigationManager.goBack() },
                    entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
                    entryProvider = { key ->
                        NavEntry(key, contentKey = key.toString()) {
                            if (key is Destination.TrailerPlayer) Player() else page.invoke()
                        }
                    },
                )
            }
        }
        composeTestRule.waitForIdle()
    }

    @Composable
    private fun Player() {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
        Box(
            Modifier
                .fillMaxSize()
                .testTag(PLAYER)
                .focusRequester(focusRequester)
                .focusable(),
        )
    }

    private fun press(keys: List<Key>) =
        keys.forEach {
            composeTestRule.onNode(isFocused()).performKeyInput { pressKey(it) }
            composeTestRule.waitForIdle()
        }

    // Long enough for many repeats
    private fun longPress() {
        composeTestRule.onNode(isFocused()).performKeyInput {
            keyDown(Key.DirectionCenter)
            advanceEventTime(2_000)
            keyUp(Key.DirectionCenter)
        }
        composeTestRule.waitForIdle()
    }

    private fun goBack() {
        composeTestRule.runOnUiThread { navigationManager.goBack() }
        composeTestRule.waitForIdle()
    }

    private val opened: List<Destination> get() = navigationManager.backStack.drop(2)

    private fun setBrowsePage() {
        val viewModel =
            MovieBrowseViewModel(
                seerrService = seerrService,
                navigationManager = navigationManager,
                backdropService = mockk(relaxed = true),
                trailerLauncher = launcher,
            )
        setPage {
            BrowsePage(
                preferences = UserPreferences(AppPreferences.getDefaultInstance(), null),
                positionCallback = {},
                viewModel = viewModel,
            )
        }
    }

    @Test
    fun `Browse row goes back to the same item`() {
        setBrowsePage()
        press(listOf(Key.DirectionDown, Key.DirectionRight, Key.DirectionRight))
        longPress()
        // Nothing but the player, so the release of the key didn't open the item's page
        assertEquals(listOf<Destination>(TRAILER), opened)
        composeTestRule.onNodeWithTag(PLAYER).assertIsFocused()

        goBack()
        assertEquals(emptyList<Destination>(), opened)
        press(listOf(Key.DirectionCenter))
        val item = (opened.single() as Destination.DiscoveredItem).item
        assertEquals(3, item.id % 100)
        assertEquals(1, pressedRow(item))
    }

    @Test
    fun `Browse row far along goes back to the same item`() {
        setBrowsePage()
        press(List(15) { Key.DirectionRight })
        longPress()
        assertEquals(listOf<Destination>(TRAILER), opened)

        goBack()
        press(listOf(Key.DirectionCenter))
        assertEquals(16, (opened.single() as Destination.DiscoveredItem).item.id)
    }

    @Test
    fun `Going back is the same as after a short press`() {
        setBrowsePage()
        press(listOf(Key.DirectionRight, Key.DirectionRight))
        press(listOf(Key.DirectionCenter))
        assertEquals(1, opened.size)
        goBack()
        longPress()
        assertEquals(listOf<Destination>(TRAILER), opened)
        goBack()
        press(listOf(Key.DirectionCenter))
        assertEquals(3, (opened.single() as Destination.DiscoveredItem).item.id)
    }

    @Test
    fun `Without a trailer the item keeps focus`() {
        coEvery { moviesApi.movieMovieIdGet(any(), any()) } returns
            mockk<MovieDetails> { every { relatedVideos } returns emptyList() }
        setBrowsePage()
        press(listOf(Key.DirectionRight))
        longPress()
        assertEquals(emptyList<Destination>(), opened)
        press(listOf(Key.DirectionCenter))
        assertEquals(2, (opened.single() as Destination.DiscoveredItem).item.id)
    }

    @Test
    fun `Releasing the key during the lookup does not open the page`() {
        val details = CompletableDeferred<MovieDetails>()
        coEvery { moviesApi.movieMovieIdGet(any(), any()) } coAnswers { details.await() }
        setBrowsePage()
        longPress()
        longPress()
        assertEquals(emptyList<Destination>(), opened)
        composeTestRule.runOnUiThread {
            details.complete(
                mockk {
                    every { relatedVideos } returns
                        listOf(
                            RelatedVideo(
                                name = "Official Trailer",
                                type = RelatedVideo.Type.TRAILER,
                                url = "https://youtu.be/$VIDEO",
                                site = "YouTube",
                            ),
                        )
                },
            )
        }
        composeTestRule.waitForIdle()
        assertEquals(listOf<Destination>(TRAILER), opened)
    }

    @Test
    fun `Grid goes back to the same item`() {
        val clicked = mutableListOf<Int>()
        var state by mutableStateOf<DataLoadingState<List<DiscoverItem>>>(DataLoadingState.Loading)
        setPage {
            val context = LocalContext.current
            DiscoverItemGridPage(
                title = "Grid",
                items = state,
                startIndex = 0,
                onClickItem = { clicked.add(it.id) },
                onLongClickItem = { launcher.play(scope, context, it) },
            )
        }
        composeTestRule.runOnUiThread { state = DataLoadingState.Success(items) }
        composeTestRule.waitForIdle()
        press(listOf(Key.DirectionDown, Key.DirectionDown, Key.DirectionDown, Key.DirectionRight))
        longPress()
        assertEquals(listOf<Destination>(TRAILER), opened)
        assertEquals(emptyList<Int>(), clicked)

        goBack()
        press(listOf(Key.DirectionCenter))
        assertEquals(listOf(20), clicked)
    }

    @Test
    fun `Search results go back to the same item`() {
        val results = items.associateBy { mockk<SeerrSearchResult>() }
        coEvery { seerrService.search(any(), any()) } returns results.keys.toList()
        coEvery { seerrService.createDiscoverItem(any<SeerrSearchResult>()) } coAnswers { results.getValue(firstArg()) }
        val preferences = UserPreferences(AppPreferences.getDefaultInstance(), null)
        val viewModel =
            DiscoverSearchViewModel(
                navigationManager = navigationManager,
                seerrService = seerrService,
                voiceInputManager = mockk(relaxed = true),
                userPreferencesService = mockk { every { flow } returns flowOf(preferences) },
                trailerLauncher = launcher,
            )
        viewModel.search("query")
        setPage {
            DiscoverSearchPage(
                preferences = preferences,
                positionCallback = { _, _ -> },
                viewModel = viewModel,
            )
        }
        // The text field has focus & keeps the keys to itself here, so go to the results directly
        composeTestRule
            .onAllNodes(hasClickAction() and hasAnyAncestor(hasScrollToIndexAction()))[0]
            .performSemanticsAction(SemanticsActions.RequestFocus)
        press(listOf(Key.DirectionDown, Key.DirectionRight, Key.DirectionRight))
        longPress()
        assertEquals(listOf<Destination>(TRAILER), opened)

        goBack()
        press(listOf(Key.DirectionCenter))
        assertEquals(9, (opened.single() as Destination.DiscoveredItem).item.id)
    }

    private fun pressedRow(item: DiscoverItem) = if (item.id < 100) 0 else 1
}
