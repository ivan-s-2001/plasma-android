package app.plasmatv.providers.sync.onedrive

import app.plasmatv.core.sync.SyncDestination
import app.plasmatv.providers.sync.objectstore.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

class OneDriveProvider(
    private val client: OkHttpClient,
    clientId: String,
    vault: TokenVault,
    authority: HttpUrl = MicrosoftDeviceOAuth.AUTHORITY.toHttpUrl(),
    private val graph: HttpUrl = OneDriveStorage.GRAPH.toHttpUrl(),
    private val cacheStore: B2CacheStore? = null,
) : CloudProvider {
    override val type = "onedrive"
    override val id = "onedrive"
    override val configured = clientId.isNotBlank()
    private val session = DeviceAuthSession(MicrosoftDeviceOAuth(client, clientId, api = authority), vault, clientId)
    private val throttle = Throttle()
    override val state = session.state
    override suspend fun restore() = session.restore()
    override suspend fun authorize() = session.authorize()
    override suspend fun credentialId() = session.credentialId()
    /** The Microsoft identity platform has no revocation endpoint for a public client, and revoking all
     * sign-in sessions would reach far beyond this app: signing out forgets this TV's grant. The user removes
     * the consent itself on the Microsoft account page. */
    override suspend fun signOut() {
        try { session.forgetLocalAuthorization() } finally { cacheStore?.clearProvider(id) }
    }

    override fun destination(credentialId: String): SyncDestination {
        val drive = OneDriveStorage(client, session.tokenFor(credentialId), throttle, api = graph)
        val cache = cacheStore?.forCredential(id, credentialId) ?: B2ObjectCache.Disabled
        return CloudFolderDestination(drive::objects, drive::prepare, cache)
    }
}
