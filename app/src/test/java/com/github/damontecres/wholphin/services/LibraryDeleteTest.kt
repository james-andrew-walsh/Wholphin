package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryDeleteTest {
    @Test
    fun `Delete shows for movies, shows, seasons and episodes while the service answers`() {
        listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.EPISODE).forEach {
            assertTrue(it.name, canDeleteFromLibrary(it, serviceAvailable = true))
            assertFalse(it.name, canDeleteFromLibrary(it, serviceAvailable = false))
        }
    }

    @Test
    fun `Delete never shows for anything else`() {
        BaseItemKind.entries
            .filterNot { it in libraryDeleteTypes }
            .forEach { assertFalse(it.name, canDeleteFromLibrary(it, serviceAvailable = true)) }
        assertEquals(4, libraryDeleteTypes.size)
    }

    @Test
    fun `each error code of the contract has its own message`() {
        val expected =
            mapOf(
                "bad_request" to LibraryDeleteError.BAD_REQUEST,
                "unauthorized" to LibraryDeleteError.UNAUTHORIZED,
                "not_allowed" to LibraryDeleteError.NOT_ALLOWED,
                "not_found" to LibraryDeleteError.NOT_FOUND,
                "unsupported" to LibraryDeleteError.UNSUPPORTED,
                "mismatch" to LibraryDeleteError.MISMATCH,
                "busy" to LibraryDeleteError.BUSY,
                "partial" to LibraryDeleteError.PARTIAL,
                "not_configured" to LibraryDeleteError.NOT_CONFIGURED,
            )
        expected.forEach { (code, error) -> assertEquals(code, error, LibraryDeleteError.from(code)) }
        assertEquals(
            "every error has a message of its own",
            LibraryDeleteError.entries.size,
            LibraryDeleteError.entries
                .map { it.message }
                .toSet()
                .size,
        )
        assertEquals(R.string.library_delete_error_mismatch, LibraryDeleteError.MISMATCH.message)
        assertEquals(R.string.library_delete_error_busy, LibraryDeleteError.BUSY.message)
    }

    @Test
    fun `an unknown code or no answer at all`() {
        assertEquals(LibraryDeleteError.UNKNOWN, LibraryDeleteError.from("something_new"))
        assertEquals(LibraryDeleteError.UNKNOWN, LibraryDeleteError.from(""))
        assertEquals(LibraryDeleteError.NO_ANSWER, LibraryDeleteError.from(null))
    }

    @Test
    fun `an episode or season says which show it is from`() {
        val episode =
            BaseItem(
                BaseItemDto(
                    id = UUID.randomUUID(),
                    type = BaseItemKind.EPISODE,
                    name = "Pilot",
                    seriesName = "Made Up Show",
                    parentIndexNumber = 1,
                    indexNumber = 3,
                ),
            )
        val season =
            BaseItem(
                BaseItemDto(
                    id = UUID.randomUUID(),
                    type = BaseItemKind.SEASON,
                    name = "Season 2",
                    seriesName = "Made Up Show",
                ),
            )
        val movie = BaseItem(BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.MOVIE, name = "Made Up Movie"))
        val nameless = BaseItem(BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.EPISODE))

        assertEquals("Made Up Show S1 E3 - Pilot", episode.deleteTitle())
        assertEquals("Made Up Show Season 2", season.deleteTitle())
        assertEquals("Made Up Movie", movie.deleteTitle())
        assertEquals("", nameless.deleteTitle())
    }
}
