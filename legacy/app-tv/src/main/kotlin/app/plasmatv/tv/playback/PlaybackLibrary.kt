package app.plasmatv.tv.playback

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.AutoPick
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.TvCapabilities
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.ui.files.EpisodePlan
import app.plasmatv.tv.ui.files.EpisodeRow
import app.plasmatv.tv.ui.files.EpisodeTags
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.files.isSample
import app.plasmatv.tv.ui.sources.ReleasePresentation
import app.plasmatv.tv.ui.sources.releasePresentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal data class EpisodeFile(val episode: EpisodeRef, val row: EpisodeRow)

internal fun playableEpisodes(rows: List<EpisodeRow>): Map<EpisodeRef, EpisodeFile> =
    rows.filter { it.canPlayAsEpisode }.flatMap { row -> row.episodeRefs.map { EpisodeFile(it, row) } }
        .associateBy { it.episode }

internal fun chooseEpisode(
    episodes: Map<EpisodeRef, EpisodeFile>,
    requested: EpisodeRef?,
    requireExact: Boolean,
): EpisodeFile? {
    episodes[requested]?.let { return it }
    if (requireExact) return null
    // Prefer the same season, then the closest season and episode. On a tie choose the earlier one.
    return episodes.values.minWithOrNull(compareBy(
        { abs(it.episode.season - (requested?.season ?: 1)) },
        { abs(it.episode.episode - (requested?.episode ?: 1)) },
        { it.episode.season },
        { it.episode.episode },
    ))
}

internal data class PlaybackChoice(
    val source: SourceCandidate,
    val episode: EpisodeRef?,
    val requireExact: Boolean = false,
    val file: TorrentFile? = null,
)

internal data class PanelRelease(
    val source: SourceCandidate,
    val presentation: ReleasePresentation,
    val current: Boolean,
    val containsEpisode: Boolean?,
)

internal data class PlaybackSearchSources(
    val servers: List<app.plasmatv.core.model.source.SearchServer>,
    val initial: String,
    val runtime: kotlinx.coroutines.flow.Flow<app.plasmatv.core.model.source.SearchRuntimeState>,
    val state: kotlinx.coroutines.flow.StateFlow<app.plasmatv.core.model.source.SearchState?>,
    val load: suspend (String?, Boolean) -> List<SourceCandidate>,
    val rememberSource: (String) -> Unit,
    val previous: suspend (String?) -> List<SourceCandidate>? = { null },
)

