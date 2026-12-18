package app.plasmatv.tv.remote

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.tv.playback.PlaybackController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.util.UUID

/** Main-thread registration and commands; observing this registry never reads Compose state. */
class ActivePlaybackRegistry {
    class Entry(val controller: PlaybackController, val media: MediaId, val title: String?,
                val stop: () -> Unit, val next: () -> Boolean,
                /** A60-3: the session's shared stats snapshot at a rate; the phone subscribes instead of polling. */
                val statsAt: (Long) -> Flow<app.plasmatv.core.model.torrent.TorrentStats?> = { emptyFlow() },
                val backdropUrl: String? = null) {
        val sessionId: String = UUID.randomUUID().toString()
        internal val latestStats = MutableStateFlow<app.plasmatv.core.model.torrent.TorrentStats?>(null)
        /** Catalogue data of the title, read when the player screen brought no name or picture. */
        internal val latestSummary = MutableStateFlow<app.plasmatv.core.model.media.MediaSummary?>(null)
        /** Catalogue name of one episode; it is shown only while that episode is the one playing. */
        internal val latestEpisodeTitle = MutableStateFlow<Pair<app.plasmatv.core.model.media.EpisodeRef, String>?>(null)
    }
    private val mutable = MutableStateFlow<Entry?>(null)
    val active = mutable.asStateFlow()
    fun register(entry: Entry) { mutable.value = entry }
    fun unregister(entry: Entry) { mutable.compareAndSet(entry, null) }
}
