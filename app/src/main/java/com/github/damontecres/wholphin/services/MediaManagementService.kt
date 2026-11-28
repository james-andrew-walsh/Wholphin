package com.github.damontecres.wholphin.services

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.damontecres.wholphin.BuildConfig
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.ui.combinePair
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.showToast
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.model.api.BaseItemKind
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Service to manage media such as deletions
 *
 * In Ourflix ([BuildConfig.LIBRARY_DELETE_ENABLED]) a delete goes through the queue service instead
 * of Jellyfin, which removes the title for everyone, see [canDeleteFromLibrary].
 */
@Singleton
class MediaManagementService
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val api: ApiClient,
        private val serverRepository: ServerRepository,
        private val userPreferencesService: UserPreferencesService,
        private val queueService: QueueService,
    ) {
        /**
         * Whether deletes go through the queue service, settable for tests of either way
         */
        internal var libraryDelete: Boolean = BuildConfig.LIBRARY_DELETE_ENABLED

        private val _deletedItemFlow =
            MutableSharedFlow<DeletedItem>(
                replay = 1,
                extraBufferCapacity = 0,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )

        /**
         * Listen for recently deleted items. Useful for ViewModels to react and refresh data
         */
        val deletedItemFlow: SharedFlow<DeletedItem> = _deletedItemFlow

        private val recentDeletes = mutableListOf<DeletedItem>()

        /**
         * The deletes of the last few minutes, for rows to hide what the server may still return, see
         * [DELETED_ITEM_HIDE_WINDOW]
         */
        fun recentlyDeleted(now: Long = System.currentTimeMillis()): List<DeletedItem> =
            synchronized(recentDeletes) {
                recentDeletes.removeAll { now - it.at > DELETED_ITEM_HIDE_WINDOW.inWholeMilliseconds }
                recentDeletes.toList()
            }

        private suspend fun emitDeleted(item: BaseItem) {
            val deleted = DeletedItem(item)
            synchronized(recentDeletes) { recentDeletes.add(deleted) }
            _deletedItemFlow.emit(deleted)
        }

        suspend fun canDelete(item: BaseItem): Boolean {
            val appPreferences = userPreferencesService.getCurrent().appPreferences
            return canDelete(item, appPreferences)
        }

        /**
         * Check if the item can be deleted. This means the app setting is enabled and the user has permission.
         */
        fun canDelete(
            item: BaseItem,
            appPreferences: AppPreferences,
        ): Boolean {
            Timber.v("canDelete %s: %s", item.id, item.canDelete)
            if (libraryDelete) return canDeleteFromLibrary(item.type, queueService.libraryAvailable.value)
            val enabled = appPreferences.interfacePreferences.enableMediaManagement
            return enabled &&
                item.canDelete &&
                if (item.type == BaseItemKind.RECORDING) {
                    serverRepository.currentUserDto
                        ?.policy
                        ?.enableLiveTvManagement == true
                } else {
                    true
                }
        }

        suspend fun collectCanDelete(
            itemFlow: Flow<BaseItem?>,
            update: (Boolean) -> Unit,
        ) {
            if (libraryDelete) {
                combine(itemFlow, queueService.libraryAvailable) { item, available ->
                    item?.let { canDeleteFromLibrary(it.type, available) } ?: false
                }.collectLatest(update)
                return
            }
            itemFlow.combinePair(userPreferencesService.flow).collectLatest { (item, prefs) ->
                val canDelete = item?.let { canDelete(item, prefs.appPreferences) } ?: false
                update.invoke(canDelete)
            }
        }

        /**
         * Delete the item.
         *
         * This item will be sent through [deletedItemFlow] for other services or view models to react.
         */
        suspend fun deleteItem(item: BaseItem): DeleteResult {
            if (libraryDelete) return deleteFromLibrary(item)
            try {
                Timber.i("Deleting %s", item.id)
                api.libraryApi.deleteItem(item.id)
                emitDeleted(item)
                return DeleteResult.Success
            } catch (ex: Exception) {
                Timber.e(ex, "Error deleting %s", item.id)
                return DeleteResult.Error(ex)
            }
        }

        /**
         * Delete through the queue service, never Jellyfin's own delete, which would leave the files
         * to Radarr or Sonarr and the requests in Seerr
         */
        private suspend fun deleteFromLibrary(item: BaseItem): DeleteResult {
            if (item.type !in libraryDeleteTypes) {
                return DeleteResult.LibraryRefused(LibraryDeleteError.UNSUPPORTED)
            }
            // The server carries on whether or not the page stays, so always hear how it went
            return withContext(NonCancellable) {
                when (val result = queueService.deleteFromLibrary(item.id)) {
                    is QueueResult.Success -> {
                        emitDeleted(item)
                        DeleteResult.Success
                    }

                    is QueueResult.Failure -> {
                        val error = LibraryDeleteError.from(result.error)
                        Timber.w("Library delete of %s refused: %s", item.id, error)
                        DeleteResult.LibraryRefused(error)
                    }
                }
            }
        }
    }

/**
 * @param at when it was deleted, in epoch milliseconds
 */
data class DeletedItem(
    val item: BaseItem,
    val at: Long = System.currentTimeMillis(),
)

sealed interface DeleteResult {
    data object Success : DeleteResult

    data class Error(
        val ex: Exception,
    ) : DeleteResult

    /**
     * The queue service didn't delete it
     */
    data class LibraryRefused(
        val error: LibraryDeleteError,
    ) : DeleteResult
}

/**
 * Convenience function to delete an item and show a Toast based on success or error
 */
fun ViewModel.deleteItem(
    context: Context,
    mediaManagementService: MediaManagementService,
    item: BaseItem,
    onSuccess: () -> Unit = {},
) = viewModelScope.launchIO {
    val title = item.deleteTitle()
    val library = mediaManagementService.libraryDelete
    if (library) {
        // A delete can take a while, so say that it started
        showToast(context, context.getString(R.string.library_delete_started, title), Toast.LENGTH_SHORT)
    }
    // Leaving the page doesn't stop a library delete, so it doesn't hide how it went either
    val result =
        withContext(if (library) NonCancellable else EmptyCoroutineContext) {
            mediaManagementService.deleteItem(item).also { r ->
                when (r) {
                    is DeleteResult.Error -> {
                        showToast(context, "Error deleting item: ${r.ex.localizedMessage}")
                    }

                    is DeleteResult.LibraryRefused -> {
                        showToast(context, context.getString(r.error.message))
                    }

                    DeleteResult.Success -> {
                        showToast(context, if (library) context.getString(R.string.library_deleted, title) else "Deleted")
                    }
                }
            }
        }
    // Only for a page that is still there, or going back would leave whatever page replaced it
    ensureActive()
    if (result is DeleteResult.Success) onSuccess.invoke()
}
