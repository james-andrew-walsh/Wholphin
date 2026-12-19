package com.github.damontecres.wholphin.data.model

import com.github.damontecres.wholphin.services.QueueResult
import com.github.damontecres.wholphin.services.parseMoveResponse
import com.github.damontecres.wholphin.services.parseQueueResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

private const val GB = 1024L * 1024 * 1024
private const val TB = 1024 * GB

class LibraryStatsTest {
    @Test
    fun `reads every part of the stats`() {
        val result =
            parseQueueResponse<LibraryStats>(
                200,
                """
                {
                  "movies": {"count": 277, "bytes": 1099511627776},
                  "shows": {"count": 22, "episodes": 1087, "bytes": 549755813888},
                  "disk": {"freeBytes": 3298534883328, "totalBytes": 8796093022208},
                  "updated": "2026-11-28T22:00:00Z",
                  "new": {"ignored": true}
                }
                """.trimIndent(),
            )

        val stats = (result as QueueResult.Success).value
        assertEquals(MovieStats(277, TB), stats.movies)
        assertEquals(ShowStats(22, 1087, TB / 2), stats.shows)
        assertEquals(DiskStats(3 * TB, 8 * TB), stats.disk)
        assertEquals("2026-11-28T22:00:00Z", stats.updated)
    }

    @Test
    fun `a part that failed is null and the rest still reads`() {
        val result =
            parseQueueResponse<LibraryStats>(
                200,
                """{"movies": null, "shows": {"count": 3, "episodes": null, "bytes": null}, "disk": null, "updated": null}""",
            )

        val stats = (result as QueueResult.Success).value
        assertNull(stats.movies)
        assertEquals(ShowStats(count = 3), stats.shows)
        assertNull(stats.disk)
        assertNull(stats.updated)
        assertNull(stats.diskShares())
    }

    @Test
    fun `an empty object is stats with nothing in them`() {
        assertEquals(QueueResult.Success(LibraryStats()), parseQueueResponse<LibraryStats>(200, "{}"))
    }

    @Test
    fun `stats errors keep the service's code`() {
        assertEquals(
            QueueResult.Failure("not_configured"),
            parseQueueResponse<LibraryStats>(503, """{"error":"not_configured"}"""),
        )
        assertEquals(QueueResult.Failure(), parseQueueResponse<LibraryStats>(404, "404 page not found"))
        assertEquals(QueueResult.Failure(), parseQueueResponse<LibraryStats>(200, "<html></html>"))
    }

    @Test
    fun `sizes are GB below a TB and TB from there, with two decimals`() {
        assertEquals("0.00 GB", formatLibrarySize(0, Locale.US))
        assertEquals("0.50 GB", formatLibrarySize(GB / 2, Locale.US))
        assertEquals("1.00 GB", formatLibrarySize(GB, Locale.US))
        assertEquals("747.38 GB", formatLibrarySize((747.38 * GB).toLong(), Locale.US))
        assertEquals("1023.88 GB", formatLibrarySize(1023 * GB + 900 * 1024 * 1024, Locale.US))
        assertEquals("1.00 TB", formatLibrarySize(TB, Locale.US))
        assertEquals("3.51 TB", formatLibrarySize((3.51 * TB).toLong(), Locale.US))
        assertEquals("14.55 TB", formatLibrarySize(16_000_000_000_000, Locale.US))
        assertEquals("1,50 TB", formatLibrarySize(TB * 3 / 2, Locale.GERMANY))
    }

    @Test
    fun `a delete of about 10 GB visibly changes the free space in TB`() {
        val before = (3.51 * TB).toLong()

        assertEquals("3.51 TB", formatLibrarySize(before, Locale.US))
        assertEquals("3.52 TB", formatLibrarySize(before + 10 * GB, Locale.US))
    }

    @Test
    fun `a size that is missing or can't be right isn't shown`() {
        assertNull(formatLibrarySize(null))
        assertNull(formatLibrarySize(-1))
    }

