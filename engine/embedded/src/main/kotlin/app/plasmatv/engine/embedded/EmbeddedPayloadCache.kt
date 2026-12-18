package app.plasmatv.engine.embedded

import app.plasmatv.core.model.source.InfoHash
import java.io.File
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** Accessed under the engine lifecycle lock or the backend registration lock. */
@OptIn(ExperimentalPathApi::class)
internal class EmbeddedPayloadCache(cacheDirectory: File) {
    private val payload = cacheDirectory.toPath().resolve("payload")

    fun clear() = payload.deleteRecursively()

    fun remove(hash: InfoHash) = payload.resolve(hash.hex).deleteRecursively()
}
