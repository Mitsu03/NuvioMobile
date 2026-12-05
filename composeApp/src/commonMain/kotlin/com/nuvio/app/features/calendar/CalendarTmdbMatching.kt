package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoEpochDay
import kotlin.math.abs

/** Air dates differ by up to a day between addons (UTC) and TMDB (broadcast country's local date). */
internal const val CALENDAR_TMDB_AIR_DAY_TOLERANCE = 1L
private const val MIN_AGREEING_MATCHES = 2
private const val MAX_SEASONS_PER_RANGE = 3

internal data class CalendarAddonEpisode(val season: Int, val episode: Int, val releaseDay: Long)

internal data class CalendarTmdbEpisode(val season: Int, val episode: Int, val airDay: Long?, val still: String?)

internal data class CalendarTmdbSeason(val number: Int, val airDay: Long?, val episodeCount: Int = 0)

/**
 * Pairs addon episodes with TMDB episodes by air date, for shows whose TMDB season layout differs from the
 * addon's (long anime filed as one TMDB season) or whose TMDB link is unknown.
 *
 * A date alone is weak evidence, so matches are accepted per addon season only when they agree: every
 * accepted pair shares one TMDB season and one episode-number offset, at least two pairs back that offset
 * (one when the addon season has a single dated episode), and no other offset is as common. With
 * [requireSameNumber] the offset must be zero, which is the check used when the show itself was found by
 * name. When in doubt nothing is matched: a missing still falls back, a wrong one is worse.
 */
internal fun matchCalendarEpisodesByAirDate(
    addon: List<CalendarAddonEpisode>,
    tmdb: List<CalendarTmdbEpisode>,
    requireSameNumber: Boolean = false,
): Map<Pair<Int, Int>, CalendarTmdbEpisode> {
    val dated = tmdb.filter { it.season > 0 && it.airDay != null }
    val matches = LinkedHashMap<Pair<Int, Int>, CalendarTmdbEpisode>()
    for ((_, seasonEpisodes) in addon.distinctBy { it.season to it.episode }.groupBy { it.season }) {
        val candidates = seasonEpisodes.associateWith { episode ->
            dated.filter { candidate ->
                abs(candidate.airDay!! - episode.releaseDay) <= CALENDAR_TMDB_AIR_DAY_TOLERANCE &&
                    (!requireSameNumber || candidate.episode == episode.episode)
            }
        }
        val votes = candidates.entries
            .filter { it.value.size == 1 }
            .groupingBy { (episode, found) -> found.single().season to found.single().episode - episode.episode }
            .eachCount()
        if (votes.isEmpty()) continue
        val ranked = votes.entries.sortedByDescending { it.value }
        val best = ranked.first()
        if (ranked.getOrNull(1)?.value == best.value) continue
        if (best.value < minOf(MIN_AGREEING_MATCHES, seasonEpisodes.size)) continue
        if (best.value * 3 < votes.values.sum() * 2) continue
        val (tmdbSeason, offset) = best.key
        for ((episode, found) in candidates) {
            val chosen = found.firstOrNull { it.season == tmdbSeason && it.episode == episode.episode + offset }
                ?: continue
            matches[episode.season to episode.episode] = chosen
        }
    }
    return matches
}

/**
 * TMDB seasons whose airing can overlap [firstDay]..[lastDay]: the last season that started on or before
 * the range plus any that start inside it. Specials (season 0) never count.
 */
internal fun calendarTmdbSeasonsCovering(
    seasons: List<CalendarTmdbSeason>,
    firstDay: Long,
    lastDay: Long,
): List<Int> {
    val ordered = seasons.filter { it.number > 0 && it.airDay != null }.sortedBy { it.airDay }
    val to = lastDay + CALENDAR_TMDB_AIR_DAY_TOLERANCE
    val startIndex = ordered.indexOfLast { it.airDay!! <= firstDay + CALENDAR_TMDB_AIR_DAY_TOLERANCE }.coerceAtLeast(0)
    return ordered.drop(startIndex)
        .filter { it.airDay!! <= to }
        .take(MAX_SEASONS_PER_RANGE)
        .map { it.number }
}

/**
 * Addon seasons the regular (season, episode) TMDB lookup cannot have matched: TMDB has no season with that
 * number, or it is too short to hold the episode. Everything else was already enriched the normal way.
 */
internal fun calendarSeasonsMissingFromTmdb(
    addon: List<CalendarAddonEpisode>,
    seasons: List<CalendarTmdbSeason>,
): Set<Int> {
    val counts = seasons.filter { it.number > 0 }.associate { it.number to it.episodeCount }
    return addon.filter { episode ->
        val count = counts[episode.season]
        count == null || episode.episode > count
    }.mapTo(LinkedHashSet()) { it.season }
}

