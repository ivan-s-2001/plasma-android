package app.plasmatv.tv.playback

import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** A59-P5(2): player releases panel row density, non-bold title font, and footer divider; F7: row height per mockup. */
class PanelReleaseLayoutTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(): String = listOf(
        "src/main/kotlin/app/plasmatv/tv/playback/PlaybackChoicePanel.kt",
        "app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackChoicePanel.kt",
    ).map(::File).first(File::exists).readText()

    private fun theme(): String = File(repoRoot(), "ui/design/src/main/kotlin/app/plasmatv/design/PlasmaTheme.kt").readText()

    @Test fun `release rows have breathing room and footer has a divider`() {
        val code = source()
        assertTrue("ChoiceRow should use defaultMinSize instead of fixed height", "defaultMinSize(minHeight = height)" in code)
        assertTrue("Releases footer should have a MenuBorder divider", "PlasmaSize.MenuBorder" in code)
        assertTrue("PanelReleaseRow + SmallGap >= 56 dp", PlasmaSize.PanelReleaseRow + PlasmaSpace.SmallGap >= PlasmaSize.PanelEpisodeRow)
    }

    @Test fun `release row content height matches the mockup within tolerance`() {
        // REV-A59-P5 F7: player-releases.html row is title 12sp/15dp semibold, chip 15 dp, caption 10sp/13dp
        // medium, gaps 3+3 and padding 6+6 — 61 dp; the old bodyMedium stack computed 67 dp.
        val theme = theme()
        fun lineHeight(style: String): Int {
            val match = Regex("""$style = type\((\d+), (\d+),""").find(theme)
            if (match == null) fail("theme should define $style")
            return match!!.groupValues[2].toInt()
        }
        val title = lineHeight("PanelTitleText")
        val tag = lineHeight("PanelTagText")
        val caption = lineHeight("PanelCaptionText")
        assertTrue("tag line stays inside the chip", tag <= PlasmaSize.CompactTag.value.toInt())
        val content = title + PlasmaSpace.LineGap.value.toInt() + PlasmaSize.CompactTag.value.toInt() +
            PlasmaSpace.LineGap.value.toInt() + caption + 2 * PlasmaSpace.SmallGap.value.toInt()
        val mockup = 61
        assertEquals("row content should be the mockup 61 dp", mockup, content)
        assertTrue("difference within the 4 dp tolerance", abs(content - mockup) <= 4)
        val code = source()
        assertTrue("release title should use the panel title style", "PanelTitleText" in code)
        assertTrue("release tag should use the panel tag style", "PanelTagText" in code)
        assertTrue("release caption should use the panel caption style", "PanelCaptionText" in code)
    }

    @Test fun `footer divider paints a visible line, not a transparent box`() {
        // REV-A59-P5 F6/M2: a transparent divider of the same MenuBorder height is invisible; the test must see the colour.
        val code = source()
        val divider = Regex("""height\(PlasmaSize\.MenuBorder\)\.background\(([A-Za-z0-9_.]+)\)""").find(code)
        assertNotNull("Releases footer should paint a divider background", divider)
        assertEquals("Footer divider should use the visible stroke colour", "PlasmaColors.Stroke", divider!!.groupValues[1])
        assertTrue("PlasmaColors.Stroke must be visible (alpha > 0)", PlasmaColors.Stroke.alpha > 0f)
    }
}
