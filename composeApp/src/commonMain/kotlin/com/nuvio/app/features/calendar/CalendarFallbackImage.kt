package com.nuvio.app.features.calendar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage

/**
 * Shows the first candidate that actually loads. Addons list artwork URLs that can 404 (Cinemeta's
 * metahub stills for recent episodes), and a present URL is not a working one, so each load error
 * moves on to the next candidate instead of leaving an empty tile.
 */
@Composable
internal fun CalendarFallbackImage(
    candidates: List<String>,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    imageModifier: (model: String) -> Modifier = { Modifier },
    overlay: @Composable () -> Unit = {},
) {
    var index by remember(candidates) { mutableIntStateOf(0) }
    var loaded by remember(candidates) { mutableStateOf<String?>(null) }
    val model = candidates.getOrNull(index) ?: return
    Box(modifier = modifier) {
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = contentScale,
            onSuccess = { loaded = model },
            onError = { if (candidates.getOrNull(index) == model) index += 1 },
            modifier = Modifier
                .fillMaxSize()
                .then(imageModifier(model)),
        )
        if (loaded == model) overlay()
    }
}

internal fun calendarRowImageCandidates(
    thumbnail: String?,
    background: String?,
    poster: String?,
    useEpisodeThumbnails: Boolean,
): List<String> {
    val ordered = if (useEpisodeThumbnails) {
        listOf(thumbnail, background, poster)
    } else {
        listOf(background, poster, thumbnail)
    }
    return ordered.cleanedCandidates()
}

internal fun calendarTileImageCandidates(shows: List<CalendarEntry>, wide: Boolean = false): List<String> =
    shows.flatMap { if (wide) listOf(it.background, it.poster) else listOf(it.poster, it.background) }.cleanedCandidates()

private fun List<String?>.cleanedCandidates(): List<String> =
    mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.distinct()
