package app.plasmatv.providers.sync.yandexdisk

import app.plasmatv.core.sync.PrivateCredentialFile
import app.plasmatv.core.sync.SyncDestination
import app.plasmatv.providers.sync.objectstore.*
import java.io.IOException
import java.util.UUID
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

class YandexDiskProvider(
    private val client: OkHttpClient,
    clientId: String,
    clientSecret: String,
    vault: TokenVault,
    /** Keeps this installation's device id, which outlives a sign-out. */
    private val deviceFile: PrivateCredentialFile,
    deviceName: String,
    authority: HttpUrl = YandexDeviceOAuth.AUTHORITY.toHttpUrl(),
    private val disk: HttpUrl = YandexDiskStorage.DISK.toHttpUrl(),
    private val cacheStore: B2CacheStore? = null,
) : CloudProvider {
    override val type = "yandex-disk"
    override val id = "yandex"
    override val configured = clientId.isNotBlank() && clientSecret.isNotBlank()
    private val session = DeviceAuthSession(
        YandexDeviceOAuth(client, clientId, clientSecret, { YandexDevice(deviceId(), deviceName) }, api = authority),
        vault, clientId,
    )
    private val throttle = Throttle()
    override val state = session.state
    override suspend fun restore() = session.restore()
    override suspend fun authorize() = session.authorize()
    override suspend fun credentialId() = session.credentialId()
    /** Revokes the token of this TV only (it is bound to the device id) and forgets it. */
    override suspend fun signOut() {
        try { session.revokeDeviceToken() } finally { cacheStore?.clearProvider(id) }
    }

    override fun destination(credentialId: String): SyncDestination {
        val drive = YandexDiskStorage(client, session.tokenFor(credentialId), throttle, api = disk)
        val cache = cacheStore?.forCredential(id, credentialId) ?: B2ObjectCache.Disabled
        return CloudFolderDestination(drive::objects, drive::prepare, cache)
    }

    private suspend fun deviceId(): String = try {
        // 6..50 printable characters by the Yandex rules; a UUID fits.
        deviceFile.read()?.takeIf { it.matches(Regex("[0-9a-f-]{36}")) }
            ?: UUID.randomUUID().toString().also { deviceFile.write(it) }
    } catch (_: IOException) { throw OAuthFailure(ProviderAuthError.STORAGE) }
}
