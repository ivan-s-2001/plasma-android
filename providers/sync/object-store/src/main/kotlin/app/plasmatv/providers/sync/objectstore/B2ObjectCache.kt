package app.plasmatv.providers.sync.objectstore

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Persistent cache for immutable B2 cloud objects (publications and heads).
 * Scoped to one provider and one credential (account login); namespaces isolate groups and heads.
 * Every read verifies SHA-256 integrity before returning bytes; callers still validate payload structure.
 */
interface B2ObjectCache {
    suspend fun get(namespace: String, fileId: String): ByteArray?
    suspend fun put(namespace: String, fileId: String, bytes: ByteArray)
    suspend fun remove(namespace: String, fileId: String)
    suspend fun retain(namespace: String, validIds: Set<String>)
    suspend fun clear()

    object Disabled : B2ObjectCache {
        override suspend fun get(namespace: String, fileId: String): ByteArray? = null
        override suspend fun put(namespace: String, fileId: String, bytes: ByteArray) = Unit
        override suspend fun remove(namespace: String, fileId: String) = Unit
        override suspend fun retain(namespace: String, validIds: Set<String>) = Unit
        override suspend fun clear() = Unit
    }
}

/**
 * Disk-backed [B2ObjectCache] store rooted in an app-private non-backed-up cache directory.
 *
 * Layout: `<rootDir>/<provider>/<sha256(credentialId)>/<sha256(namespace)>/<sha256(fileId)>.bin`.
 * Shared across Google Drive, OneDrive and Yandex Disk with a single total size cap ([maxBytes]).
 */
