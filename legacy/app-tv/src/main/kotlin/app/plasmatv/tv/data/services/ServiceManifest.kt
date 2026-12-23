package app.plasmatv.tv.data.services

import app.plasmatv.core.network.services.Ed25519
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One TMDB mirror entry. The parser accepts HTTPS endpoint bases. */
@Serializable
data class ManifestHost(
    val id: String,
    val url: String,
    val note: String? = null,
)

/** One built-in JacRed server of the manifest, mirroring [app.plasmatv.core.model.source.SearchServer]. */
@Serializable
data class ManifestJacredServer(
    val id: String,
    val name: String,
    val url: String,
    val group: String,
    val enabled: Boolean = true,
    val position: Int = 0,
)

@Serializable
private class ManifestJson(
    val schema: Int,
    val issued: String,
    val tmdbApi: List<ManifestHost>,
    val tmdbImage: List<ManifestHost>,
    val jacred: List<ManifestJacredServer>,
)

/** A verified service manifest: TMDB API mirrors, TMDB image mirrors and JacRed servers. */
data class ServiceManifest(
    val issuedMs: Long,
    val tmdbApi: List<ManifestHost>,
    val tmdbImage: List<ManifestHost>,
    val jacred: List<ManifestJacredServer>,
    val issued: Instant = Instant.ofEpochMilli(issuedMs),
) {
    override fun toString(): String = "ServiceManifest(issued=$issuedMs, api=${tmdbApi.size}, image=${tmdbImage.size}, jacred=${jacred.size})"
}

/**
 * Parses and verifies a manifest pair. Returns null when the signature is invalid, the schema is
 * unknown, the issuance date is unparseable, or any service list has no usable endpoints.
 */
internal object ServiceManifestParser {
    const val SCHEMA = 1
    const val PUBLIC_KEY_BASE64 = "isu4RawkF39IlJL5JbPivCobspvhe4FAOsO6J1RtOBA="

    private val json = Json { ignoreUnknownKeys = true; isLenient = false }
    val embeddedPublicKey: ByteArray by lazy { java.util.Base64.getDecoder().decode(PUBLIC_KEY_BASE64) }

    fun verify(manifestBytes: ByteArray, signatureBytes: ByteArray): Boolean =
        verify(manifestBytes, signatureBytes, embeddedPublicKey)

    fun verify(manifestBytes: ByteArray, signatureBytes: ByteArray, publicKey: ByteArray): Boolean =
        Ed25519.verify(manifestBytes, signatureBytes, publicKey)

    /**
     * [manifestBytes] verified against [signatureBytes]; null when unverifiable or malformed.
     * [publicKey] defaults to the embedded one; tests pass a throwaway pair.
     */
    fun parseVerified(manifestBytes: ByteArray, signatureBytes: ByteArray, publicKey: ByteArray = embeddedPublicKey): ServiceManifest? {
        if (!verify(manifestBytes, signatureBytes, publicKey)) return null
        val dto = try {
            json.decodeFromString(ManifestJson.serializer(), String(manifestBytes, Charsets.UTF_8))
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (dto.schema != SCHEMA) return null
        val issued = try {
            Instant.parse(dto.issued)
        } catch (_: DateTimeParseException) {
            return null
        }
        val issuedMs = try { issued.toEpochMilli() } catch (_: ArithmeticException) { return null }
        val image = dto.tmdbImage.filter { validTmdbUrl(it.url) }
        val excludedApiHosts = manifestDeliveryHosts + app.plasmatv.providers.catalog.tmdb.TmdbConfig.DEFAULT_IMAGE.host +
            image.mapNotNull { it.url.toHttpUrlOrNull()?.host }
        val api = dto.tmdbApi.filter { validTmdbUrl(it.url) && it.url.toHttpUrlOrNull()?.host !in excludedApiHosts }
        val jacred = dto.jacred.filter { validUrl(it.url) && it.group in setOf("A", "B") }
        if (api.isEmpty() || image.isEmpty() || jacred.isEmpty()) return null
        return ServiceManifest(issuedMs, api, image, jacred.sortedBy { it.position }, issued)
    }

    private fun validTmdbUrl(url: String): Boolean =
        url.toHttpUrlOrNull()?.let {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
        } == true

    private fun validUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.scheme in setOf("http", "https")
    }
}

internal val manifestDeliveryHosts = listOf(PagesFirstManifestFetcher.PAGES_BASE, PagesFirstManifestFetcher.JSDELIVR_BASE)
    .mapNotNull { it.toHttpUrlOrNull()?.host }.toSet()
