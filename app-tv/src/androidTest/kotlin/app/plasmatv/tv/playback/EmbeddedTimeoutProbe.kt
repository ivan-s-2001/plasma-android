package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.engine.embedded.EmbeddedTorrentEngine
import app.plasmatv.tv.ui.toUserMessage
import kotlinx.coroutines.*
import kotlin.time.Duration.Companion.seconds

/** REV-A16-1 proof: metadata of a torrent without peers must fail with MetadataTimeout (TorrentEngine contract). */
class EmbeddedTimeoutProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            runBlocking {
                val engine = EmbeddedTorrentEngine(targetContext, TorrentFileFetcher { error("unused") }) { app.plasmatv.engine.embedded.EmbeddedEngineOptions(5689, false) }
                val hash = "ab".repeat(20)
                val locator = TorrentLocator.Magnet("magnet:?xt=urn:btih:$hash", requireNotNull(InfoHash.parse(hash)))
                val session = engine.open(locator)
                val started = SystemClock.elapsedRealtime()
                try {
                    session.awaitMetadata(3.seconds)
                    error("Torrent without peers returned metadata")
                } catch (e: TorrentEngineException) {
                    check(e.error == TorrentEngineError.MetadataTimeout)
                    check("TorrServer" !in e.toUserMessage().text)
                    result.putString("metadata_timeout_error", e.error.toString())
                }
                result.putLong("metadata_timeout_ms", SystemClock.elapsedRealtime() - started)
                val waiting = launch(Dispatchers.IO) { session.awaitMetadata(60.seconds) }
                delay(2000); waiting.cancelAndJoin()
                val closing = SystemClock.elapsedRealtime()
                session.close()
                result.putLong("close_after_cancelled_wait_ms", SystemClock.elapsedRealtime() - closing)
            }
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) { result.putString("failure", e.stackTraceToString()); finish(Activity.RESULT_CANCELED, result) }
    }
}
