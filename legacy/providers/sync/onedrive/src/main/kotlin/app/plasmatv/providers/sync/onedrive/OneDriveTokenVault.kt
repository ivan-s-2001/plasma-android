package app.plasmatv.providers.sync.onedrive

import app.plasmatv.core.sync.PrivateCredentialFile
import app.plasmatv.core.sync.syncJson
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.serialization.Serializable

/** The grant in the app's Keystore-wrapped private file. A damaged file is an error, never a signed-out state. */
class OneDriveTokenVault(private val file: PrivateCredentialFile) : TokenVault {
    @Serializable private class Envelope(val format: Int, val grant: OAuthGrant)
    override suspend fun load(): OAuthGrant? {
        val plain = file.read() ?: return null
        val envelope = try { syncJson.decodeFromString(Envelope.serializer(), plain) }
            catch (_: IllegalArgumentException) { throw OAuthFailure(ProviderAuthError.STORAGE) }
        val grant = envelope.grant
        if (envelope.format != FORMAT || grant.clientId.isBlank() || grant.credentialId.isBlank() ||
            grant.accessToken.isBlank() || grant.refreshToken.isBlank()) throw OAuthFailure(ProviderAuthError.STORAGE)
        return grant
    }
    override suspend fun save(grant: OAuthGrant) = file.write(syncJson.encodeToString(Envelope.serializer(), Envelope(FORMAT, grant)))
    override suspend fun clear() = file.clear()

    private companion object { const val FORMAT = 1 }
}
