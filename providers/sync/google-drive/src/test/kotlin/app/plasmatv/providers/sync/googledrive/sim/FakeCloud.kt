package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.core.sync.syncJson
import app.plasmatv.providers.sync.objectstore.ObjectStorage
import app.plasmatv.providers.sync.objectstore.StoredObject
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.Serializable

internal sealed interface PutFault {
    data object None : PutFault
    data object Denied : PutFault
    data object Interrupted : PutFault
    data object LostReply : PutFault
    data class Hidden(val steps: Int) : PutFault
    data object Duplicate : PutFault
}

internal enum class Operation { LIST, GET, PUT, DELETE }

internal class FakeCloud(
    private val now: () -> Int = { 0 },
    private val fault: () -> PutFault = { PutFault.None },
    private val before: suspend (Operation, String) -> Unit = { _, _ -> },
    private val after: suspend (Operation, String) -> Unit = { _, _ -> },
    private val stored: suspend (String, ByteArray) -> Unit = { _, _ -> },
    private val note: (String) -> Unit = {},
    private val traffic: Traffic? = null,
    private val integrity: ((ByteArray) -> Integrity)? = null,
) : ObjectStorage {
    @Serializable
    data class ListedFile(val id: String, val name: String)

    @Serializable
    data class Integrity(val size: Int, val sha256: String) {
        companion object {
            fun of(bytes: ByteArray) = Integrity(bytes.size, HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes),
            ))
        }
    }

    data class PutReceipt(val id: String, val integrity: Integrity?)

    class Traffic {
        val calls = mutableMapOf<Operation, Int>()
        private var uploaded = 0L
        private var downloaded = 0L
        private var metadata = 0L
        private var putReply = 0L
        val totalBytes get() = uploaded + downloaded + metadata + putReply

        fun count(operation: Operation, bytes: Int = 0) {
            calls[operation] = calls.getOrDefault(operation, 0) + 1
            when (operation) {
                Operation.PUT -> uploaded += bytes
                Operation.GET -> downloaded += bytes
                Operation.LIST -> metadata += bytes
                Operation.DELETE -> Unit
            }
        }

        fun reset() {
            calls.clear()
            uploaded = 0
            downloaded = 0
            metadata = 0
            putReply = 0
        }

        fun countPutIntegrity(receipt: Integrity) {
            putReply += syncJson.encodeToString(receipt).encodeToByteArray().size
        }

        override fun toString() = "requests=${calls.values.sum()} $calls upload=$uploaded download=$downloaded " +
            "list=$metadata putIntegrity=$putReply total=$totalBytes"
    }
    private data class File(val info: ListedFile, val bytes: ByteArray, val visibleAt: Int)

    private var nextId = 0
    private val files = linkedMapOf<String, File>()
    val size get() = files.size

    /** Simulator observation of durable bytes, independent of client access or visibility. */
    fun storedBytes(id: String) = files[id]?.bytes?.copyOf()

    suspend fun putWithReceipt(name: String, bytes: ByteArray): PutReceipt {
        val id = put(name, bytes)
        val receipt = files[id]?.bytes?.let { integrity?.invoke(it.copyOf()) }
        if (receipt != null) traffic?.countPutIntegrity(receipt)
        return PutReceipt(id, receipt)
    }

    suspend fun listFiles(): List<ListedFile> {
        before(Operation.LIST, "")
        val result = files.values.filter { it.visibleAt <= now() }.map { it.info }
        traffic?.count(Operation.LIST, syncJson.encodeToString(result).encodeToByteArray().size)
        after(Operation.LIST, "")
        return result
    }

    override suspend fun list() = listFiles().map { it.id }
    override suspend fun listNamed() = listFiles().map { StoredObject(it.id, it.name) }

    override suspend fun get(id: String): ByteArray {
        before(Operation.GET, id)
        val bytes = files[id]?.bytes ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
        traffic?.count(Operation.GET, bytes.size)
        after(Operation.GET, id)
        return bytes.copyOf()
    }

    override suspend fun put(name: String, bytes: ByteArray): String {
        before(Operation.PUT, name)
        traffic?.count(Operation.PUT, bytes.size)
        val injected = fault()
        if (injected != PutFault.None) note("PUT $name $injected")
        when (injected) {
            PutFault.Denied -> throw SyncFailure(SyncError.QUOTA)
            PutFault.Interrupted -> throw SyncFailure(SyncError.OFFLINE)
            else -> Unit
        }
        val id = create(name, bytes, (injected as? PutFault.Hidden)?.steps ?: 0)
        if (injected == PutFault.Duplicate) create(name, bytes, 0)
        stored(name, bytes)
        after(Operation.PUT, name)
        if (injected == PutFault.LostReply) throw SyncFailure(SyncError.TIMEOUT)
        return id
    }

    private fun create(name: String, bytes: ByteArray, delay: Int): String {
        val id = "file-${++nextId}"
        files[id] = File(ListedFile(id, name), bytes.copyOf(), now() + delay)
        return id
    }

    override suspend fun delete(id: String) {
        before(Operation.DELETE, id)
        traffic?.count(Operation.DELETE)
        files.remove(id)
        after(Operation.DELETE, id)
    }
}
