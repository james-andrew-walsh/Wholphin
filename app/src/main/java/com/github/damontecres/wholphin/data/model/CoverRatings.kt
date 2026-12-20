package com.github.damontecres.wholphin.data.model

private const val FRESH_THRESHOLD = 60

/**
 * The scores shown on a Discover cover, IMDb bottom left and Rotten Tomatoes bottom right
 *
 * Seerr only has IMDb scores for movies, so a show only ever has the Rotten Tomatoes one.
 *
 * @param imdb out of 10
 * @param rottenTomatoes the critics' percent
 */
data class CoverRatings(
    val imdb: Float? = null,
    val rottenTomatoes: Int? = null,
) {
    val rottenTomatoesFresh: Boolean? get() = rottenTomatoes?.let { it >= FRESH_THRESHOLD }
}

/**
 * The rows to get cover scores for once scrolling stops, in the order to get them
 *
 * The row just below the screen comes first, since that is where scrolling down goes next, then the
 * rows on screen from the bottom up, then the second row below and the row above.
 *
 * @param visibleRows every row on screen, top to bottom, whether it has covers or not
 * @param hasCovers whether a row is one of covers, not genres or decades
 * @param rowCount how many rows the page has
 */
fun coverRatingRows(
    visibleRows: List<Int>,
    hasCovers: (Int) -> Boolean,
    rowCount: Int,
    rowsBelow: Int = 2,
    rowsAbove: Int = 1,
): List<Int> {
    if (visibleRows.isEmpty()) return emptyList()
    val top = visibleRows.min()
    val bottom = visibleRows.max()
    val below = (bottom + 1 until rowCount).filter(hasCovers).take(rowsBelow)
    val above = (top - 1 downTo 0).filter(hasCovers).take(rowsAbove)
    val onScreen = visibleRows.sorted().filter(hasCovers).reversed()
    return (below.take(1) + onScreen + below.drop(1) + above).distinct()
}

/**
 * The covers of a row to get scores for, in the order to get them: those on screen left to right,
 * then the next ones to the right, then the one to the left
 *
 * @param visible the covers on screen, or null if the row isn't, in which case it's assumed to be
 * where rows start
 * @param count how many covers the row has
 * @param perScreen how many covers fit across the screen
 */
fun coverRatingColumns(
    visible: IntRange?,
    count: Int,
    perScreen: Int,
    extraRight: Int = 2,
    extraLeft: Int = 1,
): List<Int> {
    if (count <= 0) return emptyList()
    val shown = visible ?: (0 until perScreen)
    val right = (shown.last + 1)..(shown.last + extraRight)
    val left = (shown.first - extraLeft) until shown.first
    return (shown.toList() + right.toList() + left.toList().reversed())
        .filter { it in 0 until count }
        .distinct()
}
