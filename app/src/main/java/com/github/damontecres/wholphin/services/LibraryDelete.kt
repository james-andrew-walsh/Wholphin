package com.github.damontecres.wholphin.services

import androidx.annotation.StringRes
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.ui.seasonEpisode
import org.jellyfin.sdk.model.api.BaseItemKind

/**
 * The types the queue service can delete from the library
 */
val libraryDeleteTypes = setOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.EPISODE)

/**
 * Whether Delete shows for an item: the queue service answers and it is a type the service deletes.
 * Not Jellyfin's permission or the app's Manage Media setting, which are for Jellyfin's own delete.
 */
fun canDeleteFromLibrary(
    type: BaseItemKind,
    serviceAvailable: Boolean,
): Boolean = serviceAvailable && type in libraryDeleteTypes

/**
 * The name a delete confirms and reports. An episode or a season also says which show, so that
 * deleting one never reads as deleting the whole show.
 */
fun BaseItem.deleteTitle(): String {
    val parts =
        when (type) {
            BaseItemKind.EPISODE -> listOf(data.seriesName, data.seasonEpisode, name?.let { "- $it" })
            BaseItemKind.SEASON -> listOf(data.seriesName, name)
            else -> listOf(name)
        }
    return parts.filterNot { it.isNullOrBlank() }.joinToString(" ")
}

/**
 * Why the queue service didn't delete something
 */
enum class LibraryDeleteError(
    @param:StringRes val message: Int,
) {
    BAD_REQUEST(R.string.library_delete_error_bad_request),
    UNAUTHORIZED(R.string.library_delete_error_unauthorized),
    NOT_ALLOWED(R.string.library_delete_error_not_allowed),
    NOT_FOUND(R.string.library_delete_error_not_found),
    UNSUPPORTED(R.string.library_delete_error_unsupported),

    /** Radarr or Sonarr don't agree with Jellyfin about the item or its files, nothing changed */
    MISMATCH(R.string.library_delete_error_mismatch),

    /** Another delete is running */
    BUSY(R.string.library_delete_error_busy),

    /** Some steps ran, then one failed */
    PARTIAL(R.string.library_delete_error_partial),

    /** The service has no Jellyfin key of its own */
    NOT_CONFIGURED(R.string.library_delete_error_not_configured),

    /** The service answered with a code the app doesn't know */
    UNKNOWN(R.string.library_delete_error_unknown),

    /** No answer, or not one from the service. The delete may still have happened */
    NO_ANSWER(R.string.library_delete_error_no_answer),
    ;

    companion object {
        /**
         * @param code the `error` of the service's response, null if there was none
         */
        fun from(code: String?): LibraryDeleteError =
            when (code) {
                null -> NO_ANSWER
                "bad_request" -> BAD_REQUEST
                "unauthorized" -> UNAUTHORIZED
                "not_allowed" -> NOT_ALLOWED
                "not_found" -> NOT_FOUND
                "unsupported" -> UNSUPPORTED
                "mismatch" -> MISMATCH
                "busy" -> BUSY
                "partial" -> PARTIAL
                "not_configured" -> NOT_CONFIGURED
                else -> UNKNOWN
            }
    }
}
