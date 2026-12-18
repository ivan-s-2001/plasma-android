package app.plasmatv.tv.ui.details

import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.UserMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** A59-P1-FIX 8: the card never shows the description first and moves it when the saved position arrives. */
class DetailsGateTest {
    private val details = "details"

    @Test fun `details wait for the history read`() {
        assertEquals(LoadState.Loading, detailsShown(LoadState.Content(details), historyReady = false))
    }

    @Test fun `details show once the history is read`() {
        val content = LoadState.Content(details)
        assertSame(content, detailsShown(content, historyReady = true))
    }

    @Test fun `loading and failure are never held back`() {
        assertEquals(LoadState.Loading, detailsShown(LoadState.Loading, historyReady = false))
        val failed = LoadState.Failed(UserMessage("net"))
        assertSame(failed, detailsShown(failed, historyReady = false))
    }
}
