package app.plasmatv.tv.playback

import app.plasmatv.design.StatItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** A59-P1 L3: every line of the splash has its room from the first frame; unknown values are skeletons, not text or nothing. */
class PrepareSlotsTest {
    private val stats = listOf(StatItem("36 сидов"))

    private fun slots(
        title: String? = null, file: String? = null, subtitle: String? = null, phase: PreparePhase = PreparePhase.PICKING,
        progress: String? = null, items: List<StatItem> = emptyList(), metadata: Boolean = false,
    ) = prepareSlots(title, file, subtitle, phase, progress, items, metadata)

    @Test fun `nothing known yet is all skeleton, never the word Раздача`() {
        val s = slots()
        assertEquals(Slot.Skeleton, s.title)
        assertEquals(Slot.Skeleton, s.stats)
        assertEquals(Slot.Skeleton, s.files)
        assertEquals(Slot.Skeleton, s.subtitle)
    }

    @Test fun `title comes from the card or from the file name`() {
        assertEquals(Slot.Text, slots(title = "Интерстеллар").title)
        assertEquals(Slot.Text, slots(file = "a.mkv").title)
    }

    @Test fun `subtitle keeps its line after the pick, blank when there is none`() {
        assertEquals(Slot.Text, slots(subtitle = "Подобрано: 1080p", phase = PreparePhase.METADATA).subtitle)
        assertEquals(Slot.Blank, slots(phase = PreparePhase.METADATA).subtitle)
    }

    @Test fun `the search pill keeps its room in every phase, so the bar does not move from picking to metadata`() {
        assertEquals(Slot.Blank, slots(phase = PreparePhase.PICKING).progress)
        assertEquals(Slot.Text, slots(phase = PreparePhase.PICKING, progress = "Ищем через jac.red · 1 из 2").progress)
        for (phase in PreparePhase.entries) {
            assertNotNull("pill room in $phase", slots(phase = phase).progress)
        }
        assertEquals(slots(phase = PreparePhase.PICKING).progress, slots(phase = PreparePhase.METADATA).progress)
    }

    @Test fun `stats and files line are filled as they arrive and keep their room`() {
        assertEquals(Slot.Text, slots(items = stats).stats)
        assertEquals(Slot.Text, slots(phase = PreparePhase.METADATA, metadata = true).files)
        assertEquals(Slot.Skeleton, slots(phase = PreparePhase.METADATA, metadata = false).files)
        // While buffering the file count is not shown, but its line stays.
        assertEquals(Slot.Blank, slots(phase = PreparePhase.BUFFERING, metadata = true).files)
    }
}
