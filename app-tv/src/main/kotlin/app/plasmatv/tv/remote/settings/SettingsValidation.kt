package app.plasmatv.tv.remote.settings

import app.plasmatv.tv.data.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Shared by the TV URL editor and phone; errors contain registry keys only. */
object SettingsValidation {
    fun withScheme(value: String): String = value.trim().let { if (it.isEmpty() || "://" in it) it else "http://$it" }
    fun serverUrl(value: String): HttpUrl? = value.trim().toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }

    fun validate(values: Map<String, JsonElement>): Map<SettingDefinition, String> = values.map { (key, value) ->
        val def = SettingKeys.ALL.firstOrNull { it.name == key && it.remoteWritable && !it.secret }
            ?: throw InvalidSetting(key)
        val meta = checkNotNull(def.remote)
        if (def.type == SettingType.LIST) {
            val list = value as? JsonArray ?: throw InvalidSetting(key)
            if (list.any { it !is JsonPrimitive || !it.isString || it.content !in meta.options } || list.distinct().size != list.size) throw InvalidSetting(key)
            val ordered = if (def == SettingKeys.AUTOPICK_QUALITY) {
                val selected = list.map { (it as JsonPrimitive).content }.toSet()
                encodeList(meta.options.filter { it in selected })
            } else list.toString()
            return@map def to ordered
        }
        val value = value as? JsonPrimitive ?: throw InvalidSetting(key)
        val text = value.content
        val validType = when (def.type) {
            SettingType.BOOLEAN -> !value.isString && value.booleanOrNull != null
            SettingType.INT -> !value.isString && value.intOrNull != null
            else -> value.isString
        }
        if (!validType || text.length > 4096) throw InvalidSetting(key)
        if (def.type == SettingType.INT) {
            val number = value.int
            if (number < (meta.minimum ?: Int.MIN_VALUE) || number > (meta.maximum ?: Int.MAX_VALUE)) throw InvalidSetting(key)
        }
        if (def.type == SettingType.LIST) {
            val list = try { Json.decodeFromString<List<String>>(text) } catch (_: IllegalArgumentException) { throw InvalidSetting(key) }
            if (list.any { it !in meta.options } || list.distinct().size != list.size) throw InvalidSetting(key)
        } else if (meta.options.isNotEmpty() && text !in meta.options) throw InvalidSetting(key)
        val normalized = if (def == SettingKeys.PLASMA_URL) cleanPlasmaSyncAddress(text) ?: throw InvalidSetting(key)
        else if (def.address && text.isNotBlank()) {
            val url = serverUrl(withScheme(text)) ?: throw InvalidSetting(key)
            url.toString()
        } else text
        def to normalized
    }.toMap()
}

class InvalidSetting(val key: String) : IllegalArgumentException("Invalid setting")
