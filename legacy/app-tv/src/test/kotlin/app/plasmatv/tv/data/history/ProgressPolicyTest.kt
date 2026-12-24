package app.plasmatv.tv.data.history

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.TorrentFileId
import org.junit.Assert.*
import org.junit.Test

class ProgressPolicyTest {
    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private val here = SourceKey.torrent(hash, TorrentFileId(1))
    private val there = SourceKey.torrent(hash, TorrentFileId(2))
    private fun saved(source: SourceKey, pos: Long, dur: Long = 7_200_000, finished: Boolean = false, gen: Int = 0, at: Long = 1) =
        SavedProgress("tmdb:movie:1", source, pos, dur, finished, gen, at)

    @Test fun `source key is portable`() {
        assertEquals("btih:08ada5a7a6183aae1e09d831df6748d566095a10/1", here.value)
    }

    @Test fun `finished by ratio, tail and end`() {
        assertFalse(ProgressPolicy.isFinished(0, 0))
        assertFalse(ProgressPolicy.isFinished(5_000_000, 7_200_000))
        assertTrue(ProgressPolicy.isFinished(6_700_000, 7_200_000))
        assertTrue(ProgressPolicy.isFinished(7_100_000, 7_200_000))
        // Short file: the 3-minute tail rule does not apply, only the ratio.
        assertFalse(ProgressPolicy.isFinished(400_000, 600_000))
        assertTrue(ProgressPolicy.isFinished(1, 600_000, ended = true))
    }

    @Test fun `nothing saved starts from zero`() {
        assertEquals(ResumeDecision.FromStart(0), ProgressPolicy.decide(null, null))
    }

    @Test fun `same source continues slightly earlier`() {
        assertEquals(ResumeDecision.Continue(595_000, 2), ProgressPolicy.decide(saved(here, 600_000, gen = 2), null))
    }

    @Test fun `short position is not resumed`() {
        assertEquals(ResumeDecision.FromStart(0), ProgressPolicy.decide(saved(here, 20_000), null))
    }

    @Test fun `finished source starts a new generation`() {
        assertEquals(ResumeDecision.FromStart(4), ProgressPolicy.decide(saved(here, 7_200_000, finished = true, gen = 3), null))
    }

    @Test fun `other source is offered, never applied silently`() {
        assertEquals(ResumeDecision.Offer(1_195_000, 7_200_000, 1), ProgressPolicy.decide(null, saved(there, 1_200_000, gen = 1)))
    }

    @Test fun `newer other source wins over older same source`() {
        val d = ProgressPolicy.decide(saved(here, 600_000, at = 1), saved(there, 1_200_000, at = 2))
        assertTrue(d is ResumeDecision.Offer)
    }

    @Test fun `newer same source wins over older other source`() {
        val d = ProgressPolicy.decide(saved(here, 600_000, at = 3), saved(there, 1_200_000, at = 2))
        assertEquals(ResumeDecision.Continue(595_000, 0), d)
    }

    @Test fun `finished other source is not offered`() {
        assertEquals(ResumeDecision.FromStart(1), ProgressPolicy.decide(null, saved(there, 7_200_000, finished = true)))
    }
}
