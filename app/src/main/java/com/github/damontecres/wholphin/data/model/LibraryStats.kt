package com.github.damontecres.wholphin.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.UUID

// What the queue service sends for a delete from the library and for the Stats page. A part that the
// service couldn't read is null, and so is any number it didn't have, so the page shows what it can.

private const val BYTES_PER_GB = 1024.0 * 1024.0 * 1024.0
private const val GB_PER_TB = 1024.0
private const val JUST_NOW_SECONDS = 90L

/**
 * What a delete removed
 *
 * @param files how many files went
 * @param historyCleared how many users' watch history was cleared
 */
@Serializable
data class LibraryDeleted(
    val type: String? = null,
    val name: String? = null,
    val files: Int = 0,
    val bytes: Long = 0,
    val historyCleared: Int = 0,
)

/**
 * The response to a delete, the steps are only for the record
 */
@Serializable
data class LibraryDeleteResponse(
    val deleted: LibraryDeleted = LibraryDeleted(),
    val steps: List<JsonElement> = emptyList(),
)

@Serializable
data class MovieStats(
    val count: Int? = null,
    val bytes: Long? = null,
)

@Serializable
data class ShowStats(
    val count: Int? = null,
    val episodes: Int? = null,
    val bytes: Long? = null,
)

@Serializable
data class DiskStats(
    val freeBytes: Long? = null,
    val totalBytes: Long? = null,
)

/**
 * One place the media is kept, a disk of its own
 *
 * @param movieBytes how much of it the movies take, null if the service couldn't tell
 * @param low under the room the service keeps free: new downloads for it wait, and moves to it
 * are refused. Null if the service couldn't tell, or is older than the space guard
 */
@Serializable
data class StorageLocation(
    val name: String = "",
    val freeBytes: Long? = null,
    val totalBytes: Long? = null,
    val movieBytes: Long? = null,
    val showBytes: Long? = null,
    val low: Boolean? = null,
)

/**
 * @param disk the free and total space over every location
 * @param locations each location, in the service's order
 * @param updated when the service read the numbers, ISO 8601
 */
@Serializable
data class LibraryStats(
    val movies: MovieStats? = null,
    val shows: ShowStats? = null,
    val disk: DiskStats? = null,
    val locations: List<StorageLocation> = emptyList(),
    val updated: String? = null,
)

/**
 * A movie, or a show with all of its episodes
 *
 * @param id the Jellyfin item, without one it can't be opened or deleted
 * @param episodes how many have files, null for a movie
 */
@Serializable
data class LibrarySizeItem(
    val id: String = "",
    val name: String = "",
    val year: Int? = null,
    val episodes: Int? = null,
    val bytes: Long = 0,
    val location: String? = null,
) {
    val itemId: UUID? get() = id.toUUIDOrNull()
}

/**
 * @param items the largest first
 */
@Serializable
data class LibrarySizes(
    val items: List<LibrarySizeItem> = emptyList(),
) {
    /**
     * The items which say what they are, each once
     */
    fun valid(): List<LibrarySizeItem> = items.filter { it.itemId != null }.distinctBy { it.id }
}

/**
 * The shares of the disk for the bar, each from 0 to 1, in the order movies, TV, everything else,
 * free. Null without a total, or with numbers that can't be right.
 */
data class DiskShares(
    val movies: Float,
    val shows: Float,
    val other: Float,
    val free: Float,
)

fun LibraryStats.diskShares(): DiskShares? = diskShares(disk?.totalBytes, disk?.freeBytes, movies?.bytes, shows?.bytes)

/**
 * The shares of this location's own disk
 */
fun StorageLocation.diskShares(): DiskShares? = diskShares(totalBytes, freeBytes, movieBytes, showBytes)

private fun diskShares(
    totalBytes: Long?,
    freeBytes: Long?,
    movies: Long?,
    shows: Long?,
): DiskShares? {
    val total = totalBytes?.takeIf { it > 0 } ?: return null
    val free = freeBytes?.takeIf { it in 0..total } ?: return null
    val movieBytes = movies?.coerceAtLeast(0) ?: 0
    val showBytes = shows?.coerceAtLeast(0) ?: 0
    val used = total - free
    // Sizes are added up from Radarr and Sonarr, which can disagree a little with the disk
    val scale = if (movieBytes + showBytes > used && used > 0) used.toDouble() / (movieBytes + showBytes) else 1.0
    val movieShare = (movieBytes * scale / total).toFloat()
    val showShare = (showBytes * scale / total).toFloat()
    val freeShare = free.toFloat() / total
    val otherShare = (1f - movieShare - showShare - freeShare).coerceAtLeast(0f)
    return DiskShares(movieShare, showShare, otherShare, freeShare)
}

