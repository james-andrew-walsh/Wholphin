package com.github.damontecres.wholphin.services

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.showToast
import java.util.UUID

// A move to another storage location. The service queues it and makes it in the background, so
// this only says whether it was queued; the pages follow it through QueueService.moves.

/**
 * What to tell the user when the service refused a move
 */
@StringRes
fun moveErrorMessage(code: String?): Int =
    when (code) {
        "no_space" -> R.string.move_error_no_space
        "busy" -> R.string.move_error_busy
        "unmanaged" -> R.string.move_error_unmanaged
        "not_configured" -> R.string.move_error_not_configured
        else -> R.string.move_error_unknown
    }

/**
 * Why a move that was under way didn't finish
 */
@StringRes
fun moveFailureMessage(code: String?): Int =
    when (code) {
        "no_space" -> R.string.move_error_no_space
        "not_allowed" -> R.string.move_failure_not_allowed
        "remove_failed" -> R.string.move_failure_remove_failed
        "copy_failed", "copy_mismatch" -> R.string.move_failure_copy
        "destination_exists" -> R.string.move_failure_destination_exists
        "not_in_library" -> R.string.move_failure_not_in_library
        "move_timeout" -> R.string.move_failure_timeout
        else -> R.string.move_failure_unknown
    }

/**
 * Ask the service to move a movie or show, and say how that went
 *
 * @param title for the messages
 */
fun ViewModel.moveItem(
    context: Context,
    queueService: QueueService,
    itemId: UUID,
    title: String,
    location: String,
) = viewModelScope.launchIO {
    when (val result = queueService.move(itemId, location)) {
        is QueueResult.Success -> {
            showToast(context, context.getString(R.string.move_started, title, location), Toast.LENGTH_SHORT)
        }

        is QueueResult.Failure -> {
            showToast(context, context.getString(moveErrorMessage(result.error)))
        }
    }
}
