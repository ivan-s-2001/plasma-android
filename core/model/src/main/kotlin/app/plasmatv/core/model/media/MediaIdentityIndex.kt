package app.plasmatv.core.model.media

/**
 * Locally verified provider identity observations. Only exact IMDb + media type can join namespaces.
 * No title/year or cached search alias is identity. Conflicting observations are retained to
 * quarantine ambiguous groups instead of silently reassigning user history to a different title.
 */
data class MediaIdentityIndex(val observations: Map<String, Set<String>> = emptyMap()) {
    private val groups: Map<MediaId, Set<MediaId>> = buildMap {
        val records = observations.mapNotNull { (key, values) ->
            MediaId.parse(key)?.takeIf { it.namespace in supported }?.let { it to values.mapNotNull(::verifiedImdbId).toSet() }
        }
        val uncertain = records.filter { it.second.size > 1 }
            .flatMap { (id, ids) -> ids.map { id.type to it } }.toSet()
        records.filter { it.second.size == 1 }.groupBy { (id, values) -> id.type to values.single() }
            .forEach { (key, rows) ->
                val ids = rows.map { it.first }.toSet()
                if (key !in uncertain && ids.size > 1 && ids.map { it.namespace }.distinct().size == ids.size)
                    ids.forEach { id -> put(id, ids) }
            }
    }

    fun observe(id: MediaId, imdbId: String?): MediaIdentityIndex {
        val imdb = verifiedImdbId(imdbId) ?: return this
        if (id.namespace !in supported) return this
        val existing = observations[id.key].orEmpty()
        if (imdb in existing) return this
        return MediaIdentityIndex(observations + (id.key to (existing + imdb)))
    }

    fun observePair(first: MediaId, firstImdb: String?, second: MediaId, secondImdb: String?): MediaIdentityIndex {
        if (first.type != second.type || first.namespace == second.namespace ||
            first.namespace !in supported || second.namespace !in supported ||
            verifiedImdbId(firstImdb) == null || firstImdb != secondImdb) return this
        return observe(first, firstImdb).observe(second, secondImdb)
    }

    val hasAliases: Boolean get() = groups.isNotEmpty()

    fun aliases(id: MediaId): Set<MediaId> = groups[id] ?: setOf(id)

    /** Prefer the normal TMDB navigation ID; raw history/provider IDs are not rewritten. */
    fun canonical(id: MediaId): MediaId = aliases(id).firstOrNull { it.namespace == MediaId.TMDB } ?: id

    /** Prefer the original provider when configured; a verified counterpart is the title-only fallback. */
    fun navigation(id: MediaId, configured: Set<String>): MediaId =
        id.takeIf { it.namespace in configured } ?: aliases(id).firstOrNull { it.namespace in configured } ?: id

    /** Exact IMDb does not certify provider-specific season/episode numbering. */
    fun aliasesForEntity(key: String): Set<String> {
        val id = MediaId.parse(key) ?: return setOf(key)
        return aliases(id).mapTo(linkedSetOf()) { it.key }
    }

    /** Only for a read with the very same torrent file source key; never for marks or other releases. */
    fun aliasesForExactFile(key: String): Set<String> {
        val prefix = if (key.startsWith("file:")) "file:" else ""
        val entity = key.removePrefix(prefix)
        val id = MediaId.parse(entity.substringBefore('/')) ?: return setOf(key)
        val suffix = entity.substringAfter('/', "").let { if (it.isEmpty()) "" else "/$it" }
        return aliases(id).mapTo(linkedSetOf()) { prefix + it.key + suffix }
    }

    fun canonicalEntity(key: String): String = MediaId.parse(key)?.let { canonical(it).key } ?: key

    companion object {
        private val supported = setOf(MediaId.TMDB, MediaId.KINOPOISK)
    }
}