/**
 * A size in GB, or in TB from 1 TB, with two decimals so that a delete of a few GB visibly changes
 * a size in TB. Binary units, as Radarr, Sonarr and the NAS show them.
 *
 * @return null for a size that is missing or can't be right
 */
fun formatLibrarySize(
    bytes: Long?,
    locale: Locale = Locale.getDefault(),
): String? {
    if (bytes == null || bytes < 0) return null
    val gb = bytes / BYTES_PER_GB
    return if (gb >= GB_PER_TB) {
        String.format(locale, "%.2f TB", gb / GB_PER_TB)
    } else {
        String.format(locale, "%.2f GB", gb)
    }
}

/**
 * When the stats were read, for "Updated ..."
 */
sealed interface StatsUpdated {
    data object JustNow : StatsUpdated

    /**
     * @param text the time, with the date if it wasn't today
     */
    data class At(
        val text: String,
    ) : StatsUpdated
}

/**
 * @return null if the service didn't say when, or said something unreadable
 */
fun statsUpdated(
    updated: String?,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): StatsUpdated? {
    val at =
        try {
            updated?.let(Instant::parse)
        } catch (_: DateTimeParseException) {
            null
        } ?: return null
    if (now.epochSecond - at.epochSecond < JUST_NOW_SECONDS) return StatsUpdated.JustNow
    val sameDay = at.atZone(zone).toLocalDate() == now.atZone(zone).toLocalDate()
    val pattern = if (sameDay) "h:mm a" else "MMM d, h:mm a"
    return StatsUpdated.At(DateTimeFormatter.ofPattern(pattern, locale).withZone(zone).format(at))
}

private val OPEN_MOVE_STATES = setOf("queued", "moving", "scanning", "restoring")

/**
 * A move of a movie or show to another location, made by the service in the background
 *
 * @param itemId the Jellyfin item it was, which Jellyfin replaces with [newItemId] once moved
 * @param state queued, moving, scanning, restoring, then done or failed
 * @param error why it failed
 * @param restored how many users' watch states were put back
 */
@Serializable
data class LibraryMove(
    val id: Int = 0,
    val itemId: String = "",
    val newItemId: String? = null,
    val type: String? = null,
    val name: String = "",
    val year: Int? = null,
    val from: String? = null,
    val to: String? = null,
    val bytes: Long = 0,
    val state: String = "",
    val error: String? = null,
    val restored: Int = 0,
) {
    val open: Boolean get() = state in OPEN_MOVE_STATES

    /**
     * Whether it is a move of this item, from before or after
     */
    fun isFor(id: UUID): Boolean = itemId.toUUIDOrNull() == id || newItemId?.toUUIDOrNull() == id
}

/**
 * The moves still going and those that ended in the last day, oldest first
 */
@Serializable
data class LibraryMoves(
    val moves: List<LibraryMove> = emptyList(),
    val locations: List<String> = emptyList(),
)

@Serializable
data class LibraryMoveResponse(
    val move: LibraryMove? = null,
)

/**
 * Where a movie or show is kept
 *
 * @param location null when it is in none of them
 * @param move its move, while there is one
 */
@Serializable
data class ItemLocation(
    val itemId: String = "",
    val type: String? = null,
    val location: String? = null,
    val locations: List<String> = emptyList(),
    val move: LibraryMove? = null,
)

/**
 * The moves which ended between two readings, done or failed
 */
fun endedMoves(
    before: List<LibraryMove>,
    after: List<LibraryMove>,
): List<LibraryMove> {
    val wasOpen = before.filter { it.open }.map { it.id }.toSet()
    return after.filter { it.id in wasOpen && !it.open }
}

/**
 * Where a title can go
 *
 * @param freeBytes the location's free space, null if not known
 */
data class MoveDestination(
    val name: String,
    val freeBytes: Long?,
)

/**
 * Every location but [from], in the service's order, with the free space the stats say it has
 */
fun moveDestinations(
    from: String?,
    names: List<String>,
    locations: List<StorageLocation>,
): List<MoveDestination> =
    names
        .filter { it.isNotBlank() && it != from }
        .distinct()
        .map { name -> MoveDestination(name, locations.firstOrNull { it.name == name }?.freeBytes) }
