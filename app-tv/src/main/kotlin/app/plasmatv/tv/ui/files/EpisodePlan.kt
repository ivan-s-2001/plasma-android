package app.plasmatv.tv.ui.files

import app.plasmatv.tv.R
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.ManualEpisodeFile
import app.plasmatv.tv.data.history.ProgressPolicy
import app.plasmatv.tv.data.history.SourceKey

/** One video file of a series torrent with its confirmed and suggested episode. */
data class EpisodeRow(
    val file: TorrentFile,
    val source: SourceKey,
    val confirmed: EpisodeRef?,
    /** From the file path; null when no number is recognizable. */
    val suggested: EpisodeRef?,
    /** Another file resolves to the same episode. Require manual selection. */
    val conflicting: Boolean,
    val tag: EpisodeTag? = null,
    val bonus: Boolean = false,
    val combined: CombinedEpisodes? = null,
    val manual: List<EpisodeRef> = emptyList(),
    val suggestions: List<EpisodeRef> = emptyList(),
    val reason: Int? = null,
    val displaced: Boolean = false,
) {
    val effective: EpisodeRef? get() = manual.firstOrNull() ?: confirmed ?: suggested
    val episodeRefs: List<EpisodeRef> get() = when {
        manual.isNotEmpty() -> manual
        effective != null -> listOfNotNull(effective)
        combined != null -> suggestions
        else -> emptyList()
    }
    val canPlayAsEpisode: Boolean get() = !conflicting && !displaced && !bonus && episodeRefs.isNotEmpty()
}

object EpisodePlan {
    /**
     * [releaseSeasons]: seasons reported by the search provider; a single one fills a season
     * missing from the path when the titles agree. A season range disables that fallback.
     * Rows are ordered by season and episode, then by file path in the extra groups.
     */
    fun rows(
        series: MediaId,
        infoHash: InfoHash,
        videos: List<TorrentFile>,
        confirmed: Map<SourceKey, EpisodeRef>,
        releaseSeasons: Set<Int>,
        releaseTitles: List<String> = emptyList(),
        catalogSeason: Int? = null,
        manual: Map<String, ManualEpisodeFile> = emptyMap(),
    ): List<EpisodeRow> {
        require(series.type == MediaType.SERIES)
        val fallbackSeason = when {
            releaseSeasons.size > 1 || releaseTitles.any(EpisodeTags::hasSeasonRange) -> null
            else -> (releaseSeasons + releaseTitles.mapNotNull(EpisodeTags::season)).let {
                if (it.isEmpty()) catalogSeason else it.singleOrNull()
            }
        }
        val base = videos.map { file ->
            val source = SourceKey.torrent(infoHash, file.id)
            val parsed = EpisodeTags.classify(file.path, fallbackSeason)
            val legacy = confirmed[source]
            val binding = manual[file.path]?.episodes.orEmpty()
            val suggestions = parsed.suggestions.mapNotNull { tag ->
                tag.season?.let { EpisodeRef(series, it, tag.episode) }
            }
            EpisodeRow(
                file, source, legacy, parsed.tag?.season?.let { EpisodeRef(series, it, parsed.tag.episode) },
                conflicting = false, tag = parsed.tag, bonus = parsed.bonus && legacy == null && binding.isEmpty(),
                combined = parsed.combined.takeIf { legacy == null && binding.isEmpty() }, manual = binding,
                suggestions = suggestions, reason = parsed.reason,
            )
        }

        // A new binding owns all of its episodes. An overlapping older file moves as a whole.
        val owners = mutableMapOf<EpisodeRef, SourceKey>()
        val rejected = mutableSetOf<SourceKey>()
        base.filter { it.manual.isNotEmpty() }
            .sortedByDescending { manual.getValue(it.file.path).revision }
            .forEach { row ->
                if (row.manual.any(owners::containsKey)) rejected += row.source
                else row.manual.forEach { owners[it] = row.source }
            }
        val duplicates = base.filter { it.manual.isEmpty() }.flatMap { it.episodeRefs }
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        return base.map { row ->
            val displaced = row.source in rejected || row.episodeRefs.any { owners[it]?.let { owner -> owner != row.source } == true }
            val conflicting = displaced || (row.manual.isEmpty() && row.episodeRefs.any { it in duplicates })
            row.copy(
                displaced = displaced,
                conflicting = conflicting,
                reason = when {
                    displaced -> R.string.files_assigned_elsewhere
                    conflicting -> R.string.files_conflict
                    else -> row.reason
                },
            )
        }
            .sortedWith(compareBy(
                { tabOrder(group(it)) },
                { it.firstEpisode ?: it.tag?.episode ?: Int.MAX_VALUE },
                { it.file.path },
            ))
    }

