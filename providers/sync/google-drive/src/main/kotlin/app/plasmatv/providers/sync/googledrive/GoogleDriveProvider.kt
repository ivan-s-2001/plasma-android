package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import okhttp3.OkHttpClient

class GoogleDriveProvider(
    private val client: OkHttpClient,
    clientId: String,
    clientSecret: String,
    vault: TokenVault,
    private val cacheStore: B2CacheStore? = null,
) : CloudProvider {
    override val type = "google-drive"
    override val id = "google"
    override val configured = clientId.isNotBlank() && clientSecret.isNotBlank()
    private val session = DeviceAuthSession(GoogleDeviceOAuth(client, clientId, clientSecret), vault, clientId)
    override val state = session.state
    override suspend fun restore() = session.restore()
    override suspend fun authorize() = session.authorize()
    override suspend fun credentialId() = session.credentialId()
    suspend fun revoke() {
        try { session.revoke() } finally { cacheStore?.clearProvider(id) }
    }
    /** Forgets this device's grant only. Google is not called, so other TVs of the same account keep working. */
    override suspend fun signOut() {
        try { session.forgetLocalAuthorization() } finally { cacheStore?.clearProvider(id) }
    }

    override fun destination(credentialId: String): SyncDestination {
        val drive = GoogleDriveStorage(client, session.tokenFor(credentialId))
        val cache = cacheStore?.forCredential(id, credentialId) ?: B2ObjectCache.Disabled
        return CloudFolderDestination(drive::objects, drive::prepareFolder, cache)
    }
}
