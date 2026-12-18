package app.plasmatv.tv.playback

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.source.AutoPick
import app.plasmatv.core.model.source.AutoPickContext
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.AutoPickResult
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TvCapabilities
import app.plasmatv.tv.ui.home.nextEpisode

/**
 * «Следующая серия» из другой раздачи (решение 2026-12-16): когда в текущей раздаче следующей серии
 * нет, берётся следующая вышедшая серия по TMDB. Pure functions; the search runs in [PlaybackLibrary].
 */

/** Next episode by TMDB order when the current release has none; null if it has not aired yet. */
internal fun nextAiredEpisode(current: EpisodeRef, details: MediaDetails): EpisodeRef? {
    val lastAired = details.lastAiredEpisode?.ref ?: return null
    val next = nextEpisode(current, details.seasons, lastAired) ?: return null
    // The same «не вышла» rule as «Продолжить просмотр» (upNextOf): a next episode after the latest
    // aired one is not offered.
    return next.takeIf { compareValuesBy(next, lastAired, { it.season }, { it.episode }) <= 0 }
}

/** Release candidates that keep the current voice first; stable order inside each tier. */
internal fun preferSameVoice(ranked: List<SourceCandidate>, current: SourceCandidate): List<SourceCandidate> {
    val currentVoices = current.voices.map { it.trim().lowercase() }.toSet()
    val currentKinds = AutoPick.voiceKinds(current)
    if (currentVoices.isEmpty() && currentKinds.isEmpty()) return ranked
    return ranked.sortedBy { candidate ->
        when {
            currentVoices.isNotEmpty() && candidate.voices.any { it.trim().lowercase() in currentVoices } -> 0
            AutoPick.voiceKinds(candidate).any { it in currentKinds } -> 1
            else -> 2
        }
    }
}

/** Release to switch to for [next]: AutoPick over [found], same voice first, never the current release. */
internal fun pickNextRelease(
    found: List<SourceCandidate>,
    current: SourceCandidate,
    next: EpisodeRef,
    prefs: AutoPickPreferences,
    tv: TvCapabilities,
    context: AutoPickContext,
): SourceCandidate? {
    val picked = AutoPick.choose(found, prefs, tv, next.season, context) {
        (current.infoHash != null && it.infoHash == current.infoHash) || it.locator == current.locator
    } as? AutoPickResult.Picked ?: return null
    val bestResolution = picked.best.resolution?.value
    return preferSameVoice(picked.ranked.takeWhile { it.resolution?.value == bestResolution }, current).first()
}