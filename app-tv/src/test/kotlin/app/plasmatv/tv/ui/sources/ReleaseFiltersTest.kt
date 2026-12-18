package app.plasmatv.tv.ui.sources

import app.plasmatv.core.model.source.*
import app.plasmatv.tv.ui.sources.ReleaseFilterField.*
import java.time.Instant
import app.plasmatv.tv.ui.TestStrings
import org.junit.Assert.*
import org.junit.Test

class ReleaseFiltersTest {
    private val hash = InfoHash.parse("0123456789abcdef0123456789abcdef01234567")!!
    private val pack = SourceCandidate(
        ProviderId("test"), hash.hex, "Under the Dome (2013) S01-S03 [QxR]", listOf("Knaben"),
        TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash),
        null, 9_771_000_000L, 41, 2, Instant.EPOCH, null,
        Detected(VideoResolution.FULL_HD, AttributeSource.TITLE), setOf(DynamicRange.HDR), AttributeSource.TITLE,
        Detected(VideoCodec.HEVC, AttributeSource.TITLE), listOf("Пифагор", "ПМ"), listOf("rus"),
        setOf(1), setOf(ReleaseKind.SERIES), null,
    )

    @Test
    fun `provider metadata and title span populate options`() {
        val presentation = releasePresentation(pack, null, TestStrings.ru)
        val facets = releaseFacets(pack, presentation, TestStrings.ru)
        val choices = releaseFilterChoices(listOf(ReleaseFilterResult(presentation, facets)))
        assertEquals(listOf("1", "2", "3"), choices[SEASON])
        assertEquals(listOf("2013"), choices[YEAR])
        assertEquals(listOf("1080"), choices[QUALITY])
        assertEquals(listOf("HDR", "HEVC"), choices[VIDEO])
        assertEquals(listOf("Сериал"), choices[TYPE])
        assertTrue("Пифагор" in choices.getValue(VOICE))
    }

    @Test
    fun `text and facets combine with size and can be cleared separately`() {
        val facets = releaseFacets(pack, releasePresentation(pack, null, TestStrings.ru), TestStrings.ru)
        val filter = ReleaseFilters().with(SEASON, "2").with(VOICE, "Пифагор").with(TRACKER, "Knaben")
            .with(INCLUDE, "  qxr  ").with(EXCLUDE, "trailer").with(SIZE, "15")
        assertTrue(filter.matches(pack, facets))
        assertFalse(filter.with(EXCLUDE, " QXR ").matches(pack, facets))
        assertFalse(filter.with(SIZE, "5").matches(pack, facets))
        assertFalse(filter.matches(pack.copy(sizeBytes = null), facets))
        assertTrue(filter.with(SIZE, null).matches(pack.copy(sizeBytes = null), facets))
        assertNull(filter.with(INCLUDE, "   ")[INCLUDE])
    }

    @Test
    fun `episode span is not a season span and unknown video is not SDR`() {
        val season = pack.copy(title = "Под куполом (1 сезон: 1–13 серии из 13) / 2013 / WEB-DL",
            dynamicRangeSource = null, dynamicRange = emptySet(), videoCodec = null)
        val facets = releaseFacets(season, releasePresentation(season, null, TestStrings.ru), TestStrings.ru)
        assertEquals(setOf("1"), facets[SEASON])
        assertEquals(setOf("2013"), facets[YEAR])
        assertTrue(facets.getValue(VIDEO).isEmpty())
        assertFalse(ReleaseFilters().with(VIDEO, "SDR").matches(season, facets))
    }
}
