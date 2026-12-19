package app.plasmatv.tv.data

import app.plasmatv.core.model.source.BuiltinSearchServers
import app.plasmatv.core.model.source.SearchMode
import app.plasmatv.tv.data.services.ServiceManifest
import app.plasmatv.core.model.source.SearchServer
import app.plasmatv.core.model.source.SearchServerGroup
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServerType
import app.plasmatv.core.sync.Address
import app.plasmatv.core.sync.Event
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class SearchServerSettings(
    val servers: List<SearchServer> = BuiltinSearchServers.all,
    val mode: SearchMode = SearchMode.Auto,
)

internal val SEARCH_SERVERS_ADDRESS = Address("settings", "search.servers")
@Serializable
private data class SharedOwnSearchServer(val id: String, val name: String, val url: String, val type: SearchServerType)

@Serializable
private data class SharedSearchServers(
    val own: List<SharedOwnSearchServer>,
    val order: List<String>,
    val disabled: List<String>,
    val pinned: String? = null,
)

private val searchSettingsJson = Json { ignoreUnknownKeys = true }

internal fun SearchServerSettings.toSharedValue(): JsonElement {
    val ordered = servers.sortedBy { it.position }
    return searchSettingsJson.encodeToJsonElement(SharedSearchServers.serializer(), SharedSearchServers(
        own = ordered.filterNot { it.isBuiltin }.map { server ->
            val url = requireNotNull(cleanSearchAddress(server.baseUrl)) { "Invalid search server URL" }
            SharedOwnSearchServer(server.id.value, server.name, url, server.type)
        },
        order = ordered.map { it.id.value },
        disabled = ordered.filterNot { it.enabled }.map { it.id.value },
        pinned = (mode as? SearchMode.Pinned)?.serverId?.value,
    ))
}

internal fun sharedSearchServers(value: JsonElement?, builtins: List<SearchServer> = BuiltinSearchServers.all): SearchServerSettings {
    if (value == null) return SearchServerSettings(builtins)
    val shared = try {
        searchSettingsJson.decodeFromJsonElement(SharedSearchServers.serializer(), value)
    } catch (_: SerializationException) {
        return SearchServerSettings(builtins)
    }
    val own = shared.own.mapNotNull { server ->
        val id = runCatching { UUID.fromString(server.id) }.getOrNull()
        if (id?.toString() != server.id) return@mapNotNull null
        val url = cleanSearchAddress(server.url) ?: return@mapNotNull null
        ownServer(SearchServerId(server.id), url, server.type, server.name)
    }
    val byId = (builtins + own).associateBy { it.id.value }
    val disabled = shared.disabled.toSet()
    val servers = (shared.order + byId.keys).distinct().mapNotNull(byId::get).mapIndexed { index, server ->
        server.copy(position = index, enabled = server.id.value !in disabled && (server.enabled || server.id.value in shared.order))
    }
    val mode = byId[shared.pinned]?.let { SearchMode.Pinned(it.id) } ?: SearchMode.Auto
    return SearchServerSettings(servers, mode)
}

internal fun cleanSearchAddress(raw: String): String? {
    if (raw.isBlank()) return null
    val text = raw.trim()
    val url = (if ("://" in text) text else "http://$text").toHttpUrlOrNull() ?: return null
    return sharedAddress(url.toString()).trimEnd('/')
}

internal fun ownServer(id: SearchServerId, url: String, type: SearchServerType, name: String = url) =
    SearchServer(id, name.ifBlank { url }, url, type, isBuiltin = false,
        group = SearchServerGroup.OWN, enabled = true, position = 0)

internal fun SearchServerSettings.prepend(servers: List<SearchServer>): SearchServerSettings {
    val inserted = servers.mapTo(HashSet()) { it.id }
    return copy(servers = (servers + this.servers.filter { it.id !in inserted }.sortedBy { it.position })
        .mapIndexed { index, server -> server.copy(position = index) })
}

private fun List<SearchServer>.reposition() = mapIndexed { index, server -> server.copy(position = index) }

internal fun SearchServerSettings.move(id: SearchServerId, by: Int): SearchServerSettings {
    val list = servers.toMutableList()
    val from = list.indexOfFirst { it.id == id }
    val to = from + by
    if (from < 0 || to !in list.indices) return this
    list.add(to, list.removeAt(from))
    return copy(servers = list.reposition())
}

internal fun SearchServerSettings.setEnabled(id: SearchServerId, enabled: Boolean) = copy(
    servers = servers.map { if (it.id == id) it.copy(enabled = enabled) else it },
    mode = if (!enabled && mode == SearchMode.Pinned(id)) SearchMode.Auto else mode,
)

internal fun SearchServerSettings.removeOwn(id: SearchServerId): SearchServerSettings {
    if (servers.none { it.id == id && !it.isBuiltin }) return this
    return copy(servers = servers.filterNot { it.id == id }.reposition(),
        mode = if (mode == SearchMode.Pinned(id)) SearchMode.Auto else mode)
}

internal fun SearchServerSettings.restoreBuiltins(builtins: List<SearchServer> = BuiltinSearchServers.all): SearchServerSettings {
    // The built-in list is exactly the given source (the verified manifest when present); own servers follow.
    val own = servers.filterNot { it.isBuiltin }
    return copy(servers = (builtins + own).reposition())
}

/** The verified manifest's JacRed list as built-in servers; the parser already filters groups to A/B. */
internal fun ServiceManifest.jacredServers(): List<SearchServer> = jacred.map { s ->
    SearchServer(SearchServerId(s.id), s.name, s.url, SearchServerType.JACRED, isBuiltin = true,
        group = SearchServerGroup.valueOf(s.group), enabled = s.enabled, position = s.position)
}
