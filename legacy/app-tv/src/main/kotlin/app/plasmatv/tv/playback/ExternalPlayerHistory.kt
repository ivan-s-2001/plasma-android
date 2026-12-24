package app.plasmatv.tv.playback

import android.app.PendingIntent
import android.content.Intent
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.tv.data.history.ProgressUpdate
import app.plasmatv.tv.data.history.ResumeDecision
import app.plasmatv.tv.data.history.Viewing
import app.plasmatv.tv.data.history.WatchHistory
import kotlinx.coroutines.CoroutineScope

internal class ExternalPlayerHistory(
    val protocol: ExternalPlayerProtocol,
    private val history: WatchHistory,
    private val target: PlaybackTarget,
    private val viewing: Viewing,
    private val filePath: String,
    private val additionalEpisodes: List<EpisodeRef>,
    val scope: CoroutineScope,
) {
    suspend fun prepare(intent: Intent, justPlusCallback: PendingIntent? = null): Int {
        val resume = history.resume(viewing, target.source, target.fromStart)
        // Only reuse a position for the same file. The alternate release may have a different cut.
        val position = (resume as? ResumeDecision.Continue)?.positionMs ?: 0
        protocol.configure(intent, position, target.title)
        if (justPlusCallback != null) configureJustPlusPlaylist(intent, position, target.title, justPlusCallback)
        return when (resume) {
            is ResumeDecision.FromStart -> resume.generation
            is ResumeDecision.Continue -> resume.generation
            is ResumeDecision.Offer -> resume.generation
        }
    }

    suspend fun record(progress: ExternalProgress, generation: Int, sessionId: String) {
        history.record(ProgressUpdate(viewing, target.source, filePath, target.title,
            progress.positionMs, progress.durationMs, progress.ended, generation, sessionId, 1, target.magnet),
            additionalEpisodes, flush = true)
    }
}
