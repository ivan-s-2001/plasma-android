package app.plasmatv.tv.ui.catalog

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A59-P5(8): GenreTab horizontal padding is x3 (12 dp) and full-screen tab rows align tab text at ContentStart (224 px). */
class GenreTabAlignmentTest {
    private fun file(vararg candidates: String): String =
        candidates.map(::File).first(File::exists).readText()

    @Test fun `GenreTab uses x3 horizontal padding and screen tab rows offset by -x3`() {
        val components = file("../ui/design/src/main/kotlin/app/plasmatv/design/Components.kt", "ui/design/src/main/kotlin/app/plasmatv/design/Components.kt")
        assertTrue(
            "GenreTab should use PlasmaSpace.x3 horizontal padding",
            "contentPadding = PaddingValues(horizontal = PlasmaSpace.x3)" in components,
        )
        listOf(
            "ui/catalog/BrowseScreens.kt",
            "ui/catalog/SubgenreTabs.kt",
            "ui/history/HistoryScreen.kt",
            "ui/favorites/FavoritesScreen.kt",
            "ui/sources/SourcesScreen.kt",
            "ui/files/TorrentFilesScreen.kt",
        ).forEach { rel ->
            val code = file("src/main/kotlin/app/plasmatv/tv/$rel", "app-tv/src/main/kotlin/app/plasmatv/tv/$rel")
            assertTrue("$rel should align GenreTab row with -PlasmaSpace.x3", "offset(x = -PlasmaSpace.x3)" in code)
        }
    }
}
