package app.plasmatv.engine.embedded

import app.plasmatv.core.model.torrent.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * REV-A16-1, finding F1. EmbeddedTorrentEngine.call() wraps the Binder wait in guarded(), and
 * Session.awaitMetadata() wraps call() in withTimeoutOrNull(timeout) -> MetadataTimeout.
 * This reproduces that nesting: the caller's own timeout must reach withTimeoutOrNull (null -> MetadataTimeout),
 * not be rewritten by guarded() into TorrentEngineError.Timeout.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GuardedOuterTimeoutProofTest {
    @Test fun callersTimeoutIsNotRewrittenIntoEngineTimeout() = runTest {
        val outcome = try {
            withTimeoutOrNull(1.seconds) { guarded { CompletableDeferred<Unit>().await() } }
        } catch (e: TorrentEngineException) { "TorrentEngineException(${e.error})" }
        assertNull("outer timeout must produce null (-> MetadataTimeout), got $outcome", outcome)
    }
}
