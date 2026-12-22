package app.plasmatv.tv.ui.details

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.SeasonSummary
import app.plasmatv.core.model.source.AutoPick
import app.plasmatv.core.model.source.AutoPickContext
import app.plasmatv.core.model.source.AutoPickFailure
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.AutoPickResult
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TitleAttributeParser
import app.plasmatv.core.model.source.TorrentSearchQuery
import app.plasmatv.core.model.source.TvCapabilities
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.tv.R
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.ProgressPolicy
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.playback.seedersWord
import app.plasmatv.tv.ui.components.formatSize
import app.plasmatv.tv.ui.files.EpisodePlan
import app.plasmatv.tv.ui.files.EpisodeTags
import app.plasmatv.tv.ui.files.isSample
import app.plasmatv.tv.ui.toUserMessage
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.settings.voiceShortName
import app.plasmatv.tv.ui.sources.label
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.StateFlow

/** Release choice for «Смотреть» (18-design-system.md 8.10), made on the pick screen after OK. */
sealed interface WatchPick {
    /** Not needed: auto-pick is off in settings. */
    data object Off : WatchPick
    data object Searching : WatchPick

    /** [ranked] best first; [episode] is the episode the files are matched to (series). */
    data class Picked(val ranked: List<SourceCandidate>, val episode: EpisodeRef?, val preferences: AutoPickPreferences) : WatchPick

    /** [reason] is one sentence for the user; [searchFailed]: the search itself did not answer. */
    data class Failed(
        val reason: String,
        val searchFailed: Boolean = false,
        val mismatch: AutoPickResult.NotFound? = null,
        val preferences: AutoPickPreferences? = null,
        @androidx.annotation.StringRes val reasonRes: Int? = null,
        val message: app.plasmatv.tv.ui.UserMessage? = null,
    ) : WatchPick
}

/**
 * One pick: search once per endpoint, then apply the rules. [run] is cancellable — the caller runs it
 * in the pick screen's scope, so leaving the screen cancels the search (the HTTP call with it). A
 * finished search is kept for the screen's lifetime ([results] seeds the full list); preference or
 * episode changes only re-run the rules. A failed search is not kept, so the next run retries it.
 */
internal class WatchPickSearch(
    private val search: suspend (MediaDetails, Boolean) -> List<SourceCandidate>,
    private val capabilities: suspend () -> TvCapabilities?,
    private val measuredSpeed: suspend () -> Double? = { null },
) {
    private val _state = kotlinx.coroutines.flow.MutableStateFlow<WatchPick>(WatchPick.Searching)
    val state: StateFlow<WatchPick> = _state
    private var cache: Pair<Any, List<SourceCandidate>>? = null
    /** Releases the last successful search found; null before it. */
    val results: List<SourceCandidate>? get() = cache?.second
    fun resultsFor(endpoint: Any): List<SourceCandidate>? = cache?.takeIf { it.first == endpoint }?.second

    /** [endpoint] identifies the search (adapter + its settings); [needed] false sets [WatchPick.Off]. */
    suspend fun run(
        endpoint: Any,
        needed: Boolean,
        prefs: AutoPickPreferences,
        details: MediaDetails,
        episode: EpisodeRef?,
        refresh: Boolean = false,
    ) {
        if (!needed || !prefs.enabled) { _state.value = WatchPick.Off; return }
        if (refresh) cache = null
        val results = resultsFor(endpoint) ?: run {
            _state.value = WatchPick.Searching
            try { search(details, refresh) } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                val message = e.toUserMessage()
                _state.value = WatchPick.Failed(message.text, searchFailed = true, message = message)
                return
            }
        }
        cache = endpoint to results
        val tv = capabilities()
        val speedMbps = measuredSpeed()
        val context = autoPickContext(details, episode?.episode, speedMbps, episode?.season)
        _state.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { watchPickOf(results, prefs, tv, episode, context) }
    }
}

/** Query of the release search for a card; the same as the release list uses. */
internal fun searchQuery(id: MediaId, details: MediaDetails) = TorrentSearchQuery(
    details.summary.title, details.summary.originalTitle, details.summary.year,
    if (id.type == MediaType.MOVIE) TorrentSearchQuery.Kind.MOVIE else TorrentSearchQuery.Kind.SERIES,
    details.imdbId,
)

