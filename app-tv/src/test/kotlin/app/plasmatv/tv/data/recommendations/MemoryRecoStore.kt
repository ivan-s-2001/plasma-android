package app.plasmatv.tv.data.recommendations

/** In-memory [RecoStore] for tests. */
internal class MemoryRecoStore : RecoStore {
    val data = HashMap<String, Pair<String, Long>>()
    override suspend fun get(key: String) = data[key]
    override suspend fun put(key: String, json: String, atMs: Long) { data[key] = json to atMs }
    override suspend fun delete(key: String) { data.remove(key) }
    override suspend fun prune(prefix: String, olderThanMs: Long) { data.entries.removeAll { it.key.startsWith(prefix) && it.value.second < olderThanMs } }
    override suspend fun deleteByPrefix(prefix: String) { data.keys.removeAll { it.startsWith(prefix) } }
    override suspend fun clear() { data.clear() }
}
