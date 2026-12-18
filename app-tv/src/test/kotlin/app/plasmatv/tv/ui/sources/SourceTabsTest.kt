package app.plasmatv.tv.ui.sources

import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.tv.data.SearchEndpointSettings
import app.plasmatv.tv.ui.LoadState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SourceTabsTest {
    private val options = listOf(AdapterInfo("jacred", "JacRed"), AdapterInfo("jackett", "Jackett"))

    private val configured = mapOf(
        "jacred" to SearchEndpointSettings("https://jacred.example/", ""),
        "jackett" to SearchEndpointSettings("https://jackett.example/", ""),
    )

    @Test
    fun `a blank endpoint is excluded and a removed active endpoint falls back`() = runTest {
        val requests = mutableListOf<String>()
        val tabs = SourceTabs(this, options, {}) { id, _, _ -> requests += id; emptyList() }
        val onlyJacred = configured + ("jackett" to SearchEndpointSettings(" ", ""))
        assertEquals(listOf("jacred"), tabs.available(onlyJacred).map { it.id })
        tabs.show(onlyJacred, "jackett")
        tabs.select("jackett")
        runCurrent()
        assertEquals("jacred", tabs.tab.value?.adapterId)
        assertEquals(listOf("jacred"), requests)
        tabs.show(configured - "jacred", "jacred")
        runCurrent()
        assertEquals("jackett", tabs.tab.value?.adapterId)
        tabs.show(emptyMap(), "jackett")
        runCurrent()
        assertEquals(null, tabs.tab.value)
        assertEquals(listOf("jacred", "jackett"), requests)
    }

    @Test
    fun `only opened tabs search, and reopening a tab reuses its own result`() = runTest {
        val requests = mutableListOf<String>()
        var remembered = "jackett"
        val tabs = SourceTabs(this, options, { remembered = it }) { id, _, _ ->
            requests += id
            if (id == "jackett") throw TorrentSearchException(TorrentSearchError.NotConfigured)
            emptyList()
        }

        runCurrent()
        assertTrue(requests.isEmpty())
        tabs.show(configured, remembered)
        runCurrent()
        assertEquals(listOf("jackett"), requests)
        assertTrue(tabs.tab.value?.results is LoadState.Failed)
        tabs.select("jacred")
        runCurrent()
        assertTrue(tabs.tab.value?.results is LoadState.Content)
        assertEquals("jacred", remembered)
        tabs.select("jackett")
        assertTrue(tabs.tab.value?.results is LoadState.Failed)
        tabs.select("jacred")
        tabs.hide()
        tabs.show(configured, remembered)
        runCurrent()
        assertEquals(listOf("jackett", "jacred"), requests)

        val nextScreen = SourceTabs(this, options, {}) { id, _, _ ->
            requests += id
            emptyList()
        }
        nextScreen.show(configured, remembered)
        runCurrent()
        assertEquals("jacred", nextScreen.tab.value?.adapterId)
        assertEquals(listOf("jackett", "jacred", "jacred"), requests)
    }

    @Test
    fun `switching tabs cancels pending requests and changing an endpoint invalidates its result`() = runTest {
        val requests = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        val tabs = SourceTabs(this, options, {}) { id, _, _ ->
            requests += id
            if (id == "jacred") {
                try { awaitCancellation() } finally { cancelled += id }
            }
            emptyList()
        }

        tabs.show(configured, "jacred")
        runCurrent()
        tabs.select("jackett")
        runCurrent()
        assertEquals(listOf("jacred"), cancelled)
        assertEquals("jackett", tabs.tab.value?.adapterId)
        tabs.show(configured + ("jackett" to SearchEndpointSettings("https://example.invalid", "")), "jacred")
        runCurrent()
        assertEquals(listOf("jacred", "jackett", "jackett"), requests)
        tabs.select("jacred")
        runCurrent()
        tabs.hide()
        runCurrent()
        assertEquals(listOf("jacred", "jacred"), cancelled)
    }

    @Test
    fun `reloading an empty tab explicitly refreshes its search`() = runTest {
        val refreshes = mutableListOf<Boolean>()
        val tabs = SourceTabs(this, options, {}) { _, _, refresh ->
            refreshes += refresh
            emptyList()
        }
        tabs.show(configured, "jacred")
        runCurrent()
        tabs.reload()
        runCurrent()
        tabs.select("jackett")
        runCurrent()
        assertEquals(listOf(false, true, false), refreshes)
    }

    @Test
    fun `list after the watch pick reuses its search, a changed endpoint searches again`() = runTest {
        val requests = mutableListOf<String>()
        val endpoints = mapOf("jacred" to SearchEndpointSettings("https://jacred.example/", ""))
        val tabs = SourceTabs(this, options, {}) { id, _, _ -> requests += id; emptyList() }
        tabs.prefill("jacred", endpoints, emptyList())
        tabs.show(endpoints, "jacred")
        runCurrent()
        assertTrue(requests.isEmpty())
        assertTrue(tabs.tab.value?.results is LoadState.Content)

        val other = SourceTabs(this, options, {}) { id, _, _ -> requests += id; emptyList() }
        other.prefill("jacred", endpoints, emptyList())
        other.show(mapOf("jacred" to SearchEndpointSettings("https://other.example/", "")), "jacred")
        runCurrent()
        assertEquals(listOf("jacred"), requests)
    }
}
