package app.plasmatv.tv.ui.catalog

import app.plasmatv.core.model.media.Subgenre
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.UserMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner decision 2026-12-14 (A59-TAIL): «Все» draws no band; a chosen genre reserves the 44 dp row in every state —
 * an empty answer and a failure the grid explains keep the height so the grid does not move (DS 8.3).
 */
class SubgenreSlotTest {
    private val loaded = SubgenreRow("878", LoadState.Content(listOf(Subgenre("878-1", "878", "Космос"))))
    private val empty = SubgenreRow("99", LoadState.Content(emptyList()))
    private val failed = SubgenreRow("878", LoadState.Failed(UserMessage("x")))

    @Test fun `genre «Все» (no row) draws no band`() {
        assertEquals(SubgenreSlot.Empty, subgenreSlot(null, sharedFailure = false))
        assertFalse(SubgenreSlot.Empty.reservesHeight)
    }

    @Test fun `non-empty states of the row keep the height`() {
        assertTrue(SubgenreSlot.Loading.reservesHeight)
        assertTrue(SubgenreSlot.Tabs.reservesHeight)
        assertTrue(SubgenreSlot.Failed.reservesHeight)
    }

    @Test fun `an empty answer and a shared failure keep the height instead of collapsing`() {
        // The old contract collapsed both; the owner decision keeps the band under the chosen genre.
        assertNotEquals(SubgenreSlot.Tabs, subgenreSlot(empty, sharedFailure = false))
        assertNotEquals(SubgenreSlot.Empty, subgenreSlot(failed, sharedFailure = true))
        assertTrue(subgenreSlot(empty, sharedFailure = false).reservesHeight)
        assertTrue(subgenreSlot(failed, sharedFailure = true).reservesHeight)
    }

    @Test fun `states map to what the slot draws`() {
        assertEquals(SubgenreSlot.Tabs, subgenreSlot(loaded, false))
        assertEquals(SubgenreSlot.Loading, subgenreSlot(SubgenreRow("878", LoadState.Loading), false))
        assertEquals(SubgenreSlot.Failed, subgenreSlot(failed, sharedFailure = false))
    }

    @Test fun `the reserved band keeps the row height of the tabs`() {
        val code = file("src/main/kotlin/app/plasmatv/tv/ui/catalog/SubgenreTabs.kt",
            "app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/SubgenreTabs.kt")
        assertTrue("SubgenreTabs should draw the reserved band at the tab height",
            "SubgenreSlot.Reserved" in code && "PlasmaSize.Chip" in code)
    }

    private fun file(vararg candidates: String): String =
        candidates.map(::File).first(File::exists).readText()
}