package app.plasmatv.tv.data

import androidx.datastore.preferences.core.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only canonical origin metadata is stored alongside ciphertext; legacy/unbound values fail closed. */
internal fun secretOrigin(address: String): String? = cleanSearchAddress(address)?.toHttpUrlOrNull()?.let {
    "${it.scheme}://${it.host}:${it.port}"
}

internal object OriginSecrets {
    private const val INVALIDATED = "origin-changed"
    private fun binding(key: Preferences.Key<String>) = stringPreferencesKey("${key.name}.origin")
    fun needsReentry(prefs: Preferences, key: Preferences.Key<String>, address: String): Boolean =
        prefs[key] != null && (secretOrigin(address) == null || prefs[binding(key)] != secretOrigin(address))
    fun read(prefs: Preferences, key: Preferences.Key<String>, address: String, decrypt: (String) -> String?): String =
        if (needsReentry(prefs, key, address)) "" else prefs[key]?.let(decrypt).orEmpty()
    fun write(prefs: MutablePreferences, key: Preferences.Key<String>, ciphertext: String?, address: String) {
        val origin = secretOrigin(address)
        if (ciphertext == null) { prefs.remove(key); prefs.remove(binding(key)) }
        else { prefs[key] = ciphertext; if (origin == null) prefs.remove(binding(key)) else prefs[binding(key)] = origin }
    }
    fun invalidate(prefs: MutablePreferences, key: Preferences.Key<String>, address: String) {
        if (needsReentry(prefs, key, address)) { prefs[key] = INVALIDATED; prefs.remove(binding(key)) }
    }
}
