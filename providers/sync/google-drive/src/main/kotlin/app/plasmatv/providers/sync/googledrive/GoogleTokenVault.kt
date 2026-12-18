package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.serialization.Serializable

class GoogleTokenVault(private val file: PrivateCredentialFile) : TokenVault {
    @Serializable private class Envelope(val format: Int = 2, val grant: OAuthGrant)
    override suspend fun load(): OAuthGrant? {
        val plain = file.read() ?: return null
        val envelope = try { syncJson.decodeFromString(Envelope.serializer(), plain) }
            catch (_: IllegalArgumentException) { throw OAuthFailure(ProviderAuthError.STORAGE) }
        val grant = envelope.grant
        if (envelope.format != 2 || grant.clientId.isBlank() || grant.credentialId.isBlank() ||
            grant.accessToken.isBlank() || grant.refreshToken.isBlank()) throw OAuthFailure(ProviderAuthError.STORAGE)
        return grant
    }
    override suspend fun save(grant: OAuthGrant) = file.write(syncJson.encodeToString(Envelope.serializer(), Envelope(format = 2, grant = grant)))
    override suspend fun clear() = file.clear()
}
