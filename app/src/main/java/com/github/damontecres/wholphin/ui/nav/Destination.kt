@file:UseSerializers(UUIDSerializer::class)

package com.github.damontecres.wholphin.ui.nav

import androidx.navigation3.runtime.NavKey
import com.github.damontecres.wholphin.data.filter.DiscoverFilter
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.CollectionFolderFilter
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.DownloadProgress
import com.github.damontecres.wholphin.data.model.GetItemsFilter
import com.github.damontecres.wholphin.data.model.HomeRowConfig
import com.github.damontecres.wholphin.preferences.PlayerBackend
import com.github.damontecres.wholphin.ui.components.ViewOptions
import com.github.damontecres.wholphin.ui.data.SortAndDirection
import com.github.damontecres.wholphin.ui.detail.series.SeasonEpisodeIds
import com.github.damontecres.wholphin.ui.preferences.PreferenceScreenOption
import com.github.damontecres.wholphin.ui.util.StringProvider
import com.github.damontecres.wholphin.util.DiscoverRequestType
import com.github.damontecres.wholphin.util.RequestHandler
import com.github.damontecres.wholphin.util.SEERR_PAGE_SIZE
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.serializer.UUIDSerializer
import java.util.UUID

/**
 * Represents a page in the app
 *
 * @param fullScreen whether the page should be full page aka not include the nav drawer
 */
@Serializable
sealed class Destination(
    val fullScreen: Boolean = false,
) : NavKey {
    @Serializable
    data class Home(
        val id: Long = 0L,
    ) : Destination()

    @Serializable
    data object HomeSettings : Destination(true)

    @Serializable
    data class Settings(
        val screen: PreferenceScreenOption,
    ) : Destination(true)

    @Serializable
    data class SubtitleSettings(
        val hdr: Boolean,
    ) : Destination(true)

    @Serializable
    data class Search(
        val query: String = "",
    ) : Destination()

    data object UserAppPreferences : Destination(true)

    @Serializable
    data class SeriesOverview(
        val itemId: UUID,
        val type: BaseItemKind,
        val seasonEpisode: SeasonEpisodeIds? = null,
    ) : Destination() {
        override fun toString(): String = "SeriesOverview(itemId=$itemId, type=$type, seasonEpisode=$seasonEpisode)"
    }

    @Serializable
    data class MediaItem(
        val itemId: UUID,
        val type: BaseItemKind,
        val collectionType: CollectionType? = null,
        val initialSongId: UUID? = null,
    ) : Destination() {
        constructor(item: BaseItem) : this(item.id, item.type, item.data.collectionType)
    }

    @Serializable
    data class Recordings(
        val itemId: UUID,
    ) : Destination()

    @Serializable
    data class Playback(
        val itemId: UUID,
        val positionMs: Long,
        val forceTranscoding: Boolean = false,
        val backend: PlayerBackend? = null,
        val shuffle: Boolean = false,
    ) : Destination(true) {
        constructor(item: BaseItem) : this(item.id, item.resumeMs)
    }

    @Serializable
    data class PlaybackList(
        val itemId: UUID,
        val filter: GetItemsFilter = GetItemsFilter(),
        val startIndex: Int? = null,
        val shuffle: Boolean = false,
        val recursive: Boolean = false,
        val sortAndDirection: SortAndDirection? = null,
    ) : Destination(true) {
        override fun toString(): String = "PlaybackList(itemId=$itemId)"
    }

    /**
     * Plays YouTube trailers inside the app
     *
     * @param videoIds the video to play first, followed by those to try if it can't be played
     * @param title what is being played, for when there is nothing to show
     */
    @Serializable
    data class TrailerPlayer(
        val videoIds: List<String>,
        val title: String?,
    ) : Destination(true) {
        override fun toString(): String = "TrailerPlayer(videoId=${videoIds.firstOrNull()}, count=${videoIds.size}, hash=${hashCode()})"
    }

    /**
     * Shows a rating site's page inside the app
     *
     * @param url the page, which has to pass [com.github.damontecres.wholphin.data.model.MovieRatings.isAllowedRatingPage]
     * @param title what the page is about, for when there is nothing to show
     */
    @Serializable
    data class WebPage(
        val url: String,
        val title: String?,
    ) : Destination(true)

    @Serializable
    data class FilteredCollection(
        val itemId: UUID,
        val parentType: BaseItemKind,
        val filter: CollectionFolderFilter,
        val recursive: Boolean,
        val collectionType: CollectionType,
    ) : Destination(false)

    @Serializable
    data class ItemGrid<T>(
        val title: StringProvider,
        @Contextual val request: T,
        val requestHandler: RequestHandler<T>,
        val initialPosition: Int = 0,
        val viewOptions: ViewOptions = ViewOptions(),
    ) : Destination(false)

    @Serializable
    data class MoreHomeRow(
        val title: StringProvider,
        val config: HomeRowConfig,
        val initialPosition: Int,
    ) : Destination(false)

    @Serializable
    data class Slideshow(
        val parentId: UUID,
        val index: Int,
        val filter: CollectionFolderFilter,
        val sortAndDirection: SortAndDirection,
        val recursive: Boolean,
        val startSlideshow: Boolean,
    ) : Destination(true)

    @Serializable
    data object Favorites : Destination(false)

    @Serializable
    data object Discover : Destination(false)

    @Serializable
    data object Downloads : Destination(false)

    @Serializable
    data object Queue : Destination(false)

    @Serializable
    data object Tried : Destination(false)

    @Serializable
    data object Stats : Destination(false)

    /**
     * @param type movies, or series
     */
    @Serializable
    data class LibrarySizes(
        val type: BaseItemKind,
    ) : Destination(false)

    /**
     * @param downloadId the download client's ID from Seerr's queue
     * @param progress what Seerr said when the page was opened, shown until there is something better
     */
    @Serializable
    data class DownloadDetail(
        val downloadId: String,
        val tmdbId: Int,
        val is4k: Boolean,
        val progress: DownloadProgress,
        val item: DiscoverItem,
    ) : Destination(true) {
        // This goes into the logs and crash reports, which don't need what is being downloaded
        override fun toString(): String = "DownloadDetail(tmdbId=$tmdbId, is4k=$is4k)"
    }

    @Serializable
    data class DiscoveredItem(
        val item: DiscoverItem,
        // Index to scroll to on the person page grid
        val startIndex: Int = 0,
        // For a person: list only the films they directed
        val directedOnly: Boolean = false,
    ) : Destination(false)

    /**
     * Every film in a TMDB collection (a franchise), from a movie's page
     */
    @Serializable
    data class DiscoverCollection(
        val collectionId: Int,
        val name: String,
    ) : Destination(false)

    @Serializable
    data class DiscoverMoreResult(
        val type: DiscoverRequestType,
        val startIndex: Int = SEERR_PAGE_SIZE,
        val initialFilter: DiscoverFilter = DiscoverFilter(),
        val titleOverride: StringProvider? = null,
    ) : Destination(false)

    @Serializable
    data object NowPlaying : Destination(true)

    @Serializable
    data object UpdateApp : Destination(true)

    @Serializable
    data object License : Destination(true)

    @Serializable
    data object Debug : Destination(true)
}
