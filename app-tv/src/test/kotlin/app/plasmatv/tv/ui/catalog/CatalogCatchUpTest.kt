package app.plasmatv.tv.ui.catalog

import androidx.lifecycle.ViewModelStore
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.CatalogCapability
import app.plasmatv.core.model.media.Catalog
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.media.CatalogSort
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.Page
import app.plasmatv.core.model.media.Subgenre
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.provider.AdapterRegistry
import app.plasmatv.core.model.provider.AdapterRegistration
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.recommendations.ForYouPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Щель 3 исследования (решение владельца 2026-12-16, ДС 7.8): во время «догоняем» «Для вас» показывает
 * популярную часть без устаревшей личной (блок «Обновляем данные…» — на экране), раздел НЕ переключается
 * автоматически; после обмена первая страница пересобирается по свежей истории, раздел и фокус остаются.
 * Мутации ключевых условий ловятся здесь: автопереключение на «Популярные» — тест 1; повторный вопрос
 * личной части во время обмена — тест 1; отсутствие пересборки после обмена — тест 1.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CatalogCatchUpTest {
    private class FakeProvider : CatalogProvider {
        val discoverFilters = mutableListOf<CatalogFilter>()
        override val capabilities = CatalogCapability.entries.toSet()
        override suspend fun details(id: MediaId): MediaDetails = throw CatalogException(CatalogError.NotFound)
        override suspend fun search(query: String, page: Int) = Page<MediaSummary>(emptyList(), page, 0)
        override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> {
            discoverFilters += filter
            return Page(popular, page, 1)
        }
        override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> = emptyList()
    }

    @Test fun `during «догоняем» «Для вас» shows the popular part and after the exchange the fresh personal part returns`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            val provider = FakeProvider()
            val registry = AdapterRegistry<AppSettings, CatalogProvider>(
                listOf(AdapterRegistration(AdapterInfo("fake", "Fake")) { provider }))
            val catchingUp = MutableStateFlow(false)
            var personalCalls = 0
            val source = object : CatalogBrowseSource {
                override val useHistory = flowOf(true)
                override val recommendationsAvailable = MutableStateFlow<Boolean?>(true)
                override val catchingUp = catchingUp
                override var sessionSort: CatalogSort? = null
                override fun genreProfile() = emptyMap<String, Double>()
                override suspend fun forYouPart(catalog: Catalog<AppSettings>, filter: CatalogFilter, genreName: String?): ForYouPart {
                    personalCalls++
                    return if (catchingUp.value) ForYouPart(emptyList(), null) else ForYouPart(listOf(personal), 100)
                }
                override fun configuration(settings: AppSettings) = settings.language to ""
                override fun catalog(settings: AppSettings) = Catalog(registry, settings, "fake")
            }
            val vm = CatalogBrowseViewModel(source)
            store.put("catalog", vm)
            vm.configure(catalogSettings())
            runCurrent()
            assertEquals(CatalogSort.FOR_YOU, vm.filter.value.sort)
            assertEquals(listOf(personal), vm.pager.state.value.items)
            assertEquals(1, personalCalls)
            assertEquals(1, vm.forYouSplit.value)
            assertEquals(false, vm.catchingUp.value)

            catchingUp.value = true
            runCurrent()
            assertEquals("каталог не переключается с «Для вас» во время обмена", CatalogSort.FOR_YOU, vm.filter.value.sort)
            assertEquals(true, vm.catchingUp.value)
            assertEquals("личная часть во время обмена не спрашивается повторно", 1, personalCalls)
            assertEquals("во время обмена показывается популярная часть без устаревшей личной", popular, vm.pager.state.value.items)
            assertNull("без личной части раздел не отделяется", vm.forYouSplit.value)

            catchingUp.value = false
            runCurrent()
            assertEquals(CatalogSort.FOR_YOU, vm.filter.value.sort)
            assertEquals("после обмена первая страница пересобирается по свежей истории", 2, personalCalls)
            assertEquals(listOf(personal), vm.pager.state.value.items)
            assertEquals(1, vm.forYouSplit.value)
        } finally {
            store.clear()
            runCurrent()
            Dispatchers.resetMain()
        }
    }
}

private fun item(n: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, n), "t$n", null, null, null, emptyList(), null, Artwork(null, null))
private val personal = item(1L)
private val popular = listOf(item(10L), item(11L))

private fun catalogSettings() = AppSettings(
    tmdbKey = "", catalogAdapter = "fake", searchEndpoints = emptyMap(), lastSearchAdapter = "",
    torrServerUrl = "", torrServerUser = "", torrServerPassword = "", language = "ru-RU",
)