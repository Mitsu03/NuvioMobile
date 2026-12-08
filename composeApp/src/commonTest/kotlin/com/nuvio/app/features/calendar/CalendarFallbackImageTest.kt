package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoEpochDay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CalendarFallbackImageTest {
    private val today = isoEpochDay("2026-12-04")

    @Test
    fun rowTriesTheEpisodeStillThenBackdropThenPoster() {
        assertEquals(
            listOf("still", "backdrop", "poster"),
            calendarRowImageCandidates("still", "backdrop", "poster", useEpisodeThumbnails = true),
        )
    }

    @Test
    fun rowPrefersShowArtWhenEpisodeThumbnailsAreOff() {
        assertEquals(
            listOf("backdrop", "poster", "still"),
            calendarRowImageCandidates("still", "backdrop", "poster", useEpisodeThumbnails = false),
        )
    }

    @Test
    fun rowSkipsMissingBlankAndRepeatedUrls() {
        assertEquals(
            listOf("art"),
            calendarRowImageCandidates(" ", "art", "art", useEpisodeThumbnails = true),
        )
        assertTrue(calendarRowImageCandidates(null, null, "", useEpisodeThumbnails = true).isEmpty())
    }

    @Test
    fun dayTileFallsThroughToTheNextShowOfTheDay() {
        val day = buildCalendarDays(
            listOf(
                series("tt1", poster = "dead-poster", background = "dead-backdrop", released = "2026-12-04T10:00:00Z"),
                series("tt2", poster = "poster-2", background = "backdrop-2", released = "2026-12-04T12:00:00Z"),
                series("tt3", poster = null, background = "backdrop-3", released = "2026-12-04T14:00:00Z"),
            ),
            from = today,
            to = today,
        ).single()

        val cell = buildMonthGrid(CalendarMonth(2026, 12), 1, today, mapOf(today to day)).single { it.isToday }

        assertEquals(
            listOf("dead-poster", "dead-backdrop", "poster-2", "backdrop-2", "backdrop-3"),
            cell.artwork,
        )
        assertEquals(2, cell.overflow)
        assertEquals(
            listOf("dead-backdrop", "dead-poster", "backdrop-2", "poster-2", "backdrop-3"),
            cell.wideArtwork,
        )
    }

    @Test
    fun emptyDayTileHasNoCandidates() {
        val cell = buildMonthGrid(CalendarMonth(2026, 12), 1, today, emptyMap()).single { it.isToday }

        assertTrue(cell.artwork.isEmpty())
        assertTrue(cell.wideArtwork.isEmpty())
    }

    private fun series(id: String, poster: String?, background: String?, released: String) = CalendarSeries(
        contentId = id,
        contentType = "series",
        name = id,
        poster = poster,
        background = background,
        episodes = listOf(CalendarEpisode(videoId = "$id:1:1", season = 1, episode = 1, released = released)),
        fetchedAt = 0,
        nextRefreshAt = 0,
    )
}