    const val UNRECOGNIZED = -1
    const val BONUS = -2

    private val EpisodeRow.firstEpisode: Int? get() = effective?.episode ?: combined?.episodes?.first

    fun group(row: EpisodeRow): Int = when {
        row.displaced -> UNRECOGNIZED
        row.bonus -> BONUS
        else -> row.effective?.season ?: row.combined?.season ?: UNRECOGNIZED
    }

    private fun tabOrder(tab: Int): Int = when (tab) {
        BONUS -> Int.MAX_VALUE - 1
        UNRECOGNIZED -> Int.MAX_VALUE
        else -> tab
    }

    /** Named seasons first, then bonus videos and unrecognized files. */
    fun tabs(rows: List<EpisodeRow>): Map<Int, List<EpisodeRow>> =
        rows.groupBy(::group).toSortedMap(compareBy(::tabOrder))

    private fun EpisodeRow.containsEpisode(ref: EpisodeRef): Boolean = ref in episodeRefs

    fun occupiedEpisodes(rows: List<EpisodeRow>, except: SourceKey): Set<EpisodeRef> =
        rows.asSequence().filter { it.source != except && !it.displaced }.flatMap { it.episodeRefs.asSequence() }.toSet()

    /** Explicitly requested episodes take precedence over the latest saved viewing. */
    fun openingRow(rows: List<EpisodeRow>, preferred: EpisodeRef?, latest: ContinueEntry?): EpisodeRow? {
        val episodes = rows.filter { group(it) >= 0 && (!it.conflicting || it.confirmed != null) }
        if (preferred != null) {
            return episodes.firstOrNull { it.effective == preferred }
                ?: episodes.firstOrNull { it.containsEpisode(preferred) }
                ?: episodes.firstOrNull { group(it) == preferred.season }
        }
        if (latest == null) return null
        val matching = episodes.firstOrNull { it.source == latest.source }
            ?: latest.episode?.let { ref -> episodes.firstOrNull { it.containsEpisode(ref) } }
        val season = matching?.lastRef?.season ?: latest.episode?.season ?: return null
        if (!ProgressPolicy.isFinished(latest.positionMs, latest.durationMs)) {
            return matching ?: episodes.firstOrNull { group(it) == season }
        }
        val number = matching?.lastRef?.episode ?: latest.episode?.episode
        return episodes.firstOrNull { row ->
            group(row) > season || (group(row) == season && number != null && (row.firstEpisode ?: 0) > number)
        } ?: matching
    }

    private val EpisodeRow.lastRef: EpisodeRef? get() = episodeRefs.lastOrNull()

    /** Never guess the previous episode from file order, bonus tracks or duplicate matches. */
    fun previous(rows: List<EpisodeRow>, current: SourceKey): EpisodeRow? {
        val active = rows.firstOrNull { it.source == current && it.canPlayAsEpisode } ?: return null
        val ref = active.episodeRefs.first()
        return rows.lastOrNull { row ->
            val end = row.lastRef
            row.canPlayAsEpisode && row.source != current && end != null &&
                (end.season == ref.season && end.episode == ref.episode - 1 ||
                    ref.episode == 1 && end.season > 0 && end.season == ref.season - 1)
        }
    }

    /** The next episode after [current] within this torrent, by season/episode; else the next file. */
    fun next(rows: List<EpisodeRow>, current: SourceKey): EpisodeRow? {
        val index = rows.indexOfFirst { it.source == current }
        if (index < 0 || group(rows[index]) < 0) return null
        val row = rows[index]
        val season = row.lastRef?.season ?: group(row)
        val lastEpisode = row.lastRef?.episode
        if (lastEpisode != null) {
            val candidates = rows.filter { group(it) >= 0 && (!it.conflicting || it.confirmed != null) }
            return candidates.firstOrNull { group(it) == season && it.firstEpisode == lastEpisode + 1 }
                ?: candidates.firstOrNull { group(it) > season }
        }
        return rows.asSequence().drop(index + 1).firstOrNull { !it.bonus }
    }
}
