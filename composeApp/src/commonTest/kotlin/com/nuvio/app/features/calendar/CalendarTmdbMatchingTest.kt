package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoEpochDay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CalendarTmdbMatchingTest {
    private val seasonStart = isoEpochDay("2026-10-02")

    @Test
    fun absoluteNumberedTmdbSeasonMatchesByAirDate() {
        // Addon S3E1..E10 weekly; TMDB files them as S1E49..E58 on the same dates.
        val addon = weekly(season = 3, episodes = 1..10, from = seasonStart)
        val tmdb = tmdbWeekly(season = 1, episodes = 1..60, from = seasonStart - 48 * 7)

        val matches = matchCalendarEpisodesByAirDate(addon, tmdb)

        assertEquals(10, matches.size)
        assertEquals(1 to 58, matches.getValue(3 to 10).let { it.season to it.episode })
        assertEquals("still-1-58", matches.getValue(3 to 10).still)
    }

    @Test
    fun airDatesMayDifferByOneDayButNotTwo() {
        val addon = weekly(season = 4, episodes = 1..10, from = seasonStart)
        val oneDayLater = tmdbWeekly(season = 1, episodes = 51..60, from = seasonStart + 1, numberFrom = 51)
        val twoDaysLater = tmdbWeekly(season = 1, episodes = 51..60, from = seasonStart + 2, numberFrom = 51)

        assertEquals(1 to 60, matchCalendarEpisodesByAirDate(addon, oneDayLater).getValue(4 to 10).let { it.season to it.episode })
        assertTrue(matchCalendarEpisodesByAirDate(addon, twoDaysLater).isEmpty())
    }

    @Test
    fun aSingleDateCoincidenceIsNotEnough() {
        val addon = weekly(season = 1, episodes = 1..6, from = seasonStart)
        val tmdb = listOf(CalendarTmdbEpisode(2, 7, seasonStart + 14, "still"))

        assertTrue(matchCalendarEpisodesByAirDate(addon, tmdb).isEmpty())
    }

    @Test
    fun conflictingOffsetsMatchNothing() {
        val addon = weekly(season = 1, episodes = 1..4, from = seasonStart)
        val tmdb = listOf(
            CalendarTmdbEpisode(1, 11, seasonStart, null),
            CalendarTmdbEpisode(1, 12, seasonStart + 7, null),
            CalendarTmdbEpisode(1, 33, seasonStart + 14, null),
            CalendarTmdbEpisode(1, 34, seasonStart + 21, null),
        )

        assertTrue(matchCalendarEpisodesByAirDate(addon, tmdb).isEmpty())
    }

    @Test
    fun sameNumberRuleRejectsShiftedEpisodes() {
        val addon = weekly(season = 1, episodes = 1..10, from = seasonStart)
        val shifted = tmdbWeekly(season = 2, episodes = 11..20, from = seasonStart, numberFrom = 11)

        assertTrue(matchCalendarEpisodesByAirDate(addon, shifted, requireSameNumber = true).isEmpty())
        assertEquals(10, matchCalendarEpisodesByAirDate(addon, shifted).size)
    }

    @Test
    fun searchTriesTheFullNameThenEachSideOfTheColon() {
        assertEquals(
            listOf("Steel Ball Run: JoJo's Bizarre Adventure", "Steel Ball Run", "JoJo's Bizarre Adventure"),
            calendarTmdbSearchQueries("  Steel Ball Run:  JoJo's Bizarre Adventure "),
        )
        assertEquals(listOf("Tokyo Revengers"), calendarTmdbSearchQueries("Tokyo Revengers"))
    }

    @Test
    fun coveringSeasonsStartAtTheLastSeasonThatBeganBeforeTheRange() {
        val seasons = listOf(
            CalendarTmdbSeason(0, isoEpochDay("2017-09-20")),
            CalendarTmdbSeason(5, isoEpochDay("2022-01-08")),
            CalendarTmdbSeason(6, isoEpochDay("2026-03-19")),
        )

        assertEquals(listOf(6), calendarTmdbSeasonsCovering(seasons, isoEpochDay("2026-03-19"), isoEpochDay("2026-12-04")))
        assertEquals(listOf(5, 6), calendarTmdbSeasonsCovering(seasons, isoEpochDay("2023-01-01"), isoEpochDay("2026-04-01")))
    }

    @Test
    fun onlySeasonsTmdbCannotHoldAreMissing() {
        val seasons = listOf(CalendarTmdbSeason(1, seasonStart, episodeCount = 60), CalendarTmdbSeason(2, seasonStart, episodeCount = 12))
        val addon = listOf(
            CalendarAddonEpisode(1, 10, seasonStart),
            CalendarAddonEpisode(2, 13, seasonStart),
            CalendarAddonEpisode(3, 1, seasonStart),
        )

        assertEquals(setOf(2, 3), calendarSeasonsMissingFromTmdb(addon, seasons))
    }

    @Test
    fun nameSearchAcceptsTheShowWhoseEpisodesLineUp() = runTest {
        val source = FakeSource(
            hits = mapOf(
                "JoJo's Bizarre Adventure" to listOf(hit(45790, "2012-10-06"), hit(60862, "1993-11-19")),
            ),
            seasons = mapOf(
                45790 to listOf(CalendarTmdbSeason(5, isoEpochDay("2022-01-08")), CalendarTmdbSeason(6, isoEpochDay("2026-03-19"))),
                60862 to listOf(CalendarTmdbSeason(1, isoEpochDay("1993-11-19"))),
            ),
            episodes = mapOf(
                (45790 to 6) to tmdbWeekly(season = 6, episodes = 1..24, from = isoEpochDay("2026-03-19")),
                (45790 to 5) to tmdbWeekly(season = 5, episodes = 1..38, from = isoEpochDay("2022-01-08")),
                (60862 to 1) to tmdbWeekly(season = 1, episodes = 1..13, from = isoEpochDay("1993-11-19")),
            ),
        )
        val addon = weekly(season = 1, episodes = 1..12, from = isoEpochDay("2026-03-19"))

        val lookup = source.findShowByName("Steel Ball Run: JoJo's Bizarre Adventure", addon)

        val found = assertIs<CalendarTmdbNameLookup.Found>(lookup).match
        assertEquals(45790, found.tmdbId)
        assertEquals("still-6-12", found.episodes.getValue(1 to 12).still)
    }

    @Test
    fun twoShowsThatBothLineUpAreAmbiguous() = runTest {
        val start = isoEpochDay("2026-03-19")
        val source = FakeSource(
            hits = mapOf("Twin" to listOf(hit(1, "2020-01-01"), hit(2, "2021-01-01"))),
            seasons = mapOf(1 to listOf(CalendarTmdbSeason(1, start)), 2 to listOf(CalendarTmdbSeason(1, start))),
            episodes = mapOf(
                (1 to 1) to tmdbWeekly(season = 1, episodes = 1..12, from = start),
                (2 to 1) to tmdbWeekly(season = 1, episodes = 1..12, from = start),
            ),
        )

        assertEquals(CalendarTmdbNameLookup.NotFound, source.findShowByName("Twin", weekly(1, 1..12, start)))
    }

    @Test
    fun nameSearchWithoutMatchingDatesFindsNothing() = runTest {
        val source = FakeSource(
            hits = mapOf("Other Show" to listOf(hit(7, "2019-01-01"))),
            seasons = mapOf(7 to listOf(CalendarTmdbSeason(1, isoEpochDay("2019-01-01")))),
            episodes = mapOf((7 to 1) to tmdbWeekly(season = 1, episodes = 1..12, from = isoEpochDay("2019-01-01"))),
        )

        assertEquals(CalendarTmdbNameLookup.NotFound, source.findShowByName("Other Show", weekly(1, 1..12, seasonStart)))
    }

    @Test
    fun aShowThatStartedAfterTheEpisodesIsNotACandidate() = runTest {
        val source = FakeSource(
            hits = mapOf("Remake" to listOf(hit(9, "2027-01-01"))),
            seasons = emptyMap(),
            episodes = emptyMap(),
        )

        assertEquals(CalendarTmdbNameLookup.NotFound, source.findShowByName("Remake", weekly(1, 1..4, seasonStart)))
    }

    @Test
    fun aFailedRequestIsNotANegativeAnswer() = runTest {
        val source = FakeSource(hits = emptyMap(), seasons = emptyMap(), episodes = emptyMap(), failSearch = true)

        assertEquals(CalendarTmdbNameLookup.Failed, source.findShowByName("Anything", weekly(1, 1..4, seasonStart)))
    }

    private fun weekly(season: Int, episodes: IntRange, from: Long) =
        episodes.mapIndexed { index, episode -> CalendarAddonEpisode(season, episode, from + index * 7L) }

    private fun tmdbWeekly(season: Int, episodes: IntRange, from: Long, numberFrom: Int = episodes.first) =
        episodes.mapIndexed { index, _ ->
            val number = numberFrom + index
            CalendarTmdbEpisode(season, number, from + index * 7L, "still-$season-$number")
        }

    private fun hit(id: Int, firstAirDate: String) = CalendarTmdbShowHit(id, isoEpochDay(firstAirDate))

    private class FakeSource(
        private val hits: Map<String, List<CalendarTmdbShowHit>>,
        private val seasons: Map<Int, List<CalendarTmdbSeason>>,
        private val episodes: Map<Pair<Int, Int>, List<CalendarTmdbEpisode>>,
        private val failSearch: Boolean = false,
    ) : CalendarTmdbSource {
        override suspend fun search(query: String): List<CalendarTmdbShowHit>? =
            if (failSearch) null else hits[query].orEmpty()

        override suspend fun seasons(tmdbId: Int): List<CalendarTmdbSeason>? = seasons[tmdbId]

        override suspend fun episodes(tmdbId: Int, season: Int): List<CalendarTmdbEpisode>? =
            episodes[tmdbId to season].orEmpty()
    }
}