class B2CacheStore(
    private val rootDir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Mutex()

    fun forCredential(providerId: String, credentialId: String): B2ObjectCache {
        val providerDir = File(rootDir, safeSegment(providerId))
        val credentialDir = File(providerDir, sha256Hex(credentialId))
        return ScopedFileCache(credentialDir)
    }

    suspend fun clearProvider(providerId: String) {
        withContext(ioDispatcher) {
            lock.withLock {
                runCatching { File(rootDir, safeSegment(providerId)).deleteRecursively() }
            }
        }
    }

    private inner class ScopedFileCache(private val credentialDir: File) : B2ObjectCache {
        private fun namespaceDir(namespace: String) = File(credentialDir, sha256Hex(namespace))

        private fun entryFile(namespace: String, fileId: String) =
            File(namespaceDir(namespace), "${sha256Hex(fileId)}$ENTRY_EXT")

        override suspend fun get(namespace: String, fileId: String): ByteArray? = withContext(ioDispatcher) {
            val file = entryFile(namespace, fileId)
            val raw = try {
                if (!file.isFile) return@withContext null
                file.readBytes()
            } catch (_: IOException) {
                return@withContext null
            }
            val payload = decodeEntry(raw, fileId)
            if (payload == null) {
                lock.withLock { runCatching { file.delete() } }
                return@withContext null
            }
            runCatching { file.setLastModified(System.currentTimeMillis()) }
            payload
        }

        override suspend fun put(namespace: String, fileId: String, bytes: ByteArray) {
            withContext(ioDispatcher) {
                val encoded = encodeEntry(fileId, bytes)
                if (encoded.size.toLong() > maxBytes) return@withContext
                lock.withLock {
                    try {
                        val dir = namespaceDir(namespace)
                        if (!dir.exists() && !dir.mkdirs()) return@withLock
                        val target = File(dir, "${sha256Hex(fileId)}$ENTRY_EXT")
                        val temp = File(dir, ".${target.name}.${UUID.randomUUID()}.tmp")
                        try {
                            temp.writeBytes(encoded)
                            moveAtomically(temp, target)
                        } catch (_: IOException) {
                            runCatching { temp.delete() }
                            return@withLock
                        }
                        enforceLimitLocked(protectedFile = target)
                    } catch (_: IOException) {
                        // Cache is best-effort: disk errors never fail sync.
                    }
                }
            }
        }

        override suspend fun remove(namespace: String, fileId: String) {
            withContext(ioDispatcher) {
                lock.withLock {
                    runCatching { entryFile(namespace, fileId).delete() }
                }
            }
        }

        override suspend fun retain(namespace: String, validIds: Set<String>) {
            withContext(ioDispatcher) {
                val validNames = validIds.mapTo(HashSet(validIds.size * 2 + 1)) { "${sha256Hex(it)}$ENTRY_EXT" }
                lock.withLock {
                    val dir = namespaceDir(namespace)
                    val files = dir.listFiles() ?: return@withLock
                    for (file in files) {
                        if (file.isFile && file.name !in validNames) {
                            runCatching { file.delete() }
                        }
                    }
                }
            }
        }

        override suspend fun clear() {
            withContext(ioDispatcher) {
                lock.withLock {
                    runCatching { credentialDir.deleteRecursively() }
                }
            }
        }
    }

    private fun enforceLimitLocked(protectedFile: File) {
        val entries = mutableListOf<File>()
        collectEntries(rootDir, entries)
        var total = entries.sumOf { it.length() }
        if (total <= maxBytes) return
        val protectedPath = runCatching { protectedFile.canonicalPath }.getOrElse { protectedFile.absolutePath }
        val candidates = entries
            .filter { file ->
                val path = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                path != protectedPath
            }
            .sortedBy { it.lastModified() }
        for (file in candidates) {
            if (total <= maxBytes) break
            val size = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                total -= size
            }
        }
    }

    private fun collectEntries(dir: File, out: MutableList<File>) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                collectEntries(child, out)
            } else if (child.isFile && child.name.endsWith(ENTRY_EXT)) {
                out += child
            }
        }
    }

    companion object {
        /**
         * 32 MiB shared disk budget across B2 cloud providers (Google Drive, OneDrive, Yandex Disk).
         * A typical TV library snapshot compresses to ~100-300 KiB and deltas to ~1-5 KiB, so 4 TVs
         * across 3 clouds take ~3-4 MiB; 32 MiB leaves ample headroom even for large multi-part
         * snapshots (uncompressed cap is 32 MiB) without pressuring 8 GB Android TV flash storage.
         */
        const val DEFAULT_MAX_BYTES: Long = 32L * 1024 * 1024

        private val MAGIC = byteArrayOf('P'.code.toByte(), 'B'.code.toByte(), '2'.code.toByte(), 'C'.code.toByte())
        private const val FORMAT_VERSION: Byte = 1
        private const val SHA256_BYTES = 32
        private const val MAX_FILE_ID_BYTES = 4096
        private const val ENTRY_EXT = ".bin"
        private val SAFE_SEGMENT = Regex("[A-Za-z0-9_-]{1,64}")

        private fun safeSegment(value: String): String =
            if (value.matches(SAFE_SEGMENT)) value else sha256Hex(value)

        private fun sha256(bytes: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(bytes)

        private fun sha256Hex(value: String): String {
            val digest = sha256(value.encodeToByteArray())
            val out = CharArray(digest.size * 2)
            val hex = "0123456789abcdef"
            for (i in digest.indices) {
                val b = digest[i].toInt() and 0xff
                out[i * 2] = hex[b ushr 4]
                out[i * 2 + 1] = hex[b and 0x0f]
            }
            return String(out)
        }

        private fun encodeEntry(fileId: String, payload: ByteArray): ByteArray {
            val idBytes = fileId.encodeToByteArray()
            val digest = sha256(payload)
            val baos = ByteArrayOutputStream(MAGIC.size + 1 + 4 + idBytes.size + SHA256_BYTES + 4 + payload.size)
            DataOutputStream(baos).use { out ->
                out.write(MAGIC)
                out.writeByte(FORMAT_VERSION.toInt())
                out.writeInt(idBytes.size)
                out.write(idBytes)
                out.write(digest)
                out.writeInt(payload.size)
                out.write(payload)
            }
            return baos.toByteArray()
        }

        private fun decodeEntry(raw: ByteArray, expectedFileId: String): ByteArray? {
            val minHeader = MAGIC.size + 1 + 4 + SHA256_BYTES + 4
            if (raw.size < minHeader) return null
            val input = DataInputStream(ByteArrayInputStream(raw))
            val magic = ByteArray(MAGIC.size)
            input.readFully(magic)
            if (!magic.contentEquals(MAGIC)) return null
            if (input.readByte() != FORMAT_VERSION) return null
            val idLen = input.readInt()
            if (idLen !in 1..MAX_FILE_ID_BYTES) return null
            if (raw.size < minHeader + idLen) return null
            val idBytes = ByteArray(idLen)
            input.readFully(idBytes)
            if (idBytes.decodeToString() != expectedFileId) return null
            val expectedDigest = ByteArray(SHA256_BYTES)
            input.readFully(expectedDigest)
            val payloadLen = input.readInt()
            if (payloadLen < 0 || raw.size != minHeader + idLen + payloadLen) return null
            val payload = ByteArray(payloadLen)
            input.readFully(payload)
            if (!MessageDigest.isEqual(expectedDigest, sha256(payload))) return null
            return payload
        }

        private fun moveAtomically(source: File, target: File) {
            try {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
