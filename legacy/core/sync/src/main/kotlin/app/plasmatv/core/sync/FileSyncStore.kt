package app.plasmatv.core.sync

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One instance per file. Atomic rename + fsync; a corrupt store is an error, never an empty dataset. */
class FileSyncStore(
    private val file: File,
    private val initial: () -> SyncState,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SyncStore {
    private val mutex = Mutex()
    override suspend fun <T> transaction(block: (SyncState) -> T): T = withContext(io) {
        mutex.withLock {
            val s = if (file.exists()) syncJson.decodeFromString(SyncState.serializer(), file.readText()) else initial()
            val before = syncJson.encodeToString(SyncState.serializer(), s)
            val result = block(s)
            val after = syncJson.encodeToString(SyncState.serializer(), s)
            if (!file.exists() || before != after) {
                file.parentFile?.mkdirs()
                val temp = File(file.path + ".new")
                FileOutputStream(temp).use { out -> out.write(after.toByteArray()); out.fd.sync() }
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                // Android/Unix directory fsync is provided by Room's WAL store in the app adapter.
            }
            result
        }
    }
}
