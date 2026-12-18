package app.plasmatv.tv.ui.settings

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** REV-A59-P2 F5: scrollable search server list has a soft top edge under the header. */
class SearchServersFadeTest {
    @Test fun `search servers scroll list has soft top fade`() {
        val code = listOf(
            "src/main/kotlin/app/plasmatv/tv/ui/settings/SearchServersSection.kt",
            "app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SearchServersSection.kt",
        ).map(::File).first(File::exists).readText()
        assertTrue("SearchServersSection should apply BlendMode.DstIn soft top fade", "BlendMode.DstIn" in code)
    }
}
