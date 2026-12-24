package app.plasmatv.tv.ui.home

import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSkeleton
import app.plasmatv.design.PlasmaSpace
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A58-POLISH: the sizes of the home loading and offline states are those of the mockups, ±4 dp (docs/design/18-design-system.md 9:
 * px / 2 = dp). The tests read the numbers from the HTML mockups themselves.
 */
class HomeMockGeometryTest {
    private fun mock(name: String): String {
        val file = File("../../docs/design/design/screens/$name")
        check(file.isFile) { "run from the app-tv module directory: ${file.absolutePath}" }
        return file.readText()
    }

    /** `width:520px; height:72px` of every box of the first positioned block after the rail: [(w, h)] in dp. */
    private fun boxes(html: String): List<Pair<Float, Float>> =
        Regex("""<div style="width:(\d+)px; height:(\d+)px; border-radius:(\d+)px; background:#1A1A23""").findAll(html)
            .map { it.groupValues[1].toFloat() / 2 to it.groupValues[2].toFloat() / 2 }.toList()

    private fun assertDp(what: String, expected: Float, actual: Float) = assertEquals(what, expected, actual, 4f)

    @Test fun `hero skeleton has the bars of state-home-loading`() {
        val bars = boxes(mock("state-home-loading.html"))
        // Title, meta line, three lines of the overview, then the heading of the first shelf and its cards.
        assertDp("title width", bars[0].first, PlasmaSkeleton.HeroTitle.width.value)
        assertDp("title height", bars[0].second, PlasmaSkeleton.HeroTitle.height.value)
        assertDp("meta width", bars[1].first, PlasmaSkeleton.HeroMeta.width.value)
        assertDp("meta height", bars[1].second, PlasmaSkeleton.HeroMeta.height.value)
        PlasmaSkeleton.HeroLines.forEachIndexed { i, line ->
            assertDp("line $i width", bars[2 + i].first, line.width.value)
            assertDp("line $i height", bars[2 + i].second, line.height.value)
        }
        assertEquals(3, PlasmaSkeleton.HeroLines.size)
        assertDp("gap between bars", 12f, PlasmaSpace.x3.value)
    }

    @Test fun `first card of a loading shelf is the wide one`() {
        val bars = boxes(mock("state-home-loading.html"))
        val firstCard = bars[6]
        val poster = bars[7]
        assertDp("wide card width", firstCard.first, PlasmaSize.ExpandedPoster.value)
        assertDp("wide card height", firstCard.second, PlasmaSize.PosterHeight.value)
        assertDp("poster width", poster.first, PlasmaSize.PosterWidth.value)
    }

    @Test fun `cards of a row are 12 dp apart as in home html`() {
        // A card reserves FocusOutset for its frame (PlasmaFocusModifier): the row adds the rest of the 12 dp of the mockup.
        assertDp("gap between cards", 12f, (PlasmaSpace.RowGap + PlasmaSize.FocusOutset).value)
        val home = mock("home.html")
        // 598 px focused card, then a 24 px gap, the next card starts 622 px after it.
        assertDp("wide card", 598f / 2, PlasmaSize.ExpandedPoster.value)
        assert("width:598px" in home)
    }

    @Test fun `under an offline banner the first shelf starts where state-home-offline has it`() {
        val offline = mock("state-home-offline.html")
        val firstShelf = Regex("""<section style="position:absolute; left:224px; right:0; top:(\d+)px""").find(offline)!!.groupValues[1].toFloat() / 2
        assertDp("first shelf under the banner", firstShelf, PlasmaSize.BannerZone.value)
        assertDp("hero zone without a banner is unchanged", 300f, PlasmaSize.HeroHeight.value)
    }
}
