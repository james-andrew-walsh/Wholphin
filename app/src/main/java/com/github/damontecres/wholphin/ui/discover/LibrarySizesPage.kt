package com.github.damontecres.wholphin.ui.discover

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.LibraryMove
import com.github.damontecres.wholphin.data.model.LibrarySizeItem
import com.github.damontecres.wholphin.data.model.LibraryStats
import com.github.damontecres.wholphin.data.model.StorageLocation
import com.github.damontecres.wholphin.data.model.formatLibrarySize
import com.github.damontecres.wholphin.data.model.keyAfterRemoval
import com.github.damontecres.wholphin.data.model.moveDestinations
import com.github.damontecres.wholphin.services.MediaManagementService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.QueueResult
import com.github.damontecres.wholphin.services.QueueService
import com.github.damontecres.wholphin.services.deleteItem
import com.github.damontecres.wholphin.services.moveItem
import com.github.damontecres.wholphin.ui.components.CircularProgress
import com.github.damontecres.wholphin.ui.components.ConfirmDeleteDialog
import com.github.damontecres.wholphin.ui.components.GridTitle
import com.github.damontecres.wholphin.ui.components.LoadingPage
import com.github.damontecres.wholphin.ui.components.MoveDialog
import com.github.damontecres.wholphin.ui.components.TextButton
import com.github.damontecres.wholphin.ui.ifElse
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.tryRequestFocus
import com.github.damontecres.wholphin.util.DataLoadingState
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.text.NumberFormat
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private val SIZE_LINE_HEIGHT = 44.dp

// While something is being moved, to follow it
private val MOVING_REFRESH_INTERVAL = 10.seconds
private val MOVES_REFRESH_INTERVAL = 60.seconds

/**
 * @param refreshFailed the last refresh failed, the list is what was there before
 * @param deleting the items being deleted
 */
data class LibrarySizesState(
    val items: DataLoadingState<List<LibrarySizeItem>> = DataLoadingState.Pending,
    val refreshFailed: Boolean = false,
    val deleting: Set<UUID> = emptySet(),
)

@HiltViewModel(assistedFactory = LibrarySizesViewModel.Factory::class)
class LibrarySizesViewModel
    @AssistedInject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val queueService: QueueService,
        private val mediaManagementService: MediaManagementService,
        private val navigationManager: NavigationManager,
        @Assisted private val type: BaseItemKind,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(type: BaseItemKind): LibrarySizesViewModel
        }

        private val _state = MutableStateFlow(LibrarySizesState())
        val state: StateFlow<LibrarySizesState> = _state

        /**
         * The moves to other locations, a line being moved says so
         */
        val moves: StateFlow<List<LibraryMove>> = queueService.moves

        /**
         * The last stats, for the locations and their free space
         */
        val stats: StateFlow<LibraryStats?> = queueService.latestStats

        // One call at a time, so that an older list never replaces a newer one
        private val mutex = Mutex()

        init {
            // Also from the item's own page, or a show's when one of its episodes went
            viewModelScope.launchIO {
                queueService.libraryChanges.drop(1).collect { refresh() }
            }
            viewModelScope.launchIO {
                mediaManagementService.deletedItemFlow.collect { deleted ->
                    _state.update { it.without(setOf(deleted.item.id)) }
                }
            }
        }

        fun retry() {
            _state.update { it.copy(items = DataLoadingState.Loading) }
            viewModelScope.launchIO { refresh() }
        }

        /**
         * A move that ended changed the list, which then comes again through libraryChanges
         */
        suspend fun refreshMoves() {
            queueService.refreshMoves()
        }

        suspend fun refresh() {
            mutex.withLock {
                val result = queueService.librarySizes(type)
                _state.update { current ->
                    when (result) {
                        is QueueResult.Success -> {
                            val gone = mediaManagementService.recentlyDeleted().map { it.item.id }.toSet()
                            current
                                .copy(items = DataLoadingState.Success(result.value.valid()), refreshFailed = false)
                                .without(gone)
                        }

                        is QueueResult.Failure -> {
                            if (current.items is DataLoadingState.Success) {
                                current.copy(refreshFailed = true)
                            } else {
                                current.copy(items = DataLoadingState.Error())
                            }
                        }
                    }
                }
            }
        }

        /**
         * Move it to another location. The service makes the move in the background.
         */
        fun move(
            item: LibrarySizeItem,
            location: String,
        ) {
            val id = item.itemId ?: return
            moveItem(context, queueService, id, item.year?.let { "${item.name} ($it)" } ?: item.name, location)
        }

        fun open(item: LibrarySizeItem) {
            item.itemId?.let { navigationManager.navigateTo(Destination.MediaItem(it, type)) }
        }

        /**
         * Delete it for everyone, its line goes once that worked
         */
        fun delete(item: LibrarySizeItem) {
            val id = item.itemId ?: return
            var start = false
            _state.update {
                start = id !in it.deleting
                it.copy(deleting = it.deleting + id)
            }
            if (!start) return
            deleteItem(context, mediaManagementService, BaseItem(BaseItemDto(id = id, type = type, name = item.name)))
                .invokeOnCompletion { _state.update { it.copy(deleting = it.deleting - id) } }
        }
    }

