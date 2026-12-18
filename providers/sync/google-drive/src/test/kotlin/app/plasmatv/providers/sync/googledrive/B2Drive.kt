package app.plasmatv.providers.sync.googledrive

import app.plasmatv.providers.sync.googledrive.sim.FakeCloud
import app.plasmatv.providers.sync.objectstore.CloudFolderDestination
import app.plasmatv.providers.sync.objectstore.ObjectStorage
import app.plasmatv.providers.sync.objectstore.StoredObject

/** In-memory file storage of one cloud account: B2 destinations over the same namespaces see the same data. */
internal class B2Drive {
    val spaces = mutableMapOf<String, FakeCloud>()
    /** Downloads per namespace and object; the read-back of a checked upload is not a download. */
    val downloads = mutableMapOf<String, MutableMap<String, Int>>()

    fun space(namespace: String): ObjectStorage {
        val inner = spaces.getOrPut(namespace) { FakeCloud() }
        return object : ObjectStorage {
            override suspend fun list() = inner.list()
            override suspend fun listNamed(): List<StoredObject> = inner.listNamed()
            override suspend fun get(id: String): ByteArray {
                val counts = downloads.getOrPut(namespace) { mutableMapOf() }
                counts[id] = (counts[id] ?: 0) + 1
                return inner.get(id)
            }
            override suspend fun put(name: String, bytes: ByteArray) = inner.put(name, bytes)
            override suspend fun putChecked(name: String, bytes: ByteArray) = inner.putChecked(name, bytes)
            override suspend fun delete(id: String) = inner.delete(id)
        }
    }

    fun destination() = CloudFolderDestination(::space, {})
    /** Published head records of the B2 pointer namespace. */
    suspend fun headCount() = spaces["b2-heads"]?.list()?.size ?: 0
    /** Every stored object of every namespace: a discarded staging leaves nothing behind. */
    suspend fun objectCount() = spaces.values.sumOf { it.list().size }
}
