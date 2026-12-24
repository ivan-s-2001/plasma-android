package app.plasmatv.tv.ui.navigation

import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A58-POLISH → A59-P2: the step of the rail icons is one value in both states — the item of 40 dp (ДС 7.1: «строка 40 dp»)
 * and the gap of 8 dp, 48 dp between the icons, so that they do not jump when the rail opens. The mockups `home.html`
 * (collapsed) and `home-menu-open.html` (open) are drawn at 2 px per dp and have to say the same.
 */
class NavRailStepTest {
    private fun screen(name: String): String =
        listOf("../../docs/design/design/screens/$name", "../docs/design/design/screens/$name").map(::File).first { it.isFile }.readText()

    @Test fun `the step is the item and the gap`() {
        assertEquals(PlasmaSize.RailItem + PlasmaSpace.x2, PlasmaSize.RailStep)
        assertEquals(48f, PlasmaSize.RailStep.value, 0f)
    }

    @Test fun `home mockup draws the collapsed items at the step`() {
        val html = screen("home.html")
        // Items of the collapsed rail: a round plate of one size, in a column with one gap.
        val plates = Regex("""width:(\d+)px; height:(\d+)px; border-radius:(\d+)px; background:transparent; display:flex; align-items:center; justify-content:center""")
            .findAll(html).map { it.groupValues.drop(1).map(String::toInt) }.toList()
        assertEquals("plates in home.html", 6, plates.size)
        for ((w, h, r) in plates) {
            assertEquals("plate ${w}×$h", PlasmaSize.RailItem.value * 2, h.toFloat(), 0f)
            assertEquals(w, h); assertEquals(h / 2, r)
        }
        val gap = Regex("""justify-content:center; gap:(\d+)px""").find(html)!!.groupValues[1].toInt()
        assertEquals(PlasmaSize.RailStep.value, (plates.first()[1] + gap) / 2f, 0f)
    }

    @Test fun `open menu mockup draws the rows at the step`() {
        val html = screen("home-menu-open.html")
        val rows = Regex("""height:(\d+)px; width:400px""").findAll(html).map { it.groupValues[1].toInt() }.toList()
        assertEquals("rows in home-menu-open.html", 6, rows.size)
        assertEquals(setOf((PlasmaSize.RailItem.value * 2).toInt()), rows.toSet())
        val gap = Regex("""justify-content:center; gap:(\d+)px""").find(html)!!.groupValues[1].toInt()
        assertEquals(PlasmaSize.RailStep.value, (rows.first() + gap) / 2f, 0f)
    }

    @Test fun `nav group stays centered with profile avatar and profile label is not clipped`() {
        val code = listOf("../ui/design/src/main/kotlin/app/plasmatv/design/NavRail.kt", "ui/design/src/main/kotlin/app/plasmatv/design/NavRail.kt")
            .map(::File).first { it.isFile }.readText()
        org.junit.Assert.assertTrue("Middle nav group should be centered in Box", "Alignment.CenterStart" in code)
        org.junit.Assert.assertTrue("Profile row should use defaultMinSize so subtitle is not clipped", "defaultMinSize(minHeight = PlasmaSize.RailItem)" in code)
    }
}
