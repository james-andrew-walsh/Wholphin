package com.github.damontecres.wholphin.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSizeIn
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.BuildConfig
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.ItemLocation
import com.github.damontecres.wholphin.data.model.LibraryMove
import com.github.damontecres.wholphin.data.model.moveDestinations
import com.github.damontecres.wholphin.services.QueueResult
import com.github.damontecres.wholphin.services.QueueService
import com.github.damontecres.wholphin.services.moveItem
import com.github.damontecres.wholphin.ui.FontAwesome
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

// Often enough to see a move's steps, the service checks on it every 15 seconds
private val MOVING_REFRESH_INTERVAL = 10.seconds
private val LOCATION_REFRESH_INTERVAL = 60.seconds

@HiltViewModel
class ItemLocationViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val queueService: QueueService,
    ) : ViewModel() {
        private val _location = MutableStateFlow<ItemLocation?>(null)
        val location: StateFlow<ItemLocation?> = _location
        val moves = queueService.moves
        val stats = queueService.latestStats
        val available = queueService.libraryAvailable

        /**
         * Its move: one going on, or one that ended while this page was open
         */
        fun moveOf(itemId: UUID): LibraryMove? =
            queueService.moves.value.lastOrNull { it.isFor(itemId) } ?: _location.value?.move

        suspend fun refresh(itemId: UUID) {
            val result = queueService.itemLocation(itemId)
            if (result is QueueResult.Success) _location.value = result.value
            if (moveOf(itemId)?.open == true) queueService.refreshMoves()
        }

        fun move(
            itemId: UUID,
            title: String,
            location: String,
        ) = moveItem(context, queueService, itemId, title, location)
    }

/**
 * Which storage location a movie or show is on, always written out, and Move to another one. Shows
 * nothing without the queue service, or with only one location.
 *
 * @param title for the dialog and the messages
 */
@Composable
fun LocationButton(
    itemId: UUID,
    title: String,
    modifier: Modifier = Modifier,
    viewModel: ItemLocationViewModel = hiltViewModel(key = "location-$itemId"),
) {
    if (!BuildConfig.LIBRARY_DELETE_ENABLED) return
    val available by viewModel.available.collectAsState()
    val location by viewModel.location.collectAsState()
    val moves by viewModel.moves.collectAsState()
    val stats by viewModel.stats.collectAsState()
    var choosing by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, itemId) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refresh(itemId)
                delay(if (viewModel.moveOf(itemId)?.open == true) MOVING_REFRESH_INTERVAL else LOCATION_REFRESH_INTERVAL)
            }
        }
    }

    val here = location ?: return
    if (!available || here.locations.size < 2) return
    val move = moves.lastOrNull { it.isFor(itemId) } ?: here.move
    val label =
        when {
            move?.state == "queued" -> stringResource(R.string.move_queued, move.to.orEmpty())
            move?.open == true -> stringResource(R.string.move_in_progress, move.to.orEmpty())
            move?.state == "done" -> move.to
            else -> here.location
        } ?: return
    // Moved, the page is for an item Jellyfin no longer has
    val canMove = move?.open != true && move?.state != "done" && here.location != null

    Button(
        onClick = { if (canMove) choosing = true },
        contentPadding = DefaultButtonPadding,
        modifier =
            modifier.requiredSizeIn(
                minWidth = MinButtonSize,
                minHeight = MinButtonSize,
                maxHeight = MinButtonSize,
            ),
    ) {
        Text(
            text = stringResource(R.string.fa_hard_drive),
            style = MaterialTheme.typography.titleSmall,
            fontFamily = FontAwesome,
            modifier = Modifier.padding(start = 4.dp),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            modifier = Modifier.padding(end = 4.dp),
        )
    }

    if (choosing) {
        MoveDialog(
            itemTitle = title,
            from = here.location,
            destinations = moveDestinations(here.location, here.locations, stats?.locations.orEmpty()),
            onCancel = { choosing = false },
            onMove = {
                choosing = false
                viewModel.move(itemId, title, it)
            },
        )
    }
}
