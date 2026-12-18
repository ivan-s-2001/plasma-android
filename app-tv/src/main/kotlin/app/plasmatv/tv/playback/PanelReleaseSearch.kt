package app.plasmatv.tv.playback

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.tv.ui.files.TorrentSelectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest

internal data class PanelReleaseFilter(
    val files: TorrentSelectionState.Files,
    val episode: EpisodeRef?,
    val filterEpisode: Boolean,
    val details: MediaDetails?,
    val preferences: AutoPickPreferences,
)

internal data class PanelReleases(
    val items: List<PanelRelease>,
    val emptyAnswer: Boolean,
    val refreshFailed: Boolean = false,
)

private data class PanelSearchAnswer(val candidates: List<SourceCandidate>, val refreshFailed: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun panelReleases(
    sources: Flow<String?>,
    retries: Flow<Unit>,
    filter: Flow<PanelReleaseFilter>,
    load: suspend (String?, Boolean) -> List<SourceCandidate>,
    rank: suspend (List<SourceCandidate>, PanelReleaseFilter) -> List<PanelRelease>,
    previous: suspend (String?) -> List<SourceCandidate>? = { null },
): Flow<Result<PanelReleases>?> {
    val answers = sources.distinctUntilChanged().flatMapLatest { source ->
        var last: List<SourceCandidate>? = null
        retries.map { true }.onStart { emit(false) }.transformLatest { refresh ->
            if (!refresh) {
                emit(null)
                last = releaseResult { previous(source) }.getOrNull()?.takeIf { it.isNotEmpty() }
                last?.let { emit(Result.success(PanelSearchAnswer(it))) }
            }
            val answer = releaseResult { load(source, refresh) }
            emit(answer.fold(
                onSuccess = {
                    last = it
                    Result.success(PanelSearchAnswer(it))
                },
                onFailure = { failure ->
                    val held = last?.takeIf { it.isNotEmpty() }
                    if (held == null) Result.failure(failure)
                    else Result.success(PanelSearchAnswer(held, refreshFailed = true))
                },
            ))
        }
    }
    return combine(answers, filter, ::Pair).transformLatest { (answer, inputs) ->
        emit(answer?.fold(
            onSuccess = { (candidates, refreshFailed) ->
                releaseResult { PanelReleases(rank(candidates, inputs), candidates.isEmpty(), refreshFailed) }
            },
            onFailure = { Result.failure(it) },
        ))
    }
}

private suspend fun <T> releaseResult(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
