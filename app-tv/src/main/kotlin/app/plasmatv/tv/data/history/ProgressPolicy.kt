package app.plasmatv.tv.data.history

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.TorrentFileId

/**
 * Portable source of a viewing: torrent infohash + file index. Same on every device, so it can
 * travel with LAN sync. It complements, never replaces, the media/episode identity.
 */
@JvmInline
value class SourceKey(val value: String) {
    companion object {
        fun torrent(infoHash: InfoHash, file: TorrentFileId) = SourceKey("btih:${infoHash.hex}/${file.value}")
    }
}

/** Last known state of one viewing (one media item from one source). */
data class SavedProgress(
    val entityKey: String,
    val sourceKey: SourceKey,
    val positionMs: Long,
    val durationMs: Long,
    val finished: Boolean,
    val generation: Int,
    val updatedAtMs: Long,
)

/** How playback of a source starts. */
sealed interface ResumeDecision {
    /** From the beginning; [generation] is the viewing generation to record. */
    data class FromStart(val generation: Int) : ResumeDecision
    /** Same source, continue silently. */
    data class Continue(val positionMs: Long, val generation: Int) : ResumeDecision
    /** Another source of the same movie: lengths/cuts may differ, so the user chooses. */
    data class Offer(val positionMs: Long, val durationMs: Long, val generation: Int) : ResumeDecision
}

object ProgressPolicy {
    /** Shorter positions are not worth resuming. */
    const val MIN_RESUME_MS = 30_000L
    /** Resume slightly earlier so the viewer regains context. */
    const val REWIND_ON_RESUME_MS = 5_000L
    /** Credits: the tail after this share (or the last [FINISH_TAIL_MS]) counts as watched. */
    const val FINISHED_RATIO = 0.92
    const val FINISH_TAIL_MS = 180_000L
    /** Periodic save while playing; pause/stop/end save immediately. */
    const val SAVE_INTERVAL_MS = 15_000L

    fun isFinished(positionMs: Long, durationMs: Long, ended: Boolean = false): Boolean {
        if (ended) return true
        if (durationMs <= 0 || positionMs <= 0) return false
        return positionMs >= durationMs * FINISHED_RATIO ||
            (durationMs > FINISH_TAIL_MS * 4 && durationMs - positionMs <= FINISH_TAIL_MS)
    }

    /**
     * [sameSource]: saved progress of exactly this file. [otherSource]: latest progress of the same
     * movie from another source (only for movies; files of a series are not comparable until an
     * episode mapping exists).
     */
    fun decide(sameSource: SavedProgress?, otherSource: SavedProgress?): ResumeDecision {
        val latest = listOfNotNull(sameSource, otherSource).maxByOrNull { it.updatedAtMs }
        val generation = latest?.generation ?: 0
        if (sameSource != null && sameSource === latest) {
            return when {
                sameSource.finished -> ResumeDecision.FromStart(generation + 1)
                sameSource.positionMs < MIN_RESUME_MS -> ResumeDecision.FromStart(generation)
                else -> ResumeDecision.Continue(resumePosition(sameSource.positionMs), generation)
            }
        }
        if (otherSource != null && !otherSource.finished && otherSource.positionMs >= MIN_RESUME_MS) {
            return ResumeDecision.Offer(resumePosition(otherSource.positionMs), otherSource.durationMs, generation)
        }
        return ResumeDecision.FromStart(if (latest?.finished == true) generation + 1 else generation)
    }

    private fun resumePosition(positionMs: Long) = (positionMs - REWIND_ON_RESUME_MS).coerceAtLeast(0)
}