/** Catalog, search and history inputs for both the panel and the session operation. */
internal class PlaybackLibrary(
    media: MediaId,
    private val history: WatchHistory,
    private val loadDetails: suspend () -> MediaDetails,
    val loadEpisodes: suspend (Int) -> List<EpisodeSummary>,
    private val loadReleases: suspend (Boolean) -> List<SourceCandidate>,
    private val loadCapabilities: suspend () -> TvCapabilities?,
    val searchSources: PlaybackSearchSources? = null,
    private val text: app.plasmatv.tv.ui.profile.UiText,
    private val loadMeasuredSpeed: suspend () -> Double? = { null },
) {
    val series = media.takeIf { it.type == MediaType.SERIES }
    // Keep the file lists we have actually seen. No speculative TorrServer sessions on scroll.
    private val inspected = LinkedHashMap<TorrentLocator, TorrentSelectionState.Files>()

    fun remember(files: TorrentSelectionState.Files) {
        inspected.remove(files.source.locator)
        inspected[files.source.locator] = files
        if (inspected.size > 8) inspected.remove(inspected.keys.first())
    }

    suspend fun details(): MediaDetails? = playbackDataOrNull { loadDetails() }

    suspend fun rows(files: TorrentSelectionState.Files, details: MediaDetails?): List<EpisodeRow> {
        val id = series ?: return emptyList()
        val metadata = files.metadata
        val confirmed = history.observeEpisodeFiles(id).first()
        val manual = history.observeManualEpisodeFiles(id, metadata.infoHash).first()
        return withContext(Dispatchers.Default) {
            EpisodePlan.rows(id, metadata.infoHash, metadata.videoFiles.filterNot { it.isSample && it.path !in manual },
                confirmed, files.source.seasons, listOfNotNull(metadata.name, files.source.title),
                details?.seasons?.filter { it.number > 0 }?.singleOrNull()?.number, manual)
        }
    }

    suspend fun searchReleases(source: String?, refresh: Boolean): List<SourceCandidate> =
        searchSources?.load?.invoke(source, refresh) ?: loadReleases(refresh)

    suspend fun previousReleases(source: String?): List<SourceCandidate>? = searchSources?.previous?.invoke(source)

    /** «Следующая серия» из другой раздачи (решение 2026-12-16): автоподбор по TMDB, та же озвучка — первыми. */
    suspend fun pickNextRelease(current: SourceCandidate, next: EpisodeRef, prefs: AutoPickPreferences): SourceCandidate? {
        val details = details() ?: return null
        val found = playbackDataOrNull { searchReleases(null, false) } ?: return null
        val tv = playbackDataOrNull { loadCapabilities() } ?: return null
        val speed = playbackDataOrNull { loadMeasuredSpeed() }
        val context = app.plasmatv.tv.ui.details.autoPickContext(details, next.episode, speed, next.season)
        return withContext(Dispatchers.Default) { pickNextRelease(found, current, next, prefs, tv, context) }
    }

    suspend fun rankReleases(found: List<SourceCandidate>, inputs: PanelReleaseFilter): List<PanelRelease> {
        val (files, wanted, filterEpisode, details, preferences) = inputs
        val capabilities = loadCapabilities()
        val measuredSpeed = loadMeasuredSpeed()
        val coverage = if (wanted == null) emptyMap() else inspected.values.toList().associate { entry ->
            entry.source.locator to (wanted in playableEpisodes(rows(entry, details)))
        }
        return withContext(Dispatchers.Default) {
            val current = files.source
            fun isCurrent(candidate: SourceCandidate) =
                candidate.locator == current.locator || candidate.infoHash == files.metadata.infoHash

            val candidates = (found + listOf(current).filterNot { found.any(::isCurrent) })
                .distinctBy { it.infoHash ?: it.locator }
            AutoPick.rankForSelection(
                candidates,
                preferences,
                capabilities,
                wanted?.season,
                app.plasmatv.tv.ui.details.autoPickContext(details, wanted?.episode, measuredSpeed, wanted?.season),
            ).mapNotNull { candidate ->
                val known = wanted?.let {
                    coverage[if (isCurrent(candidate)) current.locator else candidate.locator]
                        ?: releaseEpisodeHint(candidate, it)
                }
                if (filterEpisode && known == false) null
                else PanelRelease(candidate, releasePresentation(candidate, details, text), isCurrent(candidate), known)
            }
        }
    }
}

/** Null means the search provider didn't report precise episode coverage. */
private fun releaseEpisodeHint(release: SourceCandidate, episode: EpisodeRef): Boolean? {
    if (release.seasons.isNotEmpty() && episode.season !in release.seasons) return false
    // Add a file extension because the common parser expects a path.
    val name = release.title + ".mkv"
    EpisodeTags.combined(name)?.let { return it.season == episode.season && episode.episode in it.episodes }
    val seasonHint = release.seasons.singleOrNull()
    val tag = EpisodeTags.parse(name, seasonHint) ?: return null
    return when (tag.season) {
        null -> null
        else -> tag.season == episode.season && tag.episode == episode.episode
    }
}

internal fun EpisodeRef.shortLabel(text: app.plasmatv.tv.ui.profile.UiText) = text(app.plasmatv.tv.R.string.home_episode_number, season, episode)

internal suspend fun <T> playbackDataOrNull(load: suspend () -> T): T? =
    try { load() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