private fun LibrarySizesState.without(ids: Set<UUID>): LibrarySizesState {
    val list = (items as? DataLoadingState.Success)?.data ?: return this
    return copy(items = DataLoadingState.Success(list.filterNot { it.itemId in ids }))
}

/**
 * Every movie, or every show, one line each, the largest first, to find and delete what takes up
 * space
 */
@Composable
fun LibrarySizesPage(
    type: BaseItemKind,
    modifier: Modifier = Modifier,
    viewModel: LibrarySizesViewModel =
        hiltViewModel<LibrarySizesViewModel, LibrarySizesViewModel.Factory>(
            key = type.name,
            creationCallback = { it.create(type) },
        ),
) {
    val state by viewModel.state.collectAsState()
    val moves by viewModel.moves.collectAsState()
    val stats by viewModel.stats.collectAsState()

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.refresh()
            while (true) {
                viewModel.refreshMoves()
                delay(if (viewModel.moves.value.any { it.open }) MOVING_REFRESH_INTERVAL else MOVES_REFRESH_INTERVAL)
            }
        }
    }

    when (val items = state.items) {
        DataLoadingState.Pending,
        DataLoadingState.Loading,
        -> {
            LoadingPage(modifier)
        }

        is DataLoadingState.Error -> {
            DownloadsMessage(
                message = stringResource(R.string.stats_sizes_load_error),
                detail = null,
                onRetry = viewModel::retry,
                modifier = modifier,
            )
        }

        is DataLoadingState.Success<List<LibrarySizeItem>> -> {
            if (items.data.isEmpty()) {
                DownloadsMessage(
                    message = stringResource(R.string.stats_sizes_empty),
                    detail = null,
                    onRetry = viewModel::retry,
                    modifier = modifier,
                )
            } else {
                LibrarySizesList(
                    type = type,
                    items = items.data,
                    state = state,
                    moves = moves,
                    locations = stats?.locations.orEmpty(),
                    onClickItem = viewModel::open,
                    onDelete = viewModel::delete,
                    onMove = viewModel::move,
                    modifier = modifier,
                )
            }
        }
    }
}

