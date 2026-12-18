package app.plasmatv.tv.ui.details

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A59-P5(4,5): progress bar on resume, hero button icons (sources + bookmark), and rating contrast. */
class DetailsHeroTest {
    private fun file(vararg candidates: String): String =
        candidates.map(::File).first(File::exists).readText()

    @Test fun `hero has resume progress bar, sources icon, bookmark icon, and dark rating backing`() {
        val details = file(
            "src/main/kotlin/app/plasmatv/tv/ui/details/DetailsScreen.kt",
            "app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/DetailsScreen.kt",
        )
        val ratings = file(
            "../ui/design/src/main/kotlin/app/plasmatv/design/Ratings.kt",
            "ui/design/src/main/kotlin/app/plasmatv/design/Ratings.kt",
        )
        assertTrue("DetailsScreen should render ResumeRemaining", "ResumeRemaining(" in details)
        assertTrue("Other releases button should have PlasmaIcon.Search", "PlasmaIconImage(PlasmaIcon.Search)" in details)
        assertFalse("Favorite button should not use heart icons", "Icons.Filled.Favorite" in details)
        assertTrue("Favorite button should use Bookmark icon", "Bookmark" in details)
        assertTrue("Rating badge value should use dark Badge scrim", "PlasmaColors.Bg.copy(alpha = PlasmaScrim.Badge)" in ratings)
    }
}