    @Test
    fun `the bar has movies, TV, everything else and free in proportion`() {
        val stats =
            LibraryStats(
                movies = MovieStats(bytes = 2 * TB),
                shows = ShowStats(bytes = 1 * TB),
                disk = DiskStats(freeBytes = 4 * TB, totalBytes = 8 * TB),
            )

        val shares = stats.diskShares()!!
        assertEquals(0.25f, shares.movies, 0.0001f)
        assertEquals(0.125f, shares.shows, 0.0001f)
        assertEquals(0.125f, shares.other, 0.0001f)
        assertEquals(0.5f, shares.free, 0.0001f)
    }

    @Test
    fun `the bar still shows without the sizes of movies or shows`() {
        val shares = LibraryStats(disk = DiskStats(freeBytes = 1 * TB, totalBytes = 4 * TB)).diskShares()!!

        assertEquals(0f, shares.movies, 0f)
        assertEquals(0f, shares.shows, 0f)
        assertEquals(0.75f, shares.other, 0.0001f)
        assertEquals(0.25f, shares.free, 0.0001f)
    }

    @Test
    fun `sizes bigger than the used space are scaled into it`() {
        val stats =
            LibraryStats(
                movies = MovieStats(bytes = 3 * TB),
                shows = ShowStats(bytes = 3 * TB),
                disk = DiskStats(freeBytes = 4 * TB, totalBytes = 8 * TB),
            )

        val shares = stats.diskShares()!!
        assertEquals(0.25f, shares.movies, 0.0001f)
        assertEquals(0.25f, shares.shows, 0.0001f)
        assertEquals(0f, shares.other, 0.0001f)
        assertEquals(0.5f, shares.free, 0.0001f)
    }

    @Test
    fun `no bar without a disk size that can be right`() {
        assertNull(LibraryStats(disk = DiskStats(freeBytes = 1, totalBytes = 0)).diskShares())
        assertNull(LibraryStats(disk = DiskStats(freeBytes = 5, totalBytes = 4)).diskShares())
        assertNull(LibraryStats(disk = DiskStats(freeBytes = null, totalBytes = 4)).diskShares())
        assertNull(LibraryStats(disk = DiskStats(freeBytes = 1, totalBytes = null)).diskShares())
    }

    @Test
    fun `updated within the last minute and a half is just now`() {
        val now = Instant.parse("2026-11-28T22:01:00Z")

        assertEquals(StatsUpdated.JustNow, statsUpdated("2026-11-28T22:00:00Z", now, ZoneOffset.UTC, Locale.US))
        // A server clock a little ahead
        assertEquals(StatsUpdated.JustNow, statsUpdated("2026-11-28T22:01:30Z", now, ZoneOffset.UTC, Locale.US))
    }

    @Test
    fun `older readings say when, with the date if not today`() {
        val now = Instant.parse("2026-11-28T22:00:00Z")

        assertEquals(
            StatsUpdated.At("9:30 PM"),
            statsUpdated("2026-11-28T21:30:00Z", now, ZoneOffset.UTC, Locale.US),
        )
        assertEquals(
            StatsUpdated.At("Nov 27, 9:30 PM"),
            statsUpdated("2026-11-27T21:30:00Z", now, ZoneOffset.UTC, Locale.US),
        )
    }

    @Test
    fun `no time when the service didn't say or said something unreadable`() {
        assertNull(statsUpdated(null))
        assertNull(statsUpdated(""))
        assertNull(statsUpdated("yesterday"))
        assertNotNull(statsUpdated("2026-11-28T22:00:00.123Z"))
        assertTrue(statsUpdated("2026-11-28T22:00:00Z", Instant.parse("2026-11-28T23:00:00Z")) is StatsUpdated.At)
    }