/** Search terms for a show TMDB has no link for: the full name, then each side of a "Subtitle: Franchise" split. */
internal fun calendarTmdbSearchQueries(name: String): List<String> {
    val full = name.normalizedShowName()
    val parts = full.split(':').map { it.normalizedShowName() }
    val queries = buildList {
        add(full)
        if (parts.size == 2) addAll(parts)
    }
    return queries.filter { it.length >= 3 }.distinctBy { it.lowercase() }
}

internal fun isoDayOrNull(value: String?): Long? {
    val text = value?.trim() ?: return null
    if (text.length < 10 || text[4] != '-' || text[7] != '-') return null
    if (!text.substring(0, 4).all(Char::isDigit) || !text.substring(5, 7).all(Char::isDigit) ||
        !text.substring(8, 10).all(Char::isDigit)
    ) {
        return null
    }
    return isoEpochDay(text)
}

private fun String.normalizedShowName(): String =
    replace(Regex("\\s+"), " ").trim().trim('-', '–', '—').trim()

internal data class CalendarTmdbShowHit(val id: Int, val firstAirDay: Long?)

internal data class CalendarTmdbShowMatch(val tmdbId: Int, val episodes: Map<Pair<Int, Int>, CalendarTmdbEpisode>)

internal sealed interface CalendarTmdbNameLookup {
    data class Found(val match: CalendarTmdbShowMatch) : CalendarTmdbNameLookup
    data object NotFound : CalendarTmdbNameLookup
    data object Failed : CalendarTmdbNameLookup
}

/** TMDB reads the calendar matching needs; null means the request failed (as opposed to an empty answer). */
internal interface CalendarTmdbSource {
    suspend fun search(query: String): List<CalendarTmdbShowHit>?
    suspend fun seasons(tmdbId: Int): List<CalendarTmdbSeason>?
    suspend fun episodes(tmdbId: Int, season: Int): List<CalendarTmdbEpisode>?
}

private const val MAX_NAME_CANDIDATES = 4

/** Episodes of a known TMDB show matched by air date, reading only the seasons that can overlap them. */
internal suspend fun CalendarTmdbSource.matchShowEpisodes(
    tmdbId: Int,
    seasons: List<CalendarTmdbSeason>,
    addon: List<CalendarAddonEpisode>,
    requireSameNumber: Boolean,
): Map<Pair<Int, Int>, CalendarTmdbEpisode>? {
    val numbers = addon.groupBy { it.season }.values.flatMap { episodes ->
        calendarTmdbSeasonsCovering(seasons, episodes.minOf { it.releaseDay }, episodes.maxOf { it.releaseDay })
    }.distinct()
    val tmdbEpisodes = numbers.flatMap { season -> episodes(tmdbId, season) ?: return null }
    return matchCalendarEpisodesByAirDate(addon, tmdbEpisodes, requireSameNumber)
}

/**
 * Finds a show TMDB has no IMDb link for. A search hit counts only when its own episodes carry the same
 * numbers on the same air dates as the addon's; if more than one hit qualifies the answer is ambiguous and
 * nothing is matched. [CalendarTmdbNameLookup.Failed] means a request failed and the answer is unknown.
 */
internal suspend fun CalendarTmdbSource.findShowByName(
    name: String,
    addon: List<CalendarAddonEpisode>,
): CalendarTmdbNameLookup {
    if (addon.isEmpty()) return CalendarTmdbNameLookup.NotFound
    val firstDay = addon.minOf { it.releaseDay }
    val candidates = LinkedHashSet<Int>()
    for (query in calendarTmdbSearchQueries(name)) {
        val hits = search(query) ?: return CalendarTmdbNameLookup.Failed
        hits.filter { hit -> hit.firstAirDay != null && hit.firstAirDay <= firstDay + CALENDAR_TMDB_AIR_DAY_TOLERANCE }
            .forEach { candidates += it.id }
        if (candidates.size >= MAX_NAME_CANDIDATES) break
    }
    val accepted = candidates.take(MAX_NAME_CANDIDATES).mapNotNull { id ->
        val seasons = seasons(id) ?: return CalendarTmdbNameLookup.Failed
        val episodes = matchShowEpisodes(id, seasons, addon, requireSameNumber = true)
            ?: return CalendarTmdbNameLookup.Failed
        episodes.takeIf { it.isNotEmpty() }?.let { CalendarTmdbShowMatch(id, it) }
    }
    return accepted.singleOrNull()?.let(CalendarTmdbNameLookup::Found) ?: CalendarTmdbNameLookup.NotFound
}
