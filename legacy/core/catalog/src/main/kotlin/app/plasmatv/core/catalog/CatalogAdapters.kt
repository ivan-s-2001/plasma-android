package app.plasmatv.core.catalog

import app.plasmatv.core.model.media.Catalog
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.provider.AdapterRegistration
import app.plasmatv.core.model.provider.AdapterRegistry
import app.plasmatv.core.model.recommendations.CollectionSource
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext

/** One host registration; [info].id equals the namespace of all returned media IDs. */
class CatalogRegistration<Config>(
    val info: AdapterInfo,
    /** Relevant configuration inputs; equal keys share an instance. May contain secrets: never print. */
    val configKey: (Config) -> Any,
    /** Cheap, no network; throws CatalogException(NotConfigured) for missing required inputs. */
    val create: (Config) -> CatalogProvider,
)

/**
 * Per-registration instances for the current configuration, wrapped in [CachingCatalogProvider].
 * Thread-safe. Host callbacks run outside the internal lock, including cache scope acquisition.
 */
class CatalogAdapters<Config>(
    registrations: List<CatalogRegistration<Config>>,
    /** Read once per created instance; owns shared cache loads. */
    private val cacheScope: () -> CoroutineScope,
    /** Runs even on cache hits; may reject an obsolete profile with CancellationException. */
    private val checkConfig: (Config) -> Unit = {},
) {
    private class Instance(val key: Any, val raw: CatalogProvider, val cached: CachingCatalogProvider)

    private val lock = Any()
    private var generation = 0L
    private val instances = mutableMapOf<String, Instance>()
    private val byId = registrations.associateBy { it.info.id }
    private val registry = AdapterRegistry(registrations.map { r ->
        AdapterRegistration<Config, CatalogProvider>(r.info) { c -> checkNotNull(open(r.info.id, c)) }
    })

    val options: List<AdapterInfo> = registry.options

    /** Registration for [id], or the first for null/unknown. */
    fun selected(id: String?): AdapterInfo = registry.selected(id)

    /** Cached adapter, or null for unknown [id]; configuration/create failures propagate uncached. */
    fun open(id: String, config: Config): CatalogProvider? = instance(id, config)?.cached

    /** The same undecorated instance used by [open], for consumers maintaining their own cache. */
    fun raw(id: String, config: Config): CatalogProvider? = instance(id, config)?.raw

    /**
     * Reads [MediaDetails] through the shared cache with a freshness ceiling [maxAgeMs] (used by Airing).
     * Shares in-flight and fresh cached details with foreground screens while ensuring expired data is refreshed.
     */
    suspend fun freshDetails(id: String, config: Config, media: MediaId, maxAgeMs: Long): MediaDetails? =
        instance(id, config)?.cached?.details(media, maxAgeMs)

    /**
     * Related-titles source that reuses cached or in-flight [MediaDetails.recommendations] when non-empty,
     * falling back to the light raw endpoint under the background concurrency gate otherwise.
     */
    fun relatedSource(id: String, config: Config): RelatedTitlesSource? {
        val inst = instance(id, config) ?: return null
        val raw = inst.raw as? RelatedTitlesSource ?: return null
        return RelatedTitlesSource { media ->
            val fromDetails = withContext(BackgroundCatalogLoad) { inst.cached.peekOrJoinDetails(media) }
                ?.recommendations?.takeIf { it.isNotEmpty() }
            fromDetails ?: inst.cached.runBackground { raw.related(media) }
        }
    }

    /**
     * Collection source whose [CollectionSource.collectionIdOf] reuses cached/in-flight [MediaDetails] when present
     * (falling back to the light raw endpoint under the background gate), and whose [CollectionSource.partsOf]
     * shares the cached collection fetch with [open] (`details`).
     */
    fun collectionSource(id: String, config: Config): CollectionSource? {
        val inst = instance(id, config) ?: return null
        val raw = inst.raw as? CollectionSource ?: return null
        return object : CollectionSource {
            override suspend fun collectionIdOf(id: MediaId): Long? {
                val cached = withContext(BackgroundCatalogLoad) { inst.cached.peekOrJoinDetails(id) }
                if (cached != null) return cached.collection?.id
                return inst.cached.runBackground { raw.collectionIdOf(id) }
            }
            override suspend fun partsOf(collectionId: Long): List<MediaId> =
                withContext(BackgroundCatalogLoad) { inst.cached.collection(collectionId).parts.map { it.id } }
        }
    }

    fun catalog(config: Config, activeId: String?): Catalog<Config> = Catalog(registry, config, activeId)

    /** Drop all instances and invalidate their caches so late writes cannot repopulate them. */
    fun reset() {
        val dropped = synchronized(lock) {
            generation++
            instances.values.toList().also { instances.clear() }
        }
        dropped.forEach { it.cached.invalidateAll() }
    }

    private fun instance(id: String, config: Config): Instance? {
        val registration = byId[id] ?: return null
        checkConfig(config)
        val key = registration.configKey(config)
        val started = synchronized(lock) {
            instances[id]?.takeIf { it.key == key }?.let { return it }
            generation
        }
        val raw = registration.create(config)
        val created = Instance(key, raw, CachingCatalogProvider(raw, cacheScope()))
        var replaced: Instance? = null
        val chosen = synchronized(lock) {
            if (started != generation) created
            else instances[id]?.takeIf { it.key == key } ?: created.also {
                replaced = instances.put(id, it)
            }
        }
        replaced?.cached?.invalidateAll()
        return chosen
    }
}