@Composable
private fun LibrarySizesList(
    type: BaseItemKind,
    items: List<LibrarySizeItem>,
    state: LibrarySizesState,
    moves: List<LibraryMove>,
    locations: List<StorageLocation>,
    onClickItem: (LibrarySizeItem) -> Unit,
    onDelete: (LibrarySizeItem) -> Unit,
    onMove: (LibrarySizeItem, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var focusedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val restoredRow = remember { listState.firstVisibleItemIndex }
    val focusedRow =
        items.indexOfFirst { it.id == focusedKey }.takeIf { it >= 0 } ?: restoredRow.coerceAtMost(items.lastIndex)
    val focusRequester = remember { FocusRequester() }
    // Not saved, so that coming back to the page focuses the line it was left on
    var focusRestored by remember { mutableStateOf(false) }
    var previousKeys by remember { mutableStateOf(items.map { it.id }) }
    var confirming by remember { mutableStateOf<LibrarySizeItem?>(null) }
    var choosing by remember { mutableStateOf<LibrarySizeItem?>(null) }
    val numbers = remember { NumberFormat.getIntegerInstance() }
    // Where things are only means something with more than one place
    val locationNames = locations.map { it.name }.filter { it.isNotBlank() }
    val canMove = locationNames.size > 1

    // The line with focus goes when it's deleted, a remote would have nothing focused
    LaunchedEffect(items) {
        val keys = items.map { it.id }
        keyAfterRemoval(previousKeys, keys, focusedKey)?.let {
            focusedKey = it
            focusRestored = false
        }
        previousKeys = keys
    }

    confirming?.let { item ->
        ConfirmDeleteDialog(
            itemTitle =
                listOfNotNull(titleWithYear(item.name, item.year), formatLibrarySize(item.bytes))
                    .joinToString("  •  "),
            onCancel = { confirming = null },
            onConfirm = {
                confirming = null
                onDelete.invoke(item)
            },
        )
    }

    choosing?.let { item ->
        MoveDialog(
            itemTitle =
                listOfNotNull(titleWithYear(item.name, item.year), formatLibrarySize(item.bytes))
                    .joinToString("  •  "),
            from = item.location,
            destinations = moveDestinations(item.location, locationNames, locations),
            onCancel = { choosing = null },
            onMove = {
                choosing = null
                onMove.invoke(item, it)
            },
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        GridTitle(
            title = stringResource(if (type == BaseItemKind.SERIES) R.string.stats_shows else R.string.stats_movies),
            modifier = Modifier.padding(top = 16.dp),
        )
        val count =
            pluralStringResource(
                if (type == BaseItemKind.SERIES) R.plurals.stats_show_count else R.plurals.stats_movie_count,
                items.size,
                numbers.format(items.size),
            )
        Text(
            text = listOfNotNull(count, formatLibrarySize(items.sumOf { it.bytes })).joinToString("  •  "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.refreshFailed) {
            Text(
                text = stringResource(R.string.downloads_refresh_error),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 40.dp),
            modifier =
                Modifier
                    .focusRestorer()
                    .weight(1f)
                    .fillMaxWidth(),
        ) {
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                val restoreFocus = index == focusedRow && !focusRestored
                if (restoreFocus) {
                    LaunchedEffect(Unit) { focusRestored = focusRequester.tryRequestFocus("sizes") }
                }
                val id = item.itemId
                LibrarySizeRow(
                    item = item,
                    deleting = id in state.deleting,
                    showLocation = canMove,
                    move = if (canMove) moves.lastOrNull { id != null && it.isFor(id) && it.open } else null,
                    onClick = { onClickItem.invoke(item) },
                    onClickDelete = { confirming = item },
                    onClickMove = if (canMove && item.location != null) ({ choosing = item }) else null,
                    cardModifier = Modifier.ifElse(restoreFocus, Modifier.focusRequester(focusRequester)),
                    modifier = Modifier.onFocusChanged { if (it.hasFocus) focusedKey = item.id },
                )
            }
        }
    }
}

/**
 * A line, with Move and Delete as buttons after it. OK on the line opens it, Right and OK moves,
 * Right twice and OK deletes.
 *
 * @param showLocation write which location it is on
 * @param move its move, while it is being moved
 * @param onClickMove null when it can't be moved
 * @param cardModifier for the line itself, not the buttons
 * @param modifier for the line and the buttons together
 */
@Composable
private fun LibrarySizeRow(
    item: LibrarySizeItem,
    deleting: Boolean,
    showLocation: Boolean,
    move: LibraryMove?,
    onClick: () -> Unit,
    onClickDelete: () -> Unit,
    onClickMove: (() -> Unit)?,
    modifier: Modifier = Modifier,
    cardModifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .height(SIZE_LINE_HEIGHT),
    ) {
        Surface(
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
            colors =
                ClickableSurfaceDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    focusedContainerColor = MaterialTheme.colorScheme.onSurface,
                    focusedContentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    pressedContainerColor = MaterialTheme.colorScheme.onSurface,
                    pressedContentColor = MaterialTheme.colorScheme.inverseOnSurface,
                ),
            modifier =
                cardModifier
                    .weight(1f)
                    .height(SIZE_LINE_HEIGHT),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
            ) {
                Text(
                    text = titleWithYear(item.name, item.year),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                item.episodes?.let {
                    Text(
                        text = pluralStringResource(R.plurals.stats_episode_count, it, it.toString()),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
                if (showLocation) {
                    Text(
                        text =
                            move?.let {
                                val label = if (it.state == "queued") R.string.move_queued else R.string.move_in_progress
                                stringResource(label, it.to.orEmpty())
                            }
                                ?: item.location.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
                Text(
                    text = formatLibrarySize(item.bytes).orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            }
        }
        // Stays the same button while moving so that it keeps focus
        if (onClickMove != null) {
            TextButton(
                onClick = { if (move == null) onClickMove.invoke() },
            ) {
                if (move != null) {
                    CircularProgress(Modifier.size(24.dp))
                } else {
                    Text(text = stringResource(R.string.move))
                }
            }
        }
        // Stays the same button while deleting so that it keeps focus
        TextButton(
            onClick = { if (!deleting) onClickDelete.invoke() },
        ) {
            if (deleting) {
                CircularProgress(Modifier.size(24.dp))
            } else {
                Text(text = stringResource(R.string.delete))
            }
        }
    }
}
