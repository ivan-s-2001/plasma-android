package app.plasmatv.tv.data.sync

import android.content.Context
import android.util.AtomicFile
import app.plasmatv.core.sync.*
import app.plasmatv.tv.data.SecretStore
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** One owner per file. Local OAuth credentials only. Keystore-wrapped, excluded from backup, never part of sync state. */
class AndroidCredentialFile(context: Context, name: String) : PrivateCredentialFile {
    private val file = AtomicFile(context.applicationContext.noBackupFilesDir.resolve(name))
    private val mutex = Mutex()
    private val secrets by lazy { SecretStore() }
    override suspend fun read(): String? = withContext(Dispatchers.IO) { mutex.withLock {
        if (!file.baseFile.exists() && !java.io.File(file.baseFile.path + ".bak").exists()) return@withLock null
        try {
            val ciphertext = file.openRead().use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(4096)
                while (true) {
                    val n = input.read(buffer); if (n < 0) break
                    if (out.size() + n > 131_072) throw IOException("Credential storage")
                    out.write(buffer, 0, n)
                }
                out.toByteArray().toString(Charsets.UTF_8)
            }
            secrets.decrypt(ciphertext) ?: throw IOException("Credential storage")
}
        catch (_: Exception) { throw IOException("Credential storage") }
    } }
    override suspend fun write(value: String) = withContext(Dispatchers.IO) { mutex.withLock {
        try {
            val ciphertext = secrets.encrypt(value).toByteArray()
            if (ciphertext.size > 131_072) throw IOException("Credential storage")
            file.baseFile.parentFile?.mkdirs()
            val out = file.startWrite()
            try { out.write(ciphertext); file.finishWrite(out) }
            catch (e: Exception) { file.failWrite(out); throw e }
        } catch (_: Exception) { throw IOException("Credential storage") }
    } }
    override suspend fun clear() = withContext(Dispatchers.IO) { mutex.withLock {
        file.delete()
        if (listOf(file.baseFile, java.io.File(file.baseFile.path + ".bak"), java.io.File(file.baseFile.path + ".new")).any { it.exists() }) throw IOException("Credential storage")
    } }
}
