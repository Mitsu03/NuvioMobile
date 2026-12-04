package com.nuvio.app.features.calendar

import co.touchlab.kermit.Logger
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.buildTmdbUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val ARTWORK_TIMEOUT_MS = 10_000L
private const val MAX_CACHE_ENTRIES = 300
private const val TMDB_IMAGE_HOST = "image.tmdb.org"

/**
 * Calendar-only TMDB artwork for episodes the regular enrichment could not reach: shows TMDB has no IMDb
 * link for (found here by name, then proven by air dates and episode numbers) and shows whose TMDB season
 * layout differs from the addon's (found by air date). Only aired episodes in the calendar window without a
 * TMDB still trigger a lookup, and every TMDB response is cached for the session.
 */
internal object CalendarTmdbArtwork {
    private val log = Logger.withTag("CalendarTmdb")
    private val json = Json { ignoreUnknownKeys = true }
    private val cacheMutex = Mutex()
    private val responses = LinkedHashMap<String, Any>()
    private val nameMatches = LinkedHashMap<String, NameMatch?>()

    private data class NameMatch(
        val tmdbId: Int,
        val poster: String?,
        val backdrop: String?,
        val episodes: Map<Pair<Int, Int>, CalendarTmdbEpisode>,
    )

    suspend fun improve(meta: MetaDetails, schedule: EpisodeSchedule, nowMs: Long): EpisodeSchedule {
        TmdbSettingsRepository.ensureLoaded()
        if (!TmdbSettingsRepository.snapshot().enabled) return schedule
        val needing = trimCalendarEpisodes(schedule.episodes, nowMs).filter { episode ->
            !episode.thumbnail.isTmdbImage() && (parseEpisodeReleaseEpochMs(episode.released) ?: Long.MAX_VALUE) <= nowMs
        }
        if (needing.isEmpty()) return schedule
        val seasons = needing.mapTo(HashSet()) { it.season }
        val addon = schedule.episodes.mapNotNull { episode ->
            if (episode.season !in seasons) return@mapNotNull null
            val day = isoDayOrNull(episode.released) ?: return@mapNotNull null
            CalendarAddonEpisode(episode.season, episode.episode, day)
        }
        if (addon.isEmpty()) return schedule
        return try {
            withTimeoutOrNull(ARTWORK_TIMEOUT_MS) { resolve(meta, schedule, addon) } ?: schedule
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "Calendar TMDB artwork failed for ${meta.id}: ${error.message}" }
            schedule
        }
    }

    private suspend fun resolve(
        meta: MetaDetails,
        schedule: EpisodeSchedule,
        addon: List<CalendarAddonEpisode>,
    ): EpisodeSchedule {
        val tmdbId = TmdbService.ensureTmdbId(meta.id, "tv", fallbackImdbId = meta.imdbId)?.toIntOrNull()
        if (tmdbId != null) {
            val details = details(tmdbId) ?: return schedule
            val missing = calendarSeasonsMissingFromTmdb(addon, details.calendarSeasons())
            if (missing.isEmpty()) return schedule
            val matches = source.matchShowEpisodes(
                tmdbId = tmdbId,
                seasons = details.calendarSeasons(),
                addon = addon.filter { it.season in missing },
                requireSameNumber = false,
            ) ?: return schedule
            return schedule.withStills(matches)
        }
        val match = matchByName(schedule.name ?: meta.name, addon) ?: return schedule
        log.d { "Matched '${meta.name}' to TMDB tv/${match.tmdbId} by name and air dates" }
        return schedule.withStills(match.episodes).copy(
            poster = match.poster ?: schedule.poster,
            background = match.backdrop ?: schedule.background,
        )
    }

    private suspend fun matchByName(name: String, addon: List<CalendarAddonEpisode>): NameMatch? {
        val key = "${name.lowercase()}|${addon.minOf { it.releaseDay }}|${addon.size}"
        cacheMutex.withLock { if (nameMatches.containsKey(key)) return nameMatches[key] }
        val show = when (val lookup = source.findShowByName(name, addon)) {
            CalendarTmdbNameLookup.Failed -> return null
            CalendarTmdbNameLookup.NotFound -> null
            is CalendarTmdbNameLookup.Found -> lookup.match
        }
        val match = show?.let {
            val details = details(show.tmdbId) ?: return null
            val seasonNumber = show.episodes.values.groupingBy { it.season }.eachCount().maxBy { it.value }.key
            NameMatch(
                tmdbId = show.tmdbId,
                poster = details.seasons.firstOrNull { it.seasonNumber == seasonNumber }?.posterPath.tmdbImage("w500")
                    ?: details.posterPath.tmdbImage("w500"),
                backdrop = details.backdropPath.tmdbImage("w780"),
                episodes = show.episodes,
            )
        }
        cacheMutex.withLock { nameMatches.putBounded(key, match) }
        return match
    }

    private val source = object : CalendarTmdbSource {
        override suspend fun search(query: String): List<CalendarTmdbShowHit>? =
            this@CalendarTmdbArtwork.search(query)?.map { CalendarTmdbShowHit(it.id, isoDayOrNull(it.firstAirDate)) }

        override suspend fun seasons(tmdbId: Int): List<CalendarTmdbSeason>? = details(tmdbId)?.calendarSeasons()

        override suspend fun episodes(tmdbId: Int, season: Int): List<CalendarTmdbEpisode>? =
            season(tmdbId, season)?.episodes?.map { episode ->
                CalendarTmdbEpisode(
                    season = episode.seasonNumber ?: season,
                    episode = episode.episodeNumber,
                    airDay = isoDayOrNull(episode.airDate),
                    still = episode.stillPath.tmdbImage("w500"),
                )
            }
    }

    private suspend fun search(query: String): List<TmdbSearchResult>? =
        cached("search:${query.lowercase()}") {
            get<TmdbSearchResponse>("search/tv", mapOf("query" to query.encodedQuery()))?.results
        }

    private suspend fun details(tmdbId: Int): TmdbCalendarTvDetails? =
        cached("tv:$tmdbId") { get<TmdbCalendarTvDetails>("tv/$tmdbId") }

    private suspend fun season(tmdbId: Int, season: Int): TmdbCalendarSeason? =
        cached("tv:$tmdbId:$season") { get<TmdbCalendarSeason>("tv/$tmdbId/season/$season") }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> cached(key: String, load: suspend () -> T?): T? {
        cacheMutex.withLock { (responses[key] as? T)?.let { return it } }
        val value = load() ?: return null
        cacheMutex.withLock { responses.putBounded(key, value) }
        return value
    }

    private suspend inline fun <reified T> get(endpoint: String, query: Map<String, String> = emptyMap()): T? {
        val apiKey = TmdbSettingsRepository.effectiveApiKey().takeIf(String::isNotBlank) ?: return null
        return try {
            json.decodeFromString<T>(httpGetText(buildTmdbUrl(endpoint = endpoint, apiKey = apiKey, query = query)))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "TMDB request failed for $endpoint: ${error.message}" }
            null
        }
    }

    private fun <K, V> LinkedHashMap<K, V>.putBounded(key: K, value: V) {
        if (size >= MAX_CACHE_ENTRIES) keys.firstOrNull()?.let(::remove)
        put(key, value)
    }
}

