package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.BuildConfig
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.ItemLocation
import com.github.damontecres.wholphin.data.model.LibraryDeleteResponse
import com.github.damontecres.wholphin.data.model.LibraryMove
import com.github.damontecres.wholphin.data.model.LibraryMoveResponse
import com.github.damontecres.wholphin.data.model.LibraryMoves
import com.github.damontecres.wholphin.data.model.LibrarySizes
import com.github.damontecres.wholphin.data.model.LibraryStats
import com.github.damontecres.wholphin.data.model.QueueAckResponse
import com.github.damontecres.wholphin.data.model.QueueNotices
import com.github.damontecres.wholphin.data.model.QueueRemovals
import com.github.damontecres.wholphin.data.model.QueueRemoveResponse
import com.github.damontecres.wholphin.data.model.QueueStatus
import com.github.damontecres.wholphin.data.model.UnavailableResponse
import com.github.damontecres.wholphin.data.model.endedMoves
import com.github.damontecres.wholphin.services.hilt.StandardOkHttpClient
import com.github.damontecres.wholphin.util.WholphinDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.jellyfin.sdk.model.api.BaseItemKind
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// Beside the status service, with the same rules for where it can be
private const val QUEUE_PORT = 8098

private const val HTTP_OK = 200
private const val HTTP_ACCEPTED = 202
private const val HTTP_NOT_FOUND = 404
private val JSON_MEDIA_TYPE = "application/json".toMediaType()
private const val ERROR_PARTIAL = "partial"

// A delete resolves everything with Radarr, Sonarr, Seerr and Jellyfin before it acts, then acts in
// each of them, which can take much longer than the other calls
private val LIBRARY_DELETE_TIMEOUT = 60.seconds

// How often to check that the library endpoints still answer, sooner after they didn't
private val LIBRARY_CHECK_INTERVAL = 5.minutes
private val LIBRARY_RECHECK_INTERVAL = 1.minutes

// Checks in a row without an answer before the library counts as gone. One slow answer from a busy
// server mustn't hide the drawer's storage bar (2026-12-06).
internal const val LIBRARY_MISSED_CHECKS_TO_HIDE = 3

private const val HTTP_SERVICE_UNAVAILABLE = 503
private const val ERROR_NOT_CONFIGURED = "not_configured"

/**
 * What came back from the queue service
 */
sealed interface QueueResult<out T> {
    data class Success<T>(
        val value: T,
    ) : QueueResult<T>

    /**
     * @param error the service's error code, null if it couldn't be reached or didn't say
     */
    data class Failure(
        val error: String? = null,
    ) : QueueResult<Nothing>
}

/**
 * The address of a path on the queue service, see [lanServiceUrl]
 */
internal fun queueServiceUrl(
    seerrUrl: String?,
    path: String,
    query: Map<String, String> = emptyMap(),
): HttpUrl? =
    lanServiceUrl(seerrUrl, QUEUE_PORT)
        ?.addPathSegments(path)
        ?.apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
        ?.build()

/**
 * Normalize a response of the queue service, only a 200 with a body that reads is a success
 */
internal inline fun <reified T> parseQueueResponse(
    code: Int,
    body: String,
): QueueResult<T> =
    if (code == HTTP_OK) {
        try {
            QueueResult.Success(serviceJson.decodeFromString<T>(body))
        } catch (_: SerializationException) {
            QueueResult.Failure()
        } catch (_: IllegalArgumentException) {
            QueueResult.Failure()
        }
    } else {
        QueueResult.Failure(serviceErrorCode(body))
    }

/**
 * Normalize the response to acknowledging a notice
 *
 * A notice the service doesn't have is as good as acknowledged, it is gone either way.
 *
 * @return whether the notice is gone
 */
internal fun parseAckResponse(
    code: Int,
    body: String,
): QueueResult<Boolean> =
    if (code == HTTP_NOT_FOUND) {
        QueueResult.Success(true)
    } else {
        when (val result = parseQueueResponse<QueueAckResponse>(code, body)) {
            is QueueResult.Success -> QueueResult.Success(result.value.acknowledged)
            is QueueResult.Failure -> result
        }
    }

