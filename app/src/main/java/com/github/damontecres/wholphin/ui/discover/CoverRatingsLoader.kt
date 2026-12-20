package com.github.damontecres.wholphin.ui.discover

import com.github.damontecres.wholphin.data.model.CoverRatings
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.ui.launchIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import timber.log.Timber

// A few at a time, so rows and images aren't starved on weak Wi-Fi
private const val MAX_CONCURRENT_COVER_REQUESTS = 3

/**
 * Gets the scores for Discover covers, a few at a time, in the order asked for
 *
 * @param fetch null when the scores couldn't be found out right now, to try again next time
 */
class CoverRatingsLoader(
    private val scope: CoroutineScope,
    private val fetch: suspend (DiscoverItem) -> CoverRatings?,
) {
    private val _ratings = MutableStateFlow<Map<Int, CoverRatings>>(mapOf())

    /**
     * The scores on the covers, by item ID
     */
    val ratings: StateFlow<Map<Int, CoverRatings>> = _ratings

    private val lock = Any()
    private val queue = ArrayDeque<DiscoverItem>()
    private val inFlight = mutableSetOf<Int>()
    private var workers = 0

    /**
     * Get the scores for these covers, first to last, in place of whatever was still waiting
     *
     * Covers already known or being fetched are skipped, so moving a row only fetches its edges.
     * Requests already sent finish, since their answers will be wanted when scrolling back.
     */
    fun request(items: List<DiscoverItem>) {
        synchronized(lock) {
            val known = _ratings.value
            queue.clear()
            items
                .distinctBy { it.id }
                .filterTo(queue) { it.id !in known && it.id !in inFlight }
            while (workers < MAX_CONCURRENT_COVER_REQUESTS && workers < queue.size) {
                workers++
                scope.launchIO { work() }
            }
        }
    }

    private suspend fun work() {
        while (true) {
            val item =
                synchronized(lock) {
                    queue.removeFirstOrNull()?.also { inFlight.add(it.id) } ?: run {
                        workers--
                        return
                    }
                }
            val result =
                try {
                    fetch(item)
                } catch (ex: CancellationException) {
                    synchronized(lock) { workers-- }
                    throw ex
                } catch (ex: Exception) {
                    Timber.w("Cover ratings failed: %s", ex.javaClass.simpleName)
                    null
                } finally {
                    synchronized(lock) { inFlight.remove(item.id) }
                }
            // Null means it failed, so leave it out to try again when scrolling next stops
            if (result != null) {
                _ratings.update { it + (item.id to result) }
            }
        }
    }
}
