package app.plasmatv.tv.ui.catalog

import androidx.lifecycle.ViewModelStore
import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.provider.AdapterRegistry
import app.plasmatv.core.model.provider.AdapterRegistration
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.recommendations.ForYouPart
import app.plasmatv.tv.ui.LoadState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SubgenreViewModelTest {
    @Test fun `a genre with subgenres shows them and a chosen one filters the grid`() = checkCatalog {
        assertNull(vm.subgenres.value)
        choose("878")
        val row = vm.subgenres.value!!
        assertEquals("878", row.genreId)
        assertEquals(listOf("Космос", "Роботы"), row.names())
        assertNull(provider.filters.last().subgenreId)
        vm.update { it.copy(subgenreId = "878-1") }
        runCurrent()
        assertEquals("878", provider.filters.last().genreId)
        assertEquals("878-1", provider.filters.last().subgenreId)
        // Choosing a subgenre does not ask for the row again.
        assertEquals(listOf("878"), provider.asked)
    }

    @Test fun `another genre or no genre drops the subgenre`() = checkCatalog {
        choose("878")
        vm.update { it.copy(subgenreId = "878-1") }
        runCurrent()
        choose("18")
        assertNull(vm.filter.value.subgenreId)
        assertNull(provider.filters.last().subgenreId)
        assertEquals("18", vm.subgenres.value!!.genreId)
        vm.update { it.copy(subgenreId = "18-1") }
        runCurrent()
        choose(null)
        assertNull(vm.filter.value.subgenreId)
        assertNull(vm.subgenres.value)
    }

    @Test fun `choosing the same genre again and other filters keep the subgenre`() = checkCatalog {
        choose("878")
        vm.update { it.copy(subgenreId = "878-2") }
        runCurrent()
        choose("878")
        vm.update { it.copy(years = YearRange.Y2010) }
        vm.update { it.resetPanel() }
        vm.chooseSort(CatalogSort.RATING)
        runCurrent()
        assertEquals("878-2", vm.filter.value.subgenreId)
        assertEquals("878-2", provider.filters.last().subgenreId)
    }

    @Test fun `another type drops genre, subgenre and the row`() = checkCatalog {
        choose("878")
        vm.update { it.copy(subgenreId = "878-1") }
        runCurrent()
        vm.update { it.copy(type = MediaType.SERIES) }
        runCurrent()
        assertNull(vm.filter.value.genreId)
        assertNull(vm.filter.value.subgenreId)
        assertNull(vm.subgenres.value)
        assertNull(provider.filters.last().subgenreId)
    }

    @Test fun `a new catalog configuration drops the subgenre and the row`() = checkCatalog {
        choose("878")
        vm.update { it.copy(subgenreId = "878-1") }
        runCurrent()
        vm.configure(catalogSettings("en-US"))
        runCurrent()
        assertNull(vm.filter.value.subgenreId)
        assertNull(vm.subgenres.value)
    }

    @Test fun `a genre without subgenres and a provider without the capability keep an empty row`() = checkCatalog {
        // Owner decision 2026-12-14 (A59-TAIL): the chosen genre reserves the row height even with an empty
        // answer, so the grid does not move when the answer arrives; «Все» alone draws no band.
        choose("99")
        val empty = vm.subgenres.value!!
        assertEquals("99", empty.genreId)
        assertEquals(emptyList<Subgenre>(), (empty.state as LoadState.Content).value)
        provider.supported = false
        provider.asked.clear()
        choose("878")
        val unasked = vm.subgenres.value!!
        assertEquals("878", unasked.genreId)
        assertEquals(emptyList<Subgenre>(), (unasked.state as LoadState.Content).value)
        assertTrue(provider.asked.isEmpty())
        choose(null)
        assertNull(vm.subgenres.value)
    }

    @Test fun `loading is visible and a late answer of the previous genre is ignored`() = checkCatalog {
        val slow = CompletableDeferred<Unit>()
        provider.gate = slow
        choose("878")
        assertEquals(LoadState.Loading, vm.subgenres.value!!.state)
        provider.gate = null
        choose("18")
        slow.complete(Unit)
        runCurrent()
        assertEquals("18", vm.subgenres.value!!.genreId)
        assertEquals(listOf("Судебные"), vm.subgenres.value!!.names())
    }

    @Test fun `a failed row is retryable and does not block the genre`() = checkCatalog {
        provider.failure = CatalogException(CatalogError.Unreachable)
        choose("878")
        assertTrue(vm.subgenres.value!!.state is LoadState.Failed)
        assertEquals("878", provider.filters.last().genreId)
        provider.failure = null
        vm.retrySubgenres()
        runCurrent()
        assertEquals(listOf("Космос", "Роботы"), vm.subgenres.value!!.names())
        // Nothing to retry once loaded.
        vm.retrySubgenres()
        runCurrent()
        assertEquals(listOf("878", "878"), provider.asked)
    }

    @Test fun `english labels are title case`() = checkCatalog(catalogSettings("en-US")) {
        choose("36")
        assertEquals(listOf("World War II", "Middle Ages (476-1453)"), vm.subgenres.value!!.names())
    }

    @Test fun `label rules`() {
        mapOf(
            "World war ii" to "World War II", "World war i" to "World War I", "Coming of age" to "Coming of Age",
            "American civil war" to "American Civil War", "Stand-up comedy" to "Stand-Up Comedy", "Romcom" to "Romcom",
            "Middle ages (476-1453)" to "Middle Ages (476-1453)",
        ).forEach { (from, to) -> assertEquals(to, subgenreLabel(from, "en-US")) }
        assertEquals("Гражданская война в США", subgenreLabel("Гражданская война в США", "ru-RU"))
    }

    private fun SubgenreRow.names() = (state as LoadState.Content).value.map { it.name }

    private class FakeProvider : CatalogProvider {
        var supported = true
        var gate: CompletableDeferred<Unit>? = null
        var failure: Exception? = null
        val asked = mutableListOf<String>()
        val filters = mutableListOf<CatalogFilter>()
        override val capabilities get() = if (supported) CatalogCapability.entries.toSet() else setOf(CatalogCapability.DISCOVER, CatalogCapability.GENRES)
        override suspend fun details(id: MediaId): MediaDetails = throw CatalogException(CatalogError.NotFound)
        override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 0)
        override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> {
            filters += filter
            return Page(emptyList(), page, 0)
        }
        override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> {
            asked += genreId
            gate?.await()
            failure?.let { throw it }
            val names = when (genreId) {
                "878" -> listOf("Космос", "Роботы")
                "18" -> listOf("Судебные")
                "36" -> listOf("World war ii", "Middle ages (476-1453)")
                else -> emptyList()
            }
            return names.mapIndexed { i, name -> Subgenre("$genreId-${i + 1}", genreId, name) }
        }
    }

    private class Fixture(val test: TestScope, val vm: CatalogBrowseViewModel, val provider: FakeProvider) {
        fun runCurrent() = test.runCurrent()
        fun choose(genreId: String?) { vm.update { it.copy(genreId = genreId) }; runCurrent() }
    }

    private fun checkCatalog(settings: AppSettings = catalogSettings(), block: Fixture.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            val provider = FakeProvider()
            val registry = AdapterRegistry<AppSettings, CatalogProvider>(
                listOf(AdapterRegistration(AdapterInfo("fake", "Fake")) { provider }))
            val source = object : CatalogBrowseSource {
                override val useHistory = flowOf(false)
                override val recommendationsAvailable = MutableStateFlow<Boolean?>(false)
                override var sessionSort: CatalogSort? = null
                override fun genreProfile() = emptyMap<String, Double>()
                override suspend fun forYouPart(catalog: Catalog<AppSettings>, filter: CatalogFilter, genreName: String?) =
                    ForYouPart(emptyList(), null)
                override fun configuration(settings: AppSettings) = settings.language to ""
                override fun catalog(settings: AppSettings) = Catalog(registry, settings, "fake")
            }
            val vm = CatalogBrowseViewModel(source)
            store.put("catalog", vm)
            vm.configure(settings)
            runCurrent()
            Fixture(this, vm, provider).block()
        } finally {
            store.clear()
            runCurrent()
            Dispatchers.resetMain()
        }
    }
}

private fun catalogSettings(language: String = "ru-RU") = AppSettings(
    tmdbKey = "", catalogAdapter = "fake", searchEndpoints = emptyMap(), lastSearchAdapter = "",
    torrServerUrl = "", torrServerUser = "", torrServerPassword = "", language = language,
)
