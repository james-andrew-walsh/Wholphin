package com.github.damontecres.wholphin.services

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.api.seerr.MoviesApi
import com.github.damontecres.wholphin.api.seerr.SeerrApiClient
import com.github.damontecres.wholphin.api.seerr.TvApi
import com.github.damontecres.wholphin.api.seerr.model.MovieDetails
import com.github.damontecres.wholphin.api.seerr.model.RelatedVideo
import com.github.damontecres.wholphin.api.seerr.model.TvDetails
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.SeerrAvailability
import com.github.damontecres.wholphin.data.model.SeerrItemType
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.configure
import com.github.damontecres.wholphin.util.reset
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.IOException
import java.util.UUID

private const val OFFICIAL = "aaaaaaaaaaa"
private const val OTHER = "bbbbbbbbbbb"
private const val TEASER = "ccccccccccc"

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class, sdk = [34])
@RunWith(RobolectricTestRunner::class)
class DiscoverTrailerLauncherTest {
    private val testDispatcher = StandardTestDispatcher()
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val moviesApi = mockk<MoviesApi>()
    private val tvApi = mockk<TvApi>()
    private val seerrService =
        mockk<SeerrService> {
            every { api } returns
                mockk<SeerrApiClient> {
                    every { moviesApi } returns this@DiscoverTrailerLauncherTest.moviesApi
                    every { tvApi } returns this@DiscoverTrailerLauncherTest.tvApi
                }
        }
    private val navigationManager =
        NavigationManager().apply {
            backStack = mutableListOf(Destination.Home(), Destination.Discover)
        }
    private val launcher = DiscoverTrailerLauncher(seerrService, navigationManager)
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        WholphinDispatchers.configure(testDispatcher)
        scope = CoroutineScope(SupervisorJob() + testDispatcher)
    }

    @After
    fun tearDown() {
        scope.cancel()
        WholphinDispatchers.reset()
    }

    private fun item(
        id: Int,
        type: SeerrItemType = SeerrItemType.MOVIE,
        jellyfinItemId: UUID? = null,
    ) = DiscoverItem(
        id = id,
        type = type,
        title = "Item $id",
        subtitle = null,
        overview = null,
        availability = SeerrAvailability.UNKNOWN,
        releaseDate = null,
        posterUrl = null,
        backDropUrl = null,
        logoUrl = null,
        jellyfinItemId = jellyfinItemId,
    )

    private fun video(
        id: String,
        name: String,
        type: RelatedVideo.Type = RelatedVideo.Type.TRAILER,
    ) = RelatedVideo(name = name, type = type, url = "https://www.youtube.com/watch?v=$id", site = "YouTube")

    private fun movie(vararg videos: RelatedVideo) =
        mockk<MovieDetails> {
            every { relatedVideos } returns videos.toList()
        }

    private fun play(
        item: DiscoverItem,
        remoteTrailersEnabled: Boolean = false,
        inAppTrailersEnabled: Boolean = true,
    ) = launcher.play(scope, context, item, remoteTrailersEnabled, inAppTrailersEnabled)

    private val opened: List<Destination> get() = navigationManager.backStack.drop(2)

    private val lastToast: String? get() = ShadowToast.getTextOfLatestToast()

    @Test
    fun `A movie plays its best trailer and falls back through the rest`() =
        runTest(testDispatcher) {
            coEvery { moviesApi.movieMovieIdGet(1, any()) } returns
                movie(
                    video(TEASER, "Teaser", RelatedVideo.Type.TEASER),
                    video(OTHER, "Trailer 2"),
                    video(OFFICIAL, "Official Trailer"),
                )

            play(item(1))
            advanceUntilIdle()

            assertEquals(
                listOf<Destination>(Destination.TrailerPlayer(listOf(OFFICIAL, OTHER, TEASER), "Official Trailer")),
                opened,
            )
        }

    @Test
    fun `A series already in the library plays its trailer`() =
        runTest(testDispatcher) {
            coEvery { tvApi.tvTvIdGet(2, any()) } returns
                mockk<TvDetails> {
                    every { relatedVideos } returns listOf(video(OFFICIAL, "Official Trailer"))
                }

            play(item(2, SeerrItemType.TV, jellyfinItemId = UUID.randomUUID()))
            advanceUntilIdle()

            assertEquals(
                listOf<Destination>(Destination.TrailerPlayer(listOf(OFFICIAL), "Official Trailer")),
                opened,
            )
        }

    @Test
    fun `The user is told that the trailer is loading`() =
        runTest(testDispatcher) {
            coEvery { moviesApi.movieMovieIdGet(1, any()) } coAnswers { CompletableDeferred<MovieDetails>().await() }

            play(item(1))
            advanceUntilIdle()

            assertEquals(context.getString(R.string.loading_trailer), lastToast)
            assertEquals(emptyList<Destination>(), opened)
        }

    @Test
    fun `Without a trailer the user stays and is told`() =
        runTest(testDispatcher) {
            coEvery { moviesApi.movieMovieIdGet(1, any()) } returns
                movie(video(OTHER, "Behind the scenes", RelatedVideo.Type.BEHIND_THE_SCENES))

            play(item(1))
            advanceUntilIdle()

            assertEquals(emptyList<Destination>(), opened)
            assertEquals(context.getString(R.string.no_trailer_available), lastToast)
        }

    @Test
    fun `After a failure the user stays, is told and can try again`() =
        runTest(testDispatcher) {
            coEvery { moviesApi.movieMovieIdGet(1, any()) } throws IOException("offline") andThen
                movie(video(OFFICIAL, "Official Trailer"))

            play(item(1))
            advanceUntilIdle()

            assertEquals(emptyList<Destination>(), opened)
            assertEquals(context.getString(R.string.trailer_load_failed), lastToast)

            play(item(1))
            advanceUntilIdle()

            assertEquals(1, opened.size)
        }

    @Test
    fun `Pressing again during the lookup opens one player`() =
        runTest(testDispatcher) {
            val details = CompletableDeferred<MovieDetails>()
            coEvery { moviesApi.movieMovieIdGet(1, any()) } coAnswers { details.await() }

            play(item(1))
            advanceUntilIdle()
            play(item(1))
            advanceUntilIdle()
            details.complete(movie(video(OFFICIAL, "Official Trailer")))
            advanceUntilIdle()

            assertEquals(1, opened.size)
            coVerify(exactly = 1) { moviesApi.movieMovieIdGet(1, any()) }
        }

    @Test
    fun `Pressing while the player opens does nothing`() =
        runTest(testDispatcher) {
            coEvery { moviesApi.movieMovieIdGet(any(), any()) } returns movie(video(OFFICIAL, "Official Trailer"))

            play(item(1))
            advanceUntilIdle()
            play(item(1))
            play(item(2))
            advanceUntilIdle()

            assertEquals(1, opened.size)
            coVerify(exactly = 1) { moviesApi.movieMovieIdGet(any(), any()) }
        }

    @Test
    fun `The same trailer plays again after going back`() =
        runTest(testDispatcher) {
            coEvery { moviesApi.movieMovieIdGet(1, any()) } returns movie(video(OFFICIAL, "Official Trailer"))

            play(item(1))
            advanceUntilIdle()
            navigationManager.goBack()
            assertEquals(Destination.Discover, navigationManager.backStack.last())
            play(item(1))
            advanceUntilIdle()

            assertEquals(1, opened.size)
        }

    @Test
    fun `Another item's lookup replaces the one in flight`() =
        runTest(testDispatcher) {
            val first = CompletableDeferred<MovieDetails>()
            coEvery { moviesApi.movieMovieIdGet(1, any()) } coAnswers { first.await() }
            coEvery { moviesApi.movieMovieIdGet(2, any()) } returns movie(video(OTHER, "Trailer"))

            play(item(1))
            advanceUntilIdle()
            play(item(2))
            first.complete(movie(video(OFFICIAL, "Official Trailer")))
            advanceUntilIdle()

            assertEquals(listOf<Destination>(Destination.TrailerPlayer(listOf(OTHER), "Trailer")), opened)
        }

    @Test
    fun `A movie and a series with the same ID are different items`() =
        runTest(testDispatcher) {
            coEvery { moviesApi.movieMovieIdGet(1, any()) } coAnswers { CompletableDeferred<MovieDetails>().await() }
            coEvery { tvApi.tvTvIdGet(1, any()) } returns
                mockk<TvDetails> {
                    every { relatedVideos } returns listOf(video(OTHER, "Trailer"))
                }

            play(item(1))
            advanceUntilIdle()
            play(item(1, SeerrItemType.TV))
            advanceUntilIdle()

            assertEquals(listOf<Destination>(Destination.TrailerPlayer(listOf(OTHER), "Trailer")), opened)
        }

    @Test
    fun `Leaving the page during the lookup drops it`() =
        runTest(testDispatcher) {
            val details = CompletableDeferred<MovieDetails>()
            coEvery { moviesApi.movieMovieIdGet(1, any()) } coAnswers { details.await() }

            play(item(1))
            advanceUntilIdle()
            val page = Destination.DiscoveredItem(item(1))
            navigationManager.navigateTo(page)
            details.complete(movie(video(OFFICIAL, "Official Trailer")))
            advanceUntilIdle()

            assertEquals(listOf<Destination>(page), opened)
        }

    @Test
    fun `People and unknown items do nothing`() =
        runTest(testDispatcher) {
            play(item(1, SeerrItemType.PERSON))
            play(item(2, SeerrItemType.UNKNOWN))
            advanceUntilIdle()

            assertEquals(emptyList<Destination>(), opened)
            assertNull(lastToast)
        }

    @Test
    fun `Does nothing in a build without trailers`() =
        runTest(testDispatcher) {
            play(item(1), remoteTrailersEnabled = false, inAppTrailersEnabled = false)
            advanceUntilIdle()

            assertEquals(emptyList<Destination>(), opened)
            assertNull(lastToast)
        }
}