private fun EpisodeSchedule.withStills(matches: Map<Pair<Int, Int>, CalendarTmdbEpisode>): EpisodeSchedule {
    if (matches.isEmpty()) return this
    return copy(
        episodes = episodes.map { episode ->
            val still = matches[episode.season to episode.episode]?.still
            if (still != null && !episode.thumbnail.isTmdbImage()) episode.copy(thumbnail = still) else episode
        },
    )
}

private fun TmdbCalendarTvDetails.calendarSeasons(): List<CalendarTmdbSeason> =
    seasons.map { CalendarTmdbSeason(it.seasonNumber, isoDayOrNull(it.airDate), it.episodeCount ?: 0) }

private fun String?.isTmdbImage(): Boolean = this?.contains(TMDB_IMAGE_HOST) == true

private fun String?.tmdbImage(size: String): String? =
    this?.trim()?.takeIf { it.startsWith("/") }?.let { "https://$TMDB_IMAGE_HOST/t/p/$size$it" }

private fun String.encodedQuery(): String = buildString {
    for (byte in this@encodedQuery.encodeToByteArray()) {
        val char = byte.toInt().toChar()
        if (char.isLetterOrDigit() && byte >= 0 || char in "-._~") {
            append(char)
        } else {
            append('%')
            append(((byte.toInt() shr 4) and 0xF).toString(16).uppercase())
            append((byte.toInt() and 0xF).toString(16).uppercase())
        }
    }
}

@Serializable
private data class TmdbSearchResponse(val results: List<TmdbSearchResult> = emptyList())

@Serializable
private data class TmdbSearchResult(
    val id: Int,
    val name: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
)

@Serializable
private data class TmdbCalendarTvDetails(
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val seasons: List<TmdbCalendarSeasonSummary> = emptyList(),
)

@Serializable
private data class TmdbCalendarSeasonSummary(
    @SerialName("season_number") val seasonNumber: Int,
    @SerialName("air_date") val airDate: String? = null,
    @SerialName("episode_count") val episodeCount: Int? = null,
    @SerialName("poster_path") val posterPath: String? = null,
)

@Serializable
private data class TmdbCalendarSeason(val episodes: List<TmdbCalendarEpisode> = emptyList())

@Serializable
private data class TmdbCalendarEpisode(
    @SerialName("season_number") val seasonNumber: Int? = null,
    @SerialName("episode_number") val episodeNumber: Int,
    @SerialName("air_date") val airDate: String? = null,
    @SerialName("still_path") val stillPath: String? = null,
)