internal fun removeRequestBody(key: String): RequestBody = jsonBody("key" to key)

internal fun libraryDeleteRequestBody(itemId: String): RequestBody = jsonBody("itemId" to itemId)

internal fun libraryMoveRequestBody(
    itemId: String,
    location: String,
): RequestBody = jsonBody("itemId" to itemId, "location" to location)

/**
 * The response to a move, which the service queues and answers with 202
 */
internal fun parseMoveResponse(
    code: Int,
    body: String,
): QueueResult<LibraryMoveResponse> = parseQueueResponse(if (code == HTTP_ACCEPTED) HTTP_OK else code, body)

private fun jsonBody(vararg values: Pair<String, String>): RequestBody =
    Json
        .encodeToString(
            JsonObject.serializer(),
            JsonObject(values.associate { (name, value) -> name to JsonPrimitive(value) }),
        ).toRequestBody(JSON_MEDIA_TYPE)

/**
 * The client for a delete, which waits as long as the service takes
 */
internal fun libraryDeleteClient(client: OkHttpClient): OkHttpClient =
    client
        .newBuilder()
        .readTimeout(LIBRARY_DELETE_TIMEOUT)
        .writeTimeout(LIBRARY_DELETE_TIMEOUT)
        .callTimeout(LIBRARY_DELETE_TIMEOUT)
        .build()

/**
 * Client for the queue service, which has every download of every user and can remove them
 *
 * The service is optional, so everything that can go wrong comes back as a result.
 */
