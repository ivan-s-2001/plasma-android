package app.plasmatv.core.sync

/** Platform-owned atomic encrypted storage, local to this device. */
interface PrivateCredentialFile {
    suspend fun read(): String?
    suspend fun write(value: String)
    suspend fun clear()
}
