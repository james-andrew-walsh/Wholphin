package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.util.ApiRequestPager
import com.github.damontecres.wholphin.util.HomeRowLoadingState
import kotlinx.coroutines.CancellationException
import org.jellyfin.sdk.model.api.BaseItemKind
import timber.log.Timber
import kotlin.time.Duration.Companion.minutes

/**
 * How long rows keep hiding a deleted item that the server still returns. Jellyfin removes it once it
 * has processed the delete, usually within seconds. Not for ever: Jellyfin derives an item's ID from
 * its path, so a title requested again can come back with the same ID.
 */
internal val DELETED_ITEM_HIDE_WINDOW = 5.minutes

/**
 * Whether this delete removed [other]: the item itself, and for a series or season everything in it,
 * such as its episodes in Continue watching or Next up
 */
fun DeletedItem.removes(other: BaseItem): Boolean {
    val id = item.id
    if (other.id == id) return true
    return when (item.type) {
        BaseItemKind.SERIES -> other.data.seriesId == id

        BaseItemKind.SEASON -> other.data.seasonId == id || (other.type == BaseItemKind.EPISODE && other.data.parentId == id)

        else -> false
    }
}

/**
 * The items without those removed by any of [deleted]. Empty slots stay where they are.
 */
fun List<BaseItem?>.withoutDeleted(deleted: Collection<DeletedItem>): List<BaseItem?> =
    if (deleted.isEmpty()) this else filter { item -> item == null || deleted.none { it.removes(item) } }

/**
 * A list that pages from the server can't be filtered, so after a delete it is fetched again from the
 * start instead. A fetch that fails leaves the list as it is.
 */
suspend fun List<BaseItem?>.refreshIfPaged() {
    try {
        (this as? ApiRequestPager<*>)?.refreshPagesAfter(0)
    } catch (ex: CancellationException) {
        throw ex
    } catch (ex: Exception) {
        Timber.e(ex, "Error refreshing after a delete")
    }
}

suspend fun HomeRowLoadingState.refreshIfPaged() {
    (this as? HomeRowLoadingState.Success)?.items?.refreshIfPaged()
}

/**
 * The row without the items removed by [deleted]. A row that pages is left as it is, see
 * [refreshIfPaged].
 */
fun HomeRowLoadingState.withoutDeleted(deleted: Collection<DeletedItem>): HomeRowLoadingState {
    if (this !is HomeRowLoadingState.Success || deleted.isEmpty() || items is ApiRequestPager<*>) return this
    val remaining = items.withoutDeleted(deleted)
    return if (remaining.size == items.size) this else copy(items = remaining)
}