@Singleton
class QueueService
    @Inject
    constructor(
        @StandardOkHttpClient okHttpClient: OkHttpClient,
        private val seerrServerRepository: SeerrServerRepository,
        private val serverRepository: ServerRepository,
    ) {
        private val client = lanServiceClient(okHttpClient)
        private val deleteClient = libraryDeleteClient(client)

        private val _removals = MutableStateFlow(0)

        /**
         * Counts the removals made from the app, so that pages showing what was removed know they
         * are out of date
         */
        val removals: StateFlow<Int> = _removals

        private val _libraryAvailable = MutableStateFlow(false)

        /**
         * Whether the service answered for the library, its Stats, at the last check that got an
         * answer, for up to [LIBRARY_MISSED_CHECKS_TO_HIDE] checks without one. Delete and the Stats
         * page only show while it does, so an older service without them hides both.
         */
        val libraryAvailable: StateFlow<Boolean> = _libraryAvailable

        private val _libraryChanges = MutableStateFlow(0)

        /**
         * Counts the deletes from the library made from the app, including ones that stopped
         * partway, so that anything showing the library's size knows it is out of date. The app keeps
         * no stats of its own: the Stats page fetches again when this changes, and the service clears
         * its own cache after a delete.
         */
        val libraryChanges: StateFlow<Int> = _libraryChanges

        private val _latestStats = MutableStateFlow<LibraryStats?>(null)

        /**
         * The last stats the service sent, for the drawer's storage bar. Fetched again by the regular
         * check, by [requestLibraryCheck] and after a delete.
         */
        val latestStats: StateFlow<LibraryStats?> = _latestStats

        private val _moves = MutableStateFlow<List<LibraryMove>>(emptyList())

        /**
         * The moves going on and those that ended in the last day, as last read by [refreshMoves]
         */
        val moves: StateFlow<List<LibraryMove>> = _moves

        // One read of the moves at a time, so that an older list never replaces a newer one
        private val movesMutex = Mutex()

        // Asks the regular check to run now, at most one waiting
        private val libraryCheckRequests = Channel<Unit>(Channel.CONFLATED)

        // The Seerr server and Jellyfin user that libraryAvailable is for
        private var librarySource: Pair<String?, Any?>? = null

        suspend fun queue(): QueueResult<QueueStatus> =
            call("v1/queue", null) { code, body -> parseQueueResponse(code, body) }

        /**
         * Remove what a row is for, the row's download and its request
         */
        suspend fun remove(key: String): QueueResult<QueueRemoveResponse> {
            val result =
                call("v1/queue/remove", removeRequestBody(key)) { code, body ->
                    parseQueueResponse<QueueRemoveResponse>(code, body)
                }
            if (result is QueueResult.Success) _removals.update { it + 1 }
            return result
        }

        /**
         * The current user's notices which haven't been acknowledged
         */
        suspend fun notices(): QueueResult<QueueNotices> =
            call("v1/notices", null) { code, body -> parseQueueResponse(code, body) }

        suspend fun acknowledge(id: Int): QueueResult<Boolean> =
            call("v1/notices/$id/ack", ByteArray(0).toRequestBody()) { code, body -> parseAckResponse(code, body) }

        suspend fun unavailable(): QueueResult<UnavailableResponse> =
            call("v1/unavailable", null) { code, body -> parseQueueResponse(code, body) }

        /**
         * Everything removed from the queue so far, by anyone, newest first
         */
        suspend fun removalHistory(): QueueResult<QueueRemovals> =
            call("v1/removals", null) { code, body -> parseQueueResponse(code, body) }

        /**
         * Delete a movie, series, season or episode for everyone: its files, downloads, requests and
         * everyone's watch history. Can't be undone.
         *
         * @param itemId the Jellyfin item
         */
        suspend fun deleteFromLibrary(itemId: UUID): QueueResult<LibraryDeleteResponse> {
            Timber.i("Deleting %s from the library", itemId)
            val result =
                call("v1/library/delete", libraryDeleteRequestBody(itemId.toString()), deleteClient) { code, body ->
                    parseQueueResponse<LibraryDeleteResponse>(code, body)
                }
            // A delete that stopped partway may have removed files too
            if (result is QueueResult.Success || (result as? QueueResult.Failure)?.error == ERROR_PARTIAL) {
                _libraryChanges.update { it + 1 }
                // The drawer's storage bar, the service cleared its own cache
                requestLibraryCheck()
            }
            return result
        }

        /**
         * Move a movie or show to another location. The service queues it and makes it in the
         * background, see [moves].
         */
        suspend fun move(
            itemId: UUID,
            location: String,
        ): QueueResult<LibraryMoveResponse> {
            Timber.i("Moving %s to %s", itemId, location)
            val result =
                call("v1/library/move", libraryMoveRequestBody(itemId.toString(), location)) { code, body ->
                    parseMoveResponse(code, body)
                }
            if (result is QueueResult.Success) {
                result.value.move?.let { move -> _moves.update { list -> list.filterNot { it.id == move.id } + move } }
            }
            return result
        }

        /**
         * Read the moves again. One that ended since the last reading changed the library, so
         * whatever shows its size or where things are is told, as after a delete.
         */
        suspend fun refreshMoves(): QueueResult<LibraryMoves> =
            movesMutex.withLock {
                val result = call("v1/library/moves", null) { code, body -> parseQueueResponse<LibraryMoves>(code, body) }
                if (result is QueueResult.Success) {
                    val ended = endedMoves(_moves.value, result.value.moves)
                    _moves.value = result.value.moves
                    if (ended.isNotEmpty()) {
                        _libraryChanges.update { it + 1 }
                        requestLibraryCheck()
                    }
                }
                result
            }

        /**
         * Where a movie or show is kept, and whether it is being moved
         */
        suspend fun itemLocation(itemId: UUID): QueueResult<ItemLocation> =
            call("v1/library/location", null, query = mapOf("itemId" to itemId.toString())) { code, body ->
                parseQueueResponse(code, body)
            }

        /**
         * How big the library is and how much space is free
         */
        suspend fun stats(): QueueResult<LibraryStats> = readStats().first

        /**
         * @return the result, and the HTTP status if the service answered at all
         */
        private suspend fun readStats(): Pair<QueueResult<LibraryStats>, Int?> {
            var status: Int? = null
            val result =
                call("v1/stats", null) { code, body ->
                    status = code
                    parseQueueResponse<LibraryStats>(code, body)
                }
            if (result is QueueResult.Success) {
                _libraryAvailable.value = true
                _latestStats.value = result.value
            }
            return result to status
        }

        /**
         * Every movie, or every show for [BaseItemKind.SERIES], the largest first
         */
        suspend fun librarySizes(type: BaseItemKind): QueueResult<LibrarySizes> {
            val path = if (type == BaseItemKind.SERIES) "v1/stats/shows" else "v1/stats/movies"
            // The slow client: the first read of the shows list goes through every episode, which
            // took 17 s on the NAS (2026-12-16)
            return call(path, null, deleteClient) { code, body -> parseQueueResponse(code, body) }
        }

        // Checks in a row that got no usable answer, only touched by the check
        private var missedChecks = 0

        /**
         * Check whether the library endpoints answer, see [libraryAvailable]. A service without them
         * hides the library at once. A check with no answer, or an error that may pass, keeps the
         * last answer until [LIBRARY_MISSED_CHECKS_TO_HIDE] in a row.
         */
        suspend fun checkLibrary() {
            val (result, status) = readStats()
            val notThere =
                status == HTTP_NOT_FOUND ||
                    (status == HTTP_SERVICE_UNAVAILABLE && (result as? QueueResult.Failure)?.error == ERROR_NOT_CONFIGURED)
            when {
                result is QueueResult.Success -> {
                    missedChecks = 0
                }

                notThere -> {
                    missedChecks = 0
                    _libraryAvailable.value = false
                }

                else -> {
                    missedChecks++
                    if (missedChecks >= LIBRARY_MISSED_CHECKS_TO_HIDE) _libraryAvailable.value = false
                }
            }
        }

        /**
         * Check the library now rather than at the next regular check, say when the drawer opens.
         * Does nothing unless [keepLibraryChecked] is running.
         */
        fun requestLibraryCheck() {
            libraryCheckRequests.trySend(Unit)
        }

        /**
         * Keep [libraryAvailable] current for as long as the caller stays active. Starts over for
         * another Seerr server or user, but keeps the last answer when the app only comes back to
         * the front, so Delete and Stats don't blink.
         */
        suspend fun keepLibraryChecked() {
            if (!BuildConfig.LIBRARY_DELETE_ENABLED && !BuildConfig.STATS_PAGE_ENABLED) return
            combine(
                seerrServerRepository.currentServer.map { it?.url },
                serverRepository.currentUserFlow.map { it?.id },
            ) { url, userId -> url to userId }
                .distinctUntilChanged()
                .collectLatest { current ->
                    if (current != librarySource) {
                        librarySource = current
                        _libraryAvailable.value = false
                        _latestStats.value = null
                        missedChecks = 0
                    }
                    if (current.first == null || current.second == null) return@collectLatest
                    while (true) {
                        checkLibrary()
                        // Sooner after a missed check, even while the last answer is still shown
                        val interval =
                            if (_libraryAvailable.value && missedChecks == 0) LIBRARY_CHECK_INTERVAL else LIBRARY_RECHECK_INTERVAL
                        withTimeoutOrNull(interval) { libraryCheckRequests.receive() }
                    }
                }
        }

        /**
         * @param post the body to POST, or null to GET
         */
        private suspend fun <T> call(
            path: String,
            post: RequestBody?,
            client: OkHttpClient = this.client,
            query: Map<String, String> = emptyMap(),
            parse: (Int, String) -> QueueResult<T>,
        ): QueueResult<T> {
            val token = serverRepository.currentUser?.accessToken ?: return QueueResult.Failure()
            val url =
                queueServiceUrl(seerrServerRepository.currentServer.first()?.url, path, query)
                    ?: return QueueResult.Failure()
            return try {
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .header(TOKEN_HEADER, token)
                        .apply { if (post != null) post(post) else get() }
                        .build()
                // Interruptible so that leaving the page doesn't leave a call running
                runInterruptible(WholphinDispatchers.IO) {
                    client.newCall(request).execute().use {
                        parse(it.code, it.body.string())
                    }
                }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                // Only the type: OkHttp quotes a header value it refuses, which here is the token
                Timber.w("Queue service failed: %s", ex.javaClass.simpleName)
                QueueResult.Failure()
            }
        }
    }