/** Builds [AutoPickContext] from TMDB [details], optional 1-based [episode], and [measuredSpeedMbps]. */
internal fun autoPickContext(
    details: MediaDetails?,
    episode: Int? = null,
    measuredSpeedMbps: Double? = null,
    season: Int? = null,
): AutoPickContext =
    AutoPickContext(
        runtimeMinutes = details?.runtimeMinutes,
        seasonEpisodeCounts = details?.seasons
            ?.filter { it.episodeCount > 0 }
            ?.associate { it.number to it.episodeCount }
            .orEmpty(),
        measuredSpeedMbps = measuredSpeedMbps,
        preferStablePlayback = true,
        episode = episode,
        releaseYear = details?.seasons?.firstOrNull { it.number == season }?.airDate?.year
            ?: details?.summary?.year ?: details?.releaseDate?.year,
    )

/** Pure step after the search: the rules of [AutoPick] and the line under the buttons. */
internal fun watchPickOf(
    results: List<SourceCandidate>,
    prefs: AutoPickPreferences,
    tv: TvCapabilities?,
    episode: EpisodeRef?,
    context: AutoPickContext = AutoPickContext(episode = episode?.episode),
): WatchPick = if (tv == null) WatchPick.Failed("", reasonRes = R.string.autopick_capabilities)
else when (val r = AutoPick.choose(results, prefs, tv, episode?.season, context)) {
    is AutoPickResult.Picked -> WatchPick.Picked(r.ranked.take(MAX_AUTO_ATTEMPTS), episode, prefs)
    is AutoPickResult.NotFound -> WatchPick.Failed(r.reason, mismatch = r, preferences = prefs)
}

internal fun WatchPick.Failed.localizedReason(text: UiText): String {
    reasonRes?.let { return text(it) }
    val prefs = preferences ?: return reason
    val rule = mismatch ?: return reason
    return when (rule.failure) {
        AutoPickFailure.NO_QUALITY -> {
            val preferred = prefs.qualities.sortedByDescending { it.lines }.map(AutoPick::qualityLabel)
            val available = rule.availableResolutions.map(AutoPick::qualityLabel)
            val wanted = joinAlternatives(preferred, text)
            if (available.isEmpty()) text(R.string.rel_quality_mismatch, wanted)
            else text(R.string.rel_quality_mismatch_available, wanted, available.joinToString(", "))
        }
        AutoPickFailure.NO_VOICE -> {
            val voices = VoiceKind.entries.filter { it in prefs.voices }.map { text(voiceShortName(it)) }
            text(R.string.rel_voice_mismatch, joinAlternatives(voices, text))
        }
        AutoPickFailure.NO_RELEASES -> text(R.string.autopick_no_releases)
        AutoPickFailure.NO_SEASON -> {
            val season = rule.season
            val episode = rule.episode
            when {
                season != null && episode != null -> text(R.string.autopick_no_episode, season, episode)
                season != null -> text(R.string.autopick_no_season, season)
                else -> text(R.string.autopick_no_matching_season)
            }
        }
        AutoPickFailure.UNSUPPORTED -> when {
            rule.hdrDisabled -> text(R.string.autopick_failure_hdr_off)
            rule.unsupportedFormats.isNotEmpty() -> text(R.string.autopick_formats_list, rule.unsupportedFormats.joinToString())
            else -> text(R.string.autopick_formats)
        }
        AutoPickFailure.FEW_SEEDERS -> {
            val best = rule.bestSeeders ?: 0
            if (best > 0) text(R.string.autopick_failure_seeders_best, prefs.minSeeders, best)
            else text(R.string.autopick_failure_seeders, prefs.minSeeders)
        }
    }
}

private fun joinAlternatives(labels: List<String>, text: UiText): String =
    if (labels.size < 2) labels.joinToString() else text(R.string.rel_alternatives,
        labels.dropLast(1).joinToString(", "), labels.last())

/** Ranked releases the splash may try one after another (8.10 «попробовать следующую раздачу»). */
const val MAX_AUTO_ATTEMPTS = 3

