package com.nuvio.app.features.calendar

private val IMDB_ID = Regex("tt[0-9]+")

/**
 * The IMDb id a non-IMDb row's meta names (Kitsu metas carry the show's `imdb_id`), or null when the row is
 * already an IMDb id or the meta names none.
 */
internal fun calendarImdbAlias(contentId: String, imdbId: String?): String? {
    if (IMDB_ID.matches(contentId)) return null
    return imdbId?.trim()?.takeIf { IMDB_ID.matches(it) }
}

/**
 * Hides rows that duplicate another tracked row. A show followed under both its IMDb id and a Kitsu id (from an
 * anime catalog) is fetched twice, and the Kitsu copy numbers seasons its own way and gives every unannounced
 * episode one placeholder date, so the calendar listed the show twice, plus episodes that do not exist. A
 * non-IMDb row is dropped when the IMDb row its meta names is tracked and has episodes; if that row is missing
 * or empty, the non-IMDb row stays.
 */
internal fun List<CalendarSeries>.withoutImdbDuplicates(imdbAliases: Map<String, String>): List<CalendarSeries> {
    if (imdbAliases.isEmpty()) return this
    val imdbRowsWithEpisodes = asSequence()
        .filter { IMDB_ID.matches(it.contentId) && it.episodes.isNotEmpty() }
        .mapTo(HashSet()) { it.contentId }
    if (imdbRowsWithEpisodes.isEmpty()) return this
    return filterNot { series ->
        calendarImdbAlias(series.contentId, imdbAliases[series.contentId]) in imdbRowsWithEpisodes
    }
}
