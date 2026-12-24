package app.plasmatv.tv.ui.home

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A58-POLISH F4: row title -> cards gap is 12 dp in DS/home.html and continue card caption uses PlasmaText. */
class HomeContinueCaptionTest {
    private fun file(vararg candidates: String): String =
        candidates.map(::File).first(File::exists).readText()

    @Test fun `continue row caption uses PlasmaText and home mockup keeps 32px gap`() {
        val home = file("src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt", "app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt")
        val mockup = file("../../docs/design/design/screens/home.html", "../docs/design/design/screens/home.html")
        assertTrue(
            "Continue row caption should use PlasmaColors.PlasmaText",
            "row.section.id == CONTINUE_SECTION_ID) PlasmaColors.PlasmaText" in home,
        )
        assertTrue("home.html should have 32px (16 dp, design system v2) margin below row h2", "margin:0 0 32px" in mockup)
    }
}
