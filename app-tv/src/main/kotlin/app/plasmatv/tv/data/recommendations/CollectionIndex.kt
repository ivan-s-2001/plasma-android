package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
private data class StoredCollections(val of: Map<String, Long> = emptyMap(), val expanded: List<Long> = emptyList())

/**
 * Which collection (franchise) a movie belongs to, learned once and kept on the device for good
 * (docs/29-recommendations.md, «Коллекции»). A film without a collection is remembered too, so it is never asked again.
 * Filled from three sources: the card details the app loads anyway ([noteDetails]), and [CollectionResolver] in the
 * background. Only the positive answers reach the engine ([collectionOf]).
 */
class CollectionIndex internal constructor(private val store: RecoStore, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val of = LinkedHashMap<String, Long>()
    private val expanded = LinkedHashSet<Long>()
    @Volatile private var dirty = false

    /** Number of known films (with or without a collection) and of collections whose parts are known. */
    val size: Int get() = synchronized(this) { of.size }
    val collections: Int get() = synchronized(this) { of.values.filter { it > 0 }.toSet().size }

    suspend fun load() {
        val text = store.get(KEY)?.first ?: return
        val stored = try { json.decodeFromString(StoredCollections.serializer(), text) } catch (_: SerializationException) { return } catch (_: IllegalArgumentException) { return }
        synchronized(this) { of.putAll(stored.of); expanded.addAll(stored.expanded) }
    }

    suspend fun save() {
        val snapshot = synchronized(this) {
            if (!dirty) return
            dirty = false
            // Oldest entries go first when the index grows past its cap.
            while (of.size > MAX_ENTRIES) of.remove(of.keys.first())
            StoredCollections(LinkedHashMap(of), expanded.toList())
        }
        store.put(KEY, json.encodeToString(StoredCollections.serializer(), snapshot), clock())
    }

    /** The collection id, or null when there is none or it is not known yet. */
    fun collectionOf(id: MediaId): Long? = synchronized(this) { of[id.key]?.takeIf { it > 0 } }

    /** Whether the answer for [id] (a collection or «none») is known. */
    fun isKnown(id: MediaId): Boolean = synchronized(this) { id.key in of }

    fun isExpanded(collectionId: Long): Boolean = synchronized(this) { collectionId in expanded }

    fun recordNone(id: MediaId) = put(id, 0)
    fun recordMember(id: MediaId, collectionId: Long) = put(id, collectionId)

    /** All parts of [collectionId] are known: every one of them is a member. */
    fun recordParts(collectionId: Long, parts: Collection<MediaId>) {
        synchronized(this) {
            parts.forEach { of[it.key] = collectionId }
            if (parts.isNotEmpty()) expanded += collectionId
            dirty = true
        }
    }

    /** Card details loaded for another reason: a movie's collection and all its parts cost no request here. */
    fun noteDetails(d: MediaDetails) {
        if (d.id.type != MediaType.MOVIE) return
        val collection = d.collection
        if (collection == null) { recordNone(d.id); return }
        recordMember(d.id, collection.id)
        recordParts(collection.id, collection.parts.map { it.id })
    }

    private fun put(id: MediaId, collectionId: Long) = synchronized(this) {
        if (of[id.key] != collectionId) { of[id.key] = collectionId; dirty = true }
    }

    companion object {
        const val KEY = "collections"
        const val MAX_ENTRIES = 6_000
    }
}
