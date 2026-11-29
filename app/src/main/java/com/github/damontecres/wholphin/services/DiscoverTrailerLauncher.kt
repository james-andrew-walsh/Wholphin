package com.github.damontecres.wholphin.services

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import com.github.damontecres.wholphin.BuildConfig
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.api.seerr.model.RelatedVideo
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.SeerrItemType
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.util.WholphinDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plays the trailer of a title straight from a Discover row or grid, without opening its page
 *
 * This is shared, so there is only ever one lookup. Call it from the main thread.
 */
@Singleton
class DiscoverTrailerLauncher
    @Inject
    constructor(
        private val seerrService: SeerrService,
        private val navigationManager: NavigationManager,
    ) {
        private data class Title(
            val type: SeerrItemType,
            val id: Int,
        )

        private var lookupTitle: Title? = null
        private var lookupJob: Job? = null
        private var toast: Toast? = null

        /**
         * Look up the trailers of the [item] and play the best one, as the trailer button on its page would
         *
         * Does nothing for anything that isn't a movie or series. A lookup for another item is
         * cancelled, but asking for the same item again doesn't start over. Leaving the current page
         * during the lookup drops it, so a trailer can't open on top of something else.
         *
         * @param scope the lookup is cancelled with this
         * @param context an activity, see [TrailerService.onClick]
         */
        fun play(
            scope: CoroutineScope,
            context: Context,
            item: DiscoverItem,
            remoteTrailersEnabled: Boolean = BuildConfig.REMOTE_TRAILERS_ENABLED,
            inAppTrailersEnabled: Boolean = BuildConfig.IN_APP_TRAILERS_ENABLED,
        ) {
            if (!remoteTrailersEnabled && !inAppTrailersEnabled) return
            if (item.type != SeerrItemType.MOVIE && item.type != SeerrItemType.TV) return
            val page = navigationManager.backStack.lastOrNull() ?: return
            // The page below still takes key presses while the player opens
            if (page is Destination.TrailerPlayer) return
            val title = Title(item.type, item.id)
            if (lookupJob?.isActive == true && lookupTitle == title) return

            lookupJob?.cancel()
            lookupTitle = title
            lookupJob =
                scope.launch(WholphinDispatchers.Main) {
                    showToast(context, R.string.loading_trailer)
                    try {
                        val videos = withContext(WholphinDispatchers.IO) { relatedVideos(title) }
                        val trailers =
                            TrailerService.bestFirst(
                                TrailerService.fromRelatedVideos(videos, remoteTrailersEnabled, inAppTrailersEnabled),
                                inAppTrailersEnabled,
                            )
                        if (!navigationManager.isCurrent(page)) {
                            Timber.d("Left the page before the trailer of %s was found", title)
                            return@launch
                        }
                        val best = trailers.firstOrNull()
                        if (best == null) {
                            showToast(context, R.string.no_trailer_available)
                        } else {
                            toast?.cancel()
                            TrailerService.onClick(
                                context,
                                best,
                                navigationManager::navigateTo,
                                trailers,
                                remoteTrailersEnabled,
                                inAppTrailersEnabled,
                            )
                        }
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        Timber.e(ex, "Error getting the trailer of %s", title)
                        if (navigationManager.isCurrent(page)) showToast(context, R.string.trailer_load_failed)
                    }
                }
        }

        private suspend fun relatedVideos(title: Title): List<RelatedVideo>? =
            if (title.type == SeerrItemType.MOVIE) {
                seerrService.api.moviesApi
                    .movieMovieIdGet(movieId = title.id)
                    .relatedVideos
            } else {
                seerrService.api.tvApi
                    .tvTvIdGet(tvId = title.id)
                    .relatedVideos
            }

        // Toasts queue up, so without cancelling the outcome would wait for the loading one to go away
        private fun showToast(
            context: Context,
            @StringRes text: Int,
        ) {
            toast?.cancel()
            toast = Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).also { it.show() }
        }
    }
