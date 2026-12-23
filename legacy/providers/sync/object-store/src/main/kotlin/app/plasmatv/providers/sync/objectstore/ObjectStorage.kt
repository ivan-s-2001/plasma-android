package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure

/** An immutable upload collided with an object whose bytes differ. */
class ObjectWriteConflict : SyncFailure(SyncError.INVALID_DATA)

val OBJECT_ID = Regex("[a-zA-Z0-9_!-]{1,200}")

data class StoredObject(val id: String, val name: String)

/** One namespace of immutable objects in a provider's file storage. */
interface ObjectStorage {
    /** Oldest first, by the storage service's own creation time. The list is complete or the call fails. */
    suspend fun list(): List<String>
    suspend fun listNamed(): List<StoredObject> = list().map { StoredObject(it, it) }
    suspend fun get(id: String): ByteArray
    /** Creates an immutable object. A transport retry may return the confirmed ID of the same upload. */
    suspend fun put(name: String, bytes: ByteArray): String
    /** Confirms the uploaded content by reading it back or comparing a checksum returned by the provider. */
    suspend fun putChecked(name: String, bytes: ByteArray): String {
        val id = put(name, bytes)
        if (!get(id).contentEquals(bytes)) throw SyncFailure(SyncError.INVALID_DATA)
        return id
    }

    /** Removes the object; a missing object counts as removed (a superseded generation may be
     * cleaned up more than once, and another device may have removed it first). */
    suspend fun delete(id: String)
}

/** A 409 alone says only that the address exists. */
suspend fun confirmExistingUpload(id: String, bytes: ByteArray, download: suspend (String) -> ByteArray): String {
    if (!download(id).contentEquals(bytes)) throw ObjectWriteConflict()
    return id
}