    @Test
    fun `reads each location and where each title is`() {
        val stats =
            (
                parseQueueResponse<LibraryStats>(
                    200,
                    """
                    {
                      "disk": {"freeBytes": 3, "totalBytes": 30},
                      "locations": [
                        {"name": "Ourflix", "freeBytes": 1, "totalBytes": 20, "movieBytes": 5, "showBytes": 4, "low": false},
                        {"name": "Ourflix2", "freeBytes": 2, "totalBytes": 10, "movieBytes": null, "showBytes": 1, "low": true}
                      ],
                      "reserveBytes": 100000000000
                    }
                    """.trimIndent(),
                ) as QueueResult.Success
            ).value
        assertEquals(
            listOf(StorageLocation("Ourflix", 1, 20, 5, 4, false), StorageLocation("Ourflix2", 2, 10, null, 1, true)),
            stats.locations,
        )
        val sizes =
            (
                parseQueueResponse<LibrarySizes>(
                    200,
                    """{"items": [{"id": "00000000000000000000000000000001", "name": "A", "bytes": 1, "location": "Ourflix2"},
                       {"id": "00000000000000000000000000000002", "name": "B", "bytes": 1}]}""",
                ) as QueueResult.Success
            ).value
        assertEquals(listOf("Ourflix2", null), sizes.items.map { it.location })
    }

    @Test
    fun `an older service has no locations`() {
        val stats = (parseQueueResponse<LibraryStats>(200, """{"disk": {"freeBytes": 1, "totalBytes": 2}}""") as QueueResult.Success).value
        assertEquals(emptyList<StorageLocation>(), stats.locations)
    }

    @Test
    fun `a location's bar is of its own disk`() {
        val shares = StorageLocation("Ourflix2", freeBytes = 50, totalBytes = 100, movieBytes = 20, showBytes = 10).diskShares()
        assertNotNull(shares)
        assertEquals(0.2f, shares!!.movies, 0.0001f)
        assertEquals(0.1f, shares.shows, 0.0001f)
        assertEquals(0.2f, shares.other, 0.0001f)
        assertEquals(0.5f, shares.free, 0.0001f)
        assertNull(StorageLocation("USB").diskShares())
        assertNull(StorageLocation("USB", freeBytes = 5, totalBytes = 4).diskShares())
    }

    @Test
    fun `destinations are every other location with its free space`() {
        val locations = listOf(StorageLocation("Ourflix", freeBytes = 1), StorageLocation("Ourflix2", freeBytes = 2))
        assertEquals(
            listOf(MoveDestination("Ourflix2", 2), MoveDestination("USB", null)),
            moveDestinations("Ourflix", listOf("Ourflix", "Ourflix2", "USB", "Ourflix2", ""), locations),
        )
        assertEquals(2, moveDestinations(null, listOf("Ourflix", "Ourflix2"), locations).size)
    }

    @Test
    fun `a move is for the item before and after it`() {
        val before = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val after = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val move =
            LibraryMove(id = 1, itemId = "00000000000000000000000000000001", newItemId = "00000000000000000000000000000002", state = "done")
        assertTrue(move.isFor(before))
        assertTrue(move.isFor(after))
        assertTrue(!move.isFor(UUID.fromString("00000000-0000-0000-0000-000000000003")))
        assertTrue(!move.open)
        assertTrue(LibraryMove(state = "scanning").open)
    }

    @Test
    fun `ended moves are the ones open before and not now`() {
        val before = listOf(LibraryMove(id = 1, state = "moving"), LibraryMove(id = 2, state = "queued"), LibraryMove(id = 3, state = "done"))
        val after = listOf(LibraryMove(id = 1, state = "done"), LibraryMove(id = 2, state = "moving"), LibraryMove(id = 3, state = "done"),
            LibraryMove(id = 4, state = "failed"))
        assertEquals(listOf(1), endedMoves(before, after).map { it.id })
        assertEquals(emptyList<LibraryMove>(), endedMoves(emptyList(), after))
    }

    @Test
    fun `a queued move is a success`() {
        val result = parseMoveResponse(202, """{"move": {"id": 7, "state": "queued", "to": "Ourflix2"}}""")
        assertEquals(LibraryMove(id = 7, state = "queued", to = "Ourflix2"), (result as QueueResult.Success).value.move)
        val refused = parseMoveResponse(409, """{"error": "no_space"}""")
        assertEquals("no_space", (refused as QueueResult.Failure).error)
    }
}