/**
 * «1080p · RU Дубляж (WinMedia) · 21,96 ГБ · 822 сида». Only what the release states: the
 * language is shown when the provider reports it, the studio is the provider's voice name (not
 * used for the choice); unknown parts are left out.
 */
internal fun pickSummary(c: SourceCandidate, prefs: AutoPickPreferences, text: UiText): String {
    val kinds = AutoPick.voiceKinds(c)
    val kind = VoiceKind.entries.firstOrNull { it in kinds && (prefs.voices.isEmpty() || it in prefs.voices) }
        ?: VoiceKind.entries.firstOrNull { it in kinds }
    val language = prefs.voiceLanguage.takeIf { kind != null && kind != VoiceKind.ORIGINAL && LANGUAGES[it] in c.audioLanguages }
    val studio = c.voices.firstOrNull { TitleAttributeParser.voices(it).isEmpty() }
    val voice = listOfNotNull(language?.uppercase(), kind?.label(text)).joinToString(" ").ifEmpty { null }
        ?.let { if (studio != null) "$it ($studio)" else it } ?: studio
    return listOfNotNull(
        c.resolution?.value?.let(AutoPick::qualityLabel),
        voice,
        c.sizeBytes?.takeIf { it > 0 }?.let { formatSize(it, text) },
        c.seeders?.let { seedersWord(it, text) },
    ).joinToString(" · ")
}

private val LANGUAGES = mapOf("ru" to "rus", "en" to "eng", "uk" to "ukr")

/**
 * Episode «Смотреть» starts for a series: the started one, else the one after the last finished,
 * else the first regular episode. Episode counts come from TMDB seasons; specials (season 0) only
 * when the series has nothing else.
 */
internal fun watchEpisode(series: MediaId, seasons: List<SeasonSummary>, last: ContinueEntry?): EpisodeRef? {
    if (series.type != MediaType.SERIES) return null
    val regular = seasons.filter { it.number > 0 && it.episodeCount > 0 }.sortedBy { it.number }
        .ifEmpty { seasons.filter { it.episodeCount > 0 } }
    val first = regular.firstOrNull()?.let { EpisodeRef(series, it.number, 1) }
    val current = last?.episode ?: return first
    if (!ProgressPolicy.isFinished(last.positionMs, last.durationMs)) return current
    val season = regular.firstOrNull { it.number == current.season }
    if (season != null && current.episode < season.episodeCount) return EpisodeRef(series, current.season, current.episode + 1)
    return regular.firstOrNull { it.number > current.season }?.let { EpisodeRef(series, it.number, 1) } ?: current
}

/**
 * File of an auto-picked release to play without the file list, or null to show the list.
 * A movie plays its only full video; a series plays the file whose name matches [episode]
 * unambiguously (8.9) or that the user mapped to it before.
 */
internal fun autoFile(
    metadata: TorrentMetadata,
    series: MediaId?,
    episode: EpisodeRef?,
    confirmed: Map<SourceKey, EpisodeRef>,
    releaseSeasons: Set<Int>,
    releaseTitle: String? = null,
    manual: Map<String, app.plasmatv.tv.data.history.ManualEpisodeFile> = emptyMap(),
): TorrentFile? {
    val videos = metadata.videoFiles.filterNot { it.isSample }
    if (series == null || episode == null) return videos.singleOrNull()
    val rows = EpisodePlan.rows(series, metadata.infoHash, videos, confirmed, releaseSeasons, listOfNotNull(metadata.name, releaseTitle), manual = manual)
    rows.firstOrNull { it.canPlayAsEpisode && episode in it.manual }?.let { return it.file }
    rows.firstOrNull { !it.displaced && it.manual.isEmpty() && it.confirmed == episode }?.let { return it.file }
    rows.singleOrNull { it.manual.isEmpty() && it.confirmed == null && it.suggested == episode && it.canPlayAsEpisode }?.let { return it.file }
    // A lone file can be selected for the requested episode if its name does not contradict it.
    val row = rows.filterNot { it.bonus }.singleOrNull() ?: return null
    return row.file.takeIf {
        !row.displaced && row.effective == null && (row.tag == null || row.tag.episode == episode.episode) &&
            !EpisodeTags.isAmbiguous(it.path)
    }
}
