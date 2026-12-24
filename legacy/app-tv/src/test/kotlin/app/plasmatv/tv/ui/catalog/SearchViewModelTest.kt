package app.plasmatv.tv.ui.catalog

import androidx.lifecycle.ViewModelStore
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.Page
import app.plasmatv.tv.data.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    @Test fun `starts the latest search 400 ms after the latest edit`() = checkSearch {
        vm.setQuery("ин")
        elapse(399)
        assertEquals(listOf(""), searched)
        vm.setQuery("интер")
        elapse(399)
        assertEquals(listOf(""), searched)
        elapse(1)
        assertEquals(listOf("", "интер"), searched)
    }

    @Test fun `history and voice can submit without waiting for debounce`() = checkSearch {
        vm.setQuery("ин")
        vm.setQuery("Интерстеллар", now = true)
        runCurrent()
        assertEquals(listOf("", "Интерстеллар"), searched)
        elapse(400)
        assertEquals(listOf("", "Интерстеллар"), searched)
    }

    @Test fun `history is visible only with an empty field and clears immediately`() = checkSearch {
        settings.value = searchSettings().copy(recentSearches = listOf("Дюна", "дюна", "Сёгун") + (1..10).map { "Запрос $it" })
        runCurrent()
        assertEquals(listOf("Дюна", "Сёгун") + (1..6).map { "Запрос $it" }, visible)
        vm.setQuery("д")
        runCurrent()
        assertTrue(visible.isEmpty())
        vm.setQuery("")
        runCurrent()
        assertEquals(8, visible.size)
        vm.clearRecents()
        runCurrent()
        assertTrue(visible.isEmpty())
        assertTrue(settings.value.recentSearches.isEmpty())
    }

    @Test fun `history records after two seconds of unchanged text and moves duplicates to front`() = checkSearch {
        settings.value = searchSettings().copy(recentSearches = (1..8).map { "Запрос $it" })
        vm.setQuery("ду")
        elapse(1_999)
        assertEquals("Запрос 1", settings.value.recentSearches.first())
        vm.setQuery("запрос 3")
        elapse(1_999)
        assertEquals("Запрос 1", settings.value.recentSearches.first())
        elapse(1)
        assertEquals(listOf("запрос 3", "Запрос 1", "Запрос 2") + (4..8).map { "Запрос $it" }, settings.value.recentSearches)
        vm.setQuery("Дюна")
        elapse(2_000)
        assertEquals(listOf("Дюна", "запрос 3", "Запрос 1", "Запрос 2") + (4..7).map { "Запрос $it" }, settings.value.recentSearches)
    }

    @Test fun `opening a result records its query before the idle timeout`() = checkSearch {
        vm.setQuery("Сёгун")
        elapse(400)
        vm.recordResult("tmdb:tv:42")
        runCurrent()
        assertEquals(listOf("Сёгун"), settings.value.recentSearches)
        assertEquals("tmdb:tv:42", vm.openedId)
        vm.clearRecents()
        elapse(2_000)
        assertTrue(settings.value.recentSearches.isEmpty())
    }

    @Test fun `offers layout correction only for a convertible query`() = checkSearch {
        assertEquals("интерстеллар", switchLayout("bynthcntkkfh"))
        assertEquals("interstellar 2014", switchLayout("штеукыеуддфк 2014"))
        assertNull(switchLayout("Дюна 2"))
        assertNull(switchLayout("aбв"))
        assertNull(switchLayout("12"))
    }

    private fun checkSearch(block: Fixture.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            Fixture(this, store).apply(block)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    private class Fixture(private val scope: TestScope, store: ViewModelStore) {
        val searched = mutableListOf<String>()
        val settings = MutableStateFlow(searchSettings())
        var visible = emptyList<String>()
        val vm = SearchViewModel(settings, { "" to "" }, {
            { query, page ->
                searched += query
                Page<MediaSummary>(emptyList(), page, 1)
            }
        }, { edit -> settings.update { it.copy(recentSearches = edit(it.recentSearches)) } })

        init {
            store.put("search", vm)
            scope.backgroundScope.launch { vm.recents.collect { visible = it } }
            vm.configure(settings.value)
            runCurrent()
        }

        fun runCurrent() = scope.runCurrent()
        fun elapse(ms: Long) {
            scope.advanceTimeBy(ms)
            runCurrent()
        }
    }
}

private fun searchSettings() = AppSettings(
    tmdbKey = "", catalogAdapter = "", searchEndpoints = emptyMap(), lastSearchAdapter = "",
    torrServerUrl = "", torrServerUser = "", torrServerPassword = "",
)
