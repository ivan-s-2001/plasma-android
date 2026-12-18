package app.plasmatv.tv.ui.sources

import app.plasmatv.core.model.source.*
import app.plasmatv.design.PlasmaSize
import app.plasmatv.tv.ui.LoadState
import org.junit.Assert.assertEquals
import org.junit.Test

/** A59-P1 L2: the search banner must not push the list when it comes and goes. */
class SearchNoticePlacementTest {
    private val jac = SearchServer(SearchServerId("a"), "jac.red", "https://jac.red", SearchServerType.JACRED, true, SearchServerGroup.A, true, 0)
    private val other = jac.copy(id = SearchServerId("b"), name = "jac-red.ru")
    private val failure = ServerFailure(other, SearchFailureReason.Timeout)

    @Test fun `first server being asked puts the banner over the skeleton, not in the flow`() {
        val trying = SearchState.Trying(jac, 1, 2, emptyList())
        assertEquals(NoticePlacement.Overlay, searchNoticePlacement(trying, results = LoadState.Loading, fallbackShown = false))
    }

    @Test fun `after a failed server the banner still covers the skeleton, the list never gets a row above it`() {
        val trying = SearchState.Trying(jac, 2, 2, listOf(failure))
        assertEquals(NoticePlacement.Overlay, searchNoticePlacement(trying, results = LoadState.Loading, fallbackShown = false))
    }

    @Test fun `fallback notice with results is not in the flow, the header carries it`() {
        val results = SearchState.Results(jac, emptyList(), 380, failure)
        assertEquals(NoticePlacement.None, searchNoticePlacement(results, results = LoadState.Content(emptyList<SourceCandidate>()), fallbackShown = true))
        assertEquals(NoticePlacement.None, searchNoticePlacement(results, results = LoadState.Content(emptyList<SourceCandidate>()), fallbackShown = false))
    }

    private val en = ReleaseHeaderText(
        found = { n, server, ms -> "Found $n · $server · $ms ms" }, cached = { "Found $it" }, failed = { "$it did not answer" })
    private val ru = ReleaseHeaderText(
        found = { n, server, ms -> "Найдено $n · $server · $ms мс" }, cached = { "Найдено $it" }, failed = { "$it не ответил" })

    @Test fun `the header line keeps one line for every state of the search, in both languages`() {
        val results = SearchState.Results(jac, emptyList(), 380, failure)
        assertEquals("jac-red.ru не ответил · Найдено 0 · jac.red · 380 мс", releaseHeaderLine(results, cached = null, ru))
        assertEquals("jac-red.ru did not answer · Found 0 · jac.red · 380 ms", releaseHeaderLine(results, cached = null, en))
        assertEquals("Found 7", releaseHeaderLine(null, cached = 7, en))
        assertEquals(null, releaseHeaderLine(null, cached = null, en))
    }

    @Test fun `no banner without a search in progress`() {
        assertEquals(NoticePlacement.None, searchNoticePlacement(null, results = LoadState.Loading, fallbackShown = false))
        val trying = SearchState.Trying(jac, 1, 2, emptyList())
        // The list already shows rows of the cache while the answer is refreshed: nothing to cover.
        assertEquals(NoticePlacement.None, searchNoticePlacement(trying, results = LoadState.Content(emptyList<SourceCandidate>()), fallbackShown = false))
    }

    private val longName = "очень-длинное-имя-пользовательского-сервера-поиска.example.org"

    @Test fun `a long name of the server that did not answer is clipped in the line and the chip, in both languages`() {
        val long = failure.copy(server = other.copy(name = longName))
        val results = SearchState.Results(jac, emptyList(), 380, long)
        for ((text, tail) in listOf(ru to "не ответил", en to "did not answer")) {
            val line = releaseHeaderLine(results, cached = null, text)!!
            val clipped = clipServerName(longName)
            assertEquals("the failed server is named by its clipped name", true, line.contains("$clipped $tail"))
            assertEquals(true, clipped.length <= SERVER_NAME_MAX && clipped.endsWith("…"))
            assertEquals(false, line.contains(longName))
            assertEquals("the failure is read first, the chips leave room for the start of the line only", true, line.startsWith("$clipped $tail"))
        }
        assertEquals("jac-red.ru", clipServerName("jac-red.ru"))
    }

    @Test fun `chips of the header leave the title column its room at the longest label`() {
        // 960 dp screen less ContentStart (112) and SafeEnd (48); «Раздачи» (headlineLarge) takes up to 140 dp;
        // the «С · Э» label up to 64 dp; four gaps of 16 dp.
        val row = 960f - 112f - 48f
        val left = row - 140f - 64f - 4 * 16f - PlasmaSize.NoticeChipMax.value - PlasmaSize.SourceChipMax.value
        assertEquals("the column of the two lines keeps at least ${PlasmaSize.HeaderColumnMin.value} dp", true, left >= PlasmaSize.HeaderColumnMin.value)
    }
}
