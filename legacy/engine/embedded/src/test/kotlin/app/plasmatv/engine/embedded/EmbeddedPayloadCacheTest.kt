package app.plasmatv.engine.embedded

import app.plasmatv.core.model.source.InfoHash
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EmbeddedPayloadCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun closeRemovesOnlyItsTorrentAndStartupClearsOrphans() {
        val root = temporary.newFolder()
        val cache = EmbeddedPayloadCache(root)
        val hash = requireNotNull(InfoHash.parse("1".repeat(40)))
        val first = File(root, "payload/${hash.hex}/fixture/video.mp4")
        val second = File(root, "payload/${"2".repeat(40)}/video.mp4")
        val unrelated = File(root, "other/keep")
        for (file in listOf(first, second, unrelated)) {
            requireNotNull(file.parentFile).mkdirs()
            file.writeText("fixture")
        }

        cache.remove(hash)
        cache.remove(hash)
        assertFalse(first.exists())
        assertTrue(second.exists())

        cache.clear()
        cache.clear()
        assertFalse(second.exists())
        assertTrue(unrelated.exists())
    }
}
