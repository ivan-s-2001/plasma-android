package app.plasmatv.tv.data.home

import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.Page
import app.plasmatv.tv.data.recommendations.RecoStore
import app.plasmatv.tv.data.recommendations.StoredTitle
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** A first page of a home row as it was kept on the device. */
class StoredPage(val items: List<MediaSummary>, val totalPages: Int, val savedAtMs: Long)

/** Where the home screen keeps the first page of each row, so a cold start shows cards before the network answers. */
interface FirstPageCache {
    suspend fun read(sectionId: String): StoredPage?
    suspend fun write(sectionId: String, page: Page<MediaSummary>)
}

@Serializable
internal data class StoredFirstPage(val version: Int, val totalPages: Int, val items: List<StoredTitle>)

/**
 * [FirstPageCache] over the device-only key/value table `reco_cache` (docs/29, docs/14: not part of the sync journal),
 * under the pseudo-profile of the catalog: the lists are the same for every profile.
 * [scopeKey] names everything the answer depends on — adapter, catalog language and region — so a row of another
 * language is never shown (docs/18, 8.1). Titles are stored with TMDB image paths, not full URLs ([StoredTitle]),
 * so a changed image proxy does not matter.
 */
class HomePageCache(
    private val store: RecoStore,
    private val scopeKey: String,
    /** Where the pages are encoded and decoded: tens of cards of JSON are not the work of the main thread. */
    private val work: CoroutineContext = Dispatchers.Default,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : FirstPageCache {
    private fun key(sectionId: String) = "$PREFIX$scopeKey:$sectionId"

    override suspend fun read(sectionId: String): StoredPage? = withContext(work) {
        val (text, savedAtMs) = store.get(key(sectionId)) ?: return@withContext null
        val stored = try { json.decodeFromString(StoredFirstPage.serializer(), text) }
            catch (_: SerializationException) { return@withContext null } catch (_: IllegalArgumentException) { return@withContext null }
        if (stored.version != VERSION) return@withContext null
        StoredPage(stored.items.mapNotNull { it.toSummary() }, stored.totalPages, savedAtMs)
    }

    /** A page that came from an expired in-memory copy is not worth keeping: it is not newer than what is stored. */
    override suspend fun write(sectionId: String, page: Page<MediaSummary>) {
        if (page.refreshError != null || page.partialError != null || page.items.isEmpty()) return
        withContext(work) {
            val text = json.encodeToString(StoredFirstPage.serializer(), StoredFirstPage(VERSION, page.totalPages, page.items.map(StoredTitle::of)))
            store.put(key(sectionId), text, nowMs())
        }
    }

    /** Pages nobody can show any more (older than the longest age the screen accepts), of every language. */
    suspend fun pruneOld(maxAgeMs: Long) = store.prune(PREFIX, nowMs() - maxAgeMs)

    companion object {
        const val PREFIX = "home-page:"
        private const val VERSION = 1
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    }
}

/** Pseudo-profile of catalog answers in the profile-keyed cache table: lists and genre names are the same for everyone. */
const val CATALOG_CACHE_PROFILE = "catalog"

/** [app.plasmatv.providers.catalog.tmdb.TmdbGenreStore] over the same table; [key] holds the catalog language. */
class RoomGenreStore(private val store: RecoStore, private val key: String) : app.plasmatv.providers.catalog.tmdb.TmdbGenreStore {
    override suspend fun read() = store.get(key)
    override suspend fun write(json: String, atMs: Long) = store.put(key, json, atMs)
}
