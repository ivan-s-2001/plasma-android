package app.plasmatv.core.model.media

import app.plasmatv.core.model.provider.AdapterRegistry

/**
 * Application catalog API bound to one configuration snapshot. Discovery uses the selected adapter.
 * Existing items retain their namespace, which is also their catalog registration ID.
 */
class Catalog<Config>(
    private val adapters: AdapterRegistry<Config, CatalogProvider>,
    private val config: Config,
    activeId: String?,
) {
    private val activeId = adapters.selected(activeId).id
    private fun active() = provider(activeId)
    private fun provider(id: String) = adapters.open(id, config)
        ?: throw CatalogException(CatalogError.NotFound)

    /** Capabilities of the selected adapter; throws [CatalogException] like other operations. */
    fun capabilities(): Set<CatalogCapability> = active().capabilities

    fun homeSections() = active().homeSections()
    suspend fun extraHomeSections() = active().extraHomeSections()
    suspend fun section(id: String, page: Int = 1) = active().section(id, page)
    suspend fun discover(filter: CatalogFilter, page: Int = 1) = active().discover(filter, page)
    suspend fun genres(type: MediaType) = active().genres(type)
    suspend fun subgenres(type: MediaType, genreId: String) = active().subgenres(type, genreId)
    suspend fun search(query: String, page: Int = 1) = active().search(query, page)
    suspend fun details(id: MediaId) = provider(id.namespace).details(id)
    suspend fun collection(collectionId: Long) = active().collection(collectionId)
    suspend fun imdbId(id: MediaId) = provider(id.namespace).imdbId(id)
    suspend fun episodes(series: MediaId, season: Int) = provider(series.namespace).episodes(series, season)

    /** A provider may offer no discovery rows for the empty search screen. */
    suspend fun searchSuggestions(page: Int) = active().searchSuggestions(page)

    fun observeSection(id: String, page: Int = 1) = active().observeSection(id, page)
    fun observeDiscover(filter: CatalogFilter, page: Int = 1) = active().observeDiscover(filter, page)
    fun observeSearch(query: String, page: Int = 1) = active().observeSearch(query, page)
    fun observeSearchSuggestions(page: Int = 1) = active().observeSearchSuggestions(page)
    fun observeDetails(id: MediaId) = provider(id.namespace).observeDetails(id)
    fun observeEpisodes(series: MediaId, season: Int) = provider(series.namespace).observeEpisodes(series, season)

    fun invalidateSection(id: String, page: Int = 1) = active().invalidateSection(id, page)
    fun invalidateDiscover(filter: CatalogFilter, page: Int = 1) = active().invalidateDiscover(filter, page)
    fun invalidateSearch(query: String, page: Int = 1) = active().invalidateSearch(query, page)
    fun invalidateSearchSuggestions(page: Int = 1) = active().invalidateSearchSuggestions(page)
    fun invalidateDetails(id: MediaId) = provider(id.namespace).invalidateDetails(id)
    fun invalidateEpisodes(series: MediaId, season: Int) = provider(series.namespace).invalidateEpisodes(series, season)
}
