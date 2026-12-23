package app.plasmatv.tv.ui.details

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.SeasonSummary

/** Current viewing wins. Otherwise walk regular seasons in catalog order, skipping watched episodes. */
internal fun detailsEpisode(
    id: MediaId,
    seasons: List<SeasonSummary>,
    current: EpisodeRef?,
    isWatched: (EpisodeRef) -> Boolean,
): EpisodeRef? {
    if (id.type != MediaType.SERIES) return null
    if (current != null) return current
    val available = seasons.filter { it.episodeCount > 0 }.sortedBy { it.number }
    val regular = available.filter { it.number > 0 }.ifEmpty { available }
    return regular.asSequence()
        .flatMap { season -> (1..season.episodeCount).asSequence().map { EpisodeRef(id, season.number, it) } }
        .firstOrNull { !isWatched(it) }
}
