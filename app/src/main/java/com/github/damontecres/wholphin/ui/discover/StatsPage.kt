package com.github.damontecres.wholphin.ui.discover

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.DiskShares
import com.github.damontecres.wholphin.data.model.LibraryMove
import com.github.damontecres.wholphin.data.model.LibraryStats
import com.github.damontecres.wholphin.data.model.StatsUpdated
import com.github.damontecres.wholphin.data.model.StorageLocation
import com.github.damontecres.wholphin.data.model.diskShares
import com.github.damontecres.wholphin.data.model.formatLibrarySize
import com.github.damontecres.wholphin.data.model.statsUpdated
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.QueueResult
import com.github.damontecres.wholphin.services.QueueService
import com.github.damontecres.wholphin.services.moveFailureMessage
import com.github.damontecres.wholphin.ui.components.GridTitle
import com.github.damontecres.wholphin.ui.components.LoadingPage
import com.github.damontecres.wholphin.ui.components.TextButton
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.tryRequestFocus
import com.github.damontecres.wholphin.util.DataLoadingState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jellyfin.sdk.model.api.BaseItemKind
import java.text.NumberFormat
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

private val LOCATION_NAME_WIDTH = 120.dp
private val LOCATION_SPACE_WIDTH = 220.dp

// The service caches the numbers for a minute, so there's no point asking more often
private val STATS_REFRESH_INTERVAL = 60.seconds

// While something is being moved, to follow it
private val MOVING_REFRESH_INTERVAL = 15.seconds

/**
 * @param refreshFailed the last refresh failed, the numbers are what was there before
 */
data class StatsState(
    val stats: DataLoadingState<LibraryStats> = DataLoadingState.Pending,
    val refreshFailed: Boolean = false,
)

@HiltViewModel
class StatsViewModel
    @Inject
    constructor(
        private val queueService: QueueService,
        private val navigationManager: NavigationManager,
    ) : ViewModel() {
        private val _state = MutableStateFlow(StatsState())
        val state: StateFlow<StatsState> = _state

        /**
         * The moves to other locations, the ones going on show under the bars
         */
        val moves: StateFlow<List<LibraryMove>> = queueService.moves

        // One call at a time, so that older numbers never replace newer ones
        private val mutex = Mutex()

        init {
            // A delete changed the library, so whatever is showing is out of date
            viewModelScope.launchIO {
                queueService.libraryChanges.drop(1).collect { refresh() }
            }
        }

        /**
         * Show what takes up the space, movies or series
         */
        fun openSizes(type: BaseItemKind) {
            navigationManager.navigateTo(Destination.LibrarySizes(type))
        }

        fun retry() {
            _state.update { if (it.stats is DataLoadingState.Success) it else it.copy(stats = DataLoadingState.Loading) }
            viewModelScope.launchIO { refresh() }
        }

        suspend fun refresh() {
            // A move that ended changes the numbers, refreshMoves says so through libraryChanges
            queueService.refreshMoves()
            mutex.withLock {
                val result = queueService.stats()
                _state.update { current ->
                    when (result) {
                        is QueueResult.Success -> {
                            StatsState(DataLoadingState.Success(result.value))
                        }

                        is QueueResult.Failure -> {
                            if (current.stats is DataLoadingState.Success) {
                                current.copy(refreshFailed = true)
                            } else {
                                current.copy(stats = DataLoadingState.Error())
                            }
                        }
                    }
                }
            }
        }
    }

/**
 * How big the library is and how much of the disk is free, to read from the couch
 */
