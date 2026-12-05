package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoEpochDay
import com.nuvio.app.core.time.parseZonedIsoDateTimeToEpochMs
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalendarDuplicatesTest {
    private val now = parseZonedIsoDateTimeToEpochMs("2026-12-04T23:00:00Z")!!

    // Shapes from a real snapshot: Cinemeta's Black Clover files the new episodes as S2, the Kitsu copy as S1.
    private val blackCloverImdb = series("tt7441658", "Black Clover", (10..13).map { ep(2, it, weekly("2026-12-05", it - 10)) })
    private val blackCloverKitsu = series(
        "kitsu:50024",
        "Black Clover",
        (10..13).map { ep(1, it, weekly("2026-12-05", it - 10)) } + (14..26).map { ep(1, it, "2026-12-26T10:00:00.000Z") },
    )

    // Kitsu gives every unannounced Overgeared episode the date of the last known one.
    private val overgearedImdb = series("tt43691353", "Overgeared", (10..12).map { ep(1, it, weekly("2026-11-29", it - 10)) })
    private val overgearedKitsu = series(
        "kitsu:50743",
        "Overgeared",
        (10..11).map { ep(1, it, weekly("2026-12-04", it - 10)) } + (12..22).map { ep(1, it, "2026-12-18T14:30:00.000Z") },
    )

    private val aliases = mapOf("kitsu:50024" to "tt7441658", "kitsu:50743" to "tt43691353")

    @Test
    fun kitsuRowsAreHiddenWhenTheirImdbRowIsTracked() {
        val shown = listOf(blackCloverImdb, blackCloverKitsu, overgearedImdb, overgearedKitsu).withoutImdbDuplicates(aliases)

        assertEquals(listOf("tt7441658", "tt43691353"), shown.map { it.contentId })
    }

    @Test
    fun theDuplicateAndThePlaceholderEpisodesLeaveTheCalendar() {
        val all = listOf(blackCloverImdb, blackCloverKitsu, overgearedImdb, overgearedKitsu)
        val before = buildCalendarDays(all, isoEpochDay("2026-12-01"), isoEpochDay("2026-12-31"))
        val after = buildCalendarDays(all.withoutImdbDuplicates(aliases), isoEpochDay("2026-12-01"), isoEpochDay("2026-12-31"))

        assertEquals(2, before.on("2026-12-19").count { it.name == "Black Clover" })
        assertEquals(listOf(2 to 12), after.on("2026-12-19").map { it.episode.season to it.episode.episode })
        assertTrue(before.on("2026-12-18").any { it.episode.episode == 22 })
        assertTrue(after.flatMap { it.entries }.none { it.name == "Overgeared" && it.episode.episode > 12 })
    }

    @Test
    fun aKitsuRowStaysWhenItsImdbRowIsMissingOrEmpty() {
        val emptyImdb = overgearedImdb.copy(episodes = emptyList())

        assertEquals(listOf(overgearedKitsu), listOf(overgearedKitsu).withoutImdbDuplicates(aliases))
        assertEquals(listOf(emptyImdb, overgearedKitsu), listOf(emptyImdb, overgearedKitsu).withoutImdbDuplicates(aliases))
        assertEquals(listOf(blackCloverImdb, blackCloverKitsu), listOf(blackCloverImdb, blackCloverKitsu).withoutImdbDuplicates(emptyMap()))
    }

    @Test
    fun onlyNonImdbRowsGetAnAlias() {
        assertEquals("tt43691353", calendarImdbAlias("kitsu:50743", " tt43691353 "))
        assertNull(calendarImdbAlias("tt43691353", "tt43691353"))
        assertNull(calendarImdbAlias("tt1", "tt2"))
        assertNull(calendarImdbAlias("kitsu:1", null))
        assertNull(calendarImdbAlias("kitsu:1", "kitsu:2"))
    }

    @Test
    fun aliasesAreRecordedOnFetchAndPrunedWithTheirRow() {
        val kitsu = CalendarTarget("kitsu:50743", "series", "Overgeared", null, null, null)
        val imdb = CalendarTarget("tt43691353", "series", "Overgeared", null, null, null)
        fun schedule(imdbId: String?) = EpisodeSchedule("Overgeared", null, null, null, overgearedImdb.episodes, imdbId)

        val fetched = CalendarSnapshot().withResults(
            listOf(kitsu to EpisodeScheduleResult.Found(schedule("tt43691353")), imdb to EpisodeScheduleResult.Found(schedule("tt43691353"))),
            now,
        )
        assertEquals(mapOf("kitsu:50743" to "tt43691353"), fetched.imdbAliases)

        val refetched = fetched.withResults(listOf(kitsu to EpisodeScheduleResult.Found(schedule(null))), now)
        assertTrue(refetched.imdbAliases.isEmpty())

        val stale = fetched.copy(series = fetched.series.map { it.copy(fetchedAt = now - CALENDAR_STALE_MS - 1) })
        assertTrue(stale.pruned(setOf("tt43691353"), now).imdbAliases.isEmpty())
    }

    @Test
    fun aliasesStayLocalAndOldSnapshotsStillLoad() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val old = json.decodeFromString(CalendarSnapshot.serializer(), """{"series":[],"pending":["tt1"]}""")

        assertTrue(old.imdbAliases.isEmpty())
        assertFalse(encodeCalendarPush(listOf(overgearedKitsu)).toString().contains("tt43691353"))
    }

    private fun List<CalendarDay>.on(day: String) = firstOrNull { it.epochDay == isoEpochDay(day) }?.entries.orEmpty()

    private fun weekly(first: String, weeks: Int): String {
        val time = when (first) {
            "2026-12-05" -> "T10:00:00.000Z"
            else -> "T14:30:00.000Z"
        }
        return com.nuvio.app.core.time.isoDateFromEpochDay(isoEpochDay(first) + weeks * 7L) + time
    }

    private fun ep(season: Int, episode: Int, released: String) =
        CalendarEpisode("v:$season:$episode", season, episode, released = released)

    private fun series(id: String, name: String, episodes: List<CalendarEpisode>) =
        CalendarSeries(id, "series", name, episodes = episodes, fetchedAt = now, nextRefreshAt = now)
}