@Composable
fun StatsPage(
    modifier: Modifier = Modifier,
    viewModel: StatsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val moves by viewModel.moves.collectAsState()

    // Each time the page shows, then once a minute while it does. The app keeps no stats between
    // visits: the last reading shows only until this one replaces it
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refresh()
                delay(if (viewModel.moves.value.any { it.open }) MOVING_REFRESH_INTERVAL else STATS_REFRESH_INTERVAL)
            }
        }
    }

    when (val stats = state.stats) {
        DataLoadingState.Pending,
        DataLoadingState.Loading,
        -> {
            LoadingPage(modifier)
        }

        is DataLoadingState.Error -> {
            DownloadsMessage(
                message = stringResource(R.string.stats_load_error),
                detail = null,
                onRetry = viewModel::retry,
                modifier = modifier,
            )
        }

        is DataLoadingState.Success<LibraryStats> -> {
            StatsContent(
                stats = stats.data,
                moves = moves,
                refreshFailed = state.refreshFailed,
                onRefresh = viewModel::retry,
                onClickSizes = viewModel::openSizes,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun StatsContent(
    stats: LibraryStats,
    moves: List<LibraryMove>,
    refreshFailed: Boolean,
    onRefresh: () -> Unit,
    onClickSizes: (BaseItemKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val moviesFocus = remember { FocusRequester() }
    val showsFocus = remember { FocusRequester() }
    // Coming back from a list lands on the tile it was opened from
    var showsFocused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { (if (showsFocused) showsFocus else moviesFocus).tryRequestFocus("stats") }
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val unknown = stringResource(R.string.stats_unknown)
    val colors = statsColors()

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp),
        modifier =
            modifier
                .fillMaxSize()
                .padding(start = 32.dp, top = 16.dp, end = 32.dp, bottom = 32.dp),
    ) {
        GridTitle(title = stringResource(R.string.stats_title))
        Column(
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.widthIn(max = 960.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val movies = stats.movies
                StatsTile(
                    label = stringResource(R.string.stats_movies),
                    color = colors.movies,
                    headline =
                        movies?.count?.let {
                            pluralStringResource(R.plurals.stats_movie_count, it, numbers.format(it))
                        } ?: unknown,
                    lines = listOfNotNull(formatLibrarySize(movies?.bytes)),
                    onClick = {
                        showsFocused = false
                        onClickSizes.invoke(BaseItemKind.MOVIE)
                    },
                    modifier =
                        Modifier
                            .weight(1f)
                            .focusRequester(moviesFocus),
                )
                val shows = stats.shows
                StatsTile(
                    label = stringResource(R.string.stats_shows),
                    color = colors.shows,
                    headline =
                        shows?.count?.let {
                            pluralStringResource(R.plurals.stats_show_count, it, numbers.format(it))
                        } ?: unknown,
                    lines =
                        listOfNotNull(
                            shows?.episodes?.let {
                                pluralStringResource(R.plurals.stats_episode_count, it, numbers.format(it))
                            },
                            formatLibrarySize(shows?.bytes),
                        ),
                    onClick = {
                        showsFocused = true
                        onClickSizes.invoke(BaseItemKind.SERIES)
                    },
                    modifier =
                        Modifier
                            .weight(1f)
                            .focusRequester(showsFocus),
                )
                val free = formatLibrarySize(stats.disk?.freeBytes)
                val total = formatLibrarySize(stats.disk?.totalBytes)
                StatsTile(
                    label = stringResource(R.string.stats_free),
                    color = colors.free,
                    headline = free?.let { stringResource(R.string.stats_free_amount, it) } ?: unknown,
                    lines = listOfNotNull(total?.let { stringResource(R.string.stats_of_total, it) }),
                    modifier = Modifier.weight(1f),
                )
            }
            DiskBar(stats = stats, colors = colors)
            shownMoves(moves).forEach { move ->
                Text(
                    text = moveLine(move),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Row(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val updated =
                when (val at = statsUpdated(stats.updated)) {
                    StatsUpdated.JustNow -> stringResource(R.string.stats_updated_just_now)
                    is StatsUpdated.At -> stringResource(R.string.stats_updated_at, at.text)
                    null -> null
                }
            updated?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            if (refreshFailed) {
                Text(
                    text = stringResource(R.string.downloads_refresh_error),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            TextButton(
                stringRes = R.string.stats_refresh,
                onClick = onRefresh,
            )
        }
    }
}

internal data class StatsColors(
    val movies: Color,
    val shows: Color,
    val other: Color,
    val free: Color,
)

/**
 * @param neutral what the uncolored parts of the bar are shades of
 */
@Composable
internal fun statsColors(neutral: Color = MaterialTheme.colorScheme.onBackground) =
    StatsColors(
        movies = MaterialTheme.colorScheme.primary,
        shows = MaterialTheme.colorScheme.tertiary,
        other = neutral.copy(alpha = 0.6f),
        // The empty part of the bar, dimmer than everything else on it
        free = neutral.copy(alpha = 0.18f),
    )

/**
 * @param onClick null for a tile that only says something, which doesn't take focus
 */
@Composable
private fun StatsTile(
    label: String,
    color: Color,
    headline: String,
    lines: List<String>,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(12.dp)
    val container = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    if (onClick == null) {
        StatsTileContent(label, color, headline, lines, modifier.clip(shape).background(container))
        return
    }
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = container,
                contentColor = MaterialTheme.colorScheme.onSurface,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedContentColor = MaterialTheme.colorScheme.onSurface,
                pressedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                pressedContentColor = MaterialTheme.colorScheme.onSurface,
            ),
        border =
            ClickableSurfaceDefaults.border(
                focusedBorder = Border(BorderStroke(3.dp, MaterialTheme.colorScheme.onSurface), shape = shape),
            ),
        modifier = modifier,
    ) {
        StatsTileContent(label, color, headline, lines, Modifier.fillMaxWidth())
    }
}

@Composable
private fun StatsTileContent(
    label: String,
    color: Color,
    headline: String,
    lines: List<String>,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.padding(20.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LegendDot(color)
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = headline,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        lines.forEach {
            Text(
                text = it,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * A bar across each location's disk, or across the one disk for a service without locations:
 * movies, TV, everything else and free, with one legend. Nothing without the disks' sizes.
 */
@Composable
private fun DiskBar(
    stats: LibraryStats,
    colors: StatsColors,
) {
    val locations = stats.locations.mapNotNull { location -> location.diskShares()?.let { location to it } }
    val overall = stats.diskShares()
    if (locations.size < 2 && overall == null) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (locations.size < 2) {
            DiskShareBar(
                shares = overall!!,
                colors = colors,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(28.dp),
            )
        } else {
            // One line each, so that a third disk still fits on the screen
            locations.forEach { (location, shares) ->
                LocationBar(location, shares, colors)
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            LegendItem(stringResource(R.string.stats_movies), colors.movies)
            LegendItem(stringResource(R.string.stats_tv), colors.shows)
            LegendItem(stringResource(R.string.stats_other), colors.other)
            LegendItem(stringResource(R.string.stats_free), colors.free)
        }
    }
}

@Composable
private fun LocationBar(
    location: StorageLocation,
    shares: DiskShares,
    colors: StatsColors,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = location.name,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(LOCATION_NAME_WIDTH),
        )
        DiskShareBar(
            shares = shares,
            colors = colors,
            modifier =
                Modifier
                    .weight(1f)
                    .height(24.dp),
        )
        val free = formatLibrarySize(location.freeBytes)
        val total = formatLibrarySize(location.totalBytes)
        val low = location.low == true
        Text(
            text =
                when {
                    free == null || total == null -> ""
                    low -> stringResource(R.string.stats_location_storage_low, free, total)
                    else -> stringResource(R.string.stats_location_storage, free, total)
                },
            style = MaterialTheme.typography.bodyLarge,
            color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(LOCATION_SPACE_WIDTH),
        )
    }
}

/**
 * The bar itself, also in the nav drawer
 */
@Composable
internal fun DiskShareBar(
    shares: DiskShares,
    colors: StatsColors,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.clip(CircleShape)) {
        listOf(
            shares.movies to colors.movies,
            shares.shows to colors.shows,
            shares.other to colors.other,
            shares.free to colors.free,
        ).forEach { (share, color) ->
            // A weight must be positive, an empty share takes no room
            if (share > 0f) {
                Box(
                    Modifier
                        .weight(share)
                        .fillMaxHeight()
                        .background(color),
                )
            }
        }
    }
}

@Composable
private fun LegendItem(
    label: String,
    color: Color,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendDot(color)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Start,
        )
    }
}

@Composable
private fun LegendDot(color: Color) {
    Box(
        Modifier
            .size(14.dp)
            .clip(CircleShape)
            .background(color),
    )
}

// Moves the Stats page lists: those still going, then the latest that ended today
private const val SHOWN_MOVES = 4

private fun shownMoves(moves: List<LibraryMove>): List<LibraryMove> =
    (
        moves.filter { it.open }.sortedWith(compareBy({ it.state == "queued" }, { it.id })) +
            moves.filter { !it.open }.sortedByDescending { it.id }
    ).take(SHOWN_MOVES)

@Composable
private fun moveLine(move: LibraryMove): String {
    val title = titleWithYear(move.name, move.year)
    val to = move.to.orEmpty()
    return when {
        move.state == "queued" -> stringResource(R.string.move_queued_line, title, to)
        move.open -> stringResource(R.string.move_in_progress_line, title, to)
        move.state == "done" -> stringResource(R.string.move_done, title, to)
        else -> stringResource(R.string.move_failed_because, title, stringResource(moveFailureMessage(move.error)))
    }
}
