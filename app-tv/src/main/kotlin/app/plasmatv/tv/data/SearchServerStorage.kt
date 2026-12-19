package app.plasmatv.tv.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.withTransaction
import app.plasmatv.core.model.source.BuiltinSearchServers
import app.plasmatv.core.model.source.SearchMode
import app.plasmatv.core.model.source.SearchFailureReason
import app.plasmatv.core.model.source.SearchRuntimeState
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServer
import app.plasmatv.core.model.source.SearchServerType
import app.plasmatv.core.model.source.ServerObservation
import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.core.sync.Event
import app.plasmatv.tv.data.history.HistoryDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private val legacyKeys = mapOf(SearchServerType.JACRED to SettingKeys.JACRED, SearchServerType.JACKETT to SettingKeys.JACKETT)
private fun apiKey(id: SearchServerId) = stringPreferencesKey("search.server.${id.value}.apiKey")
private fun draftKey(type: SearchServerType) = stringPreferencesKey("search.draft.${type.name}.apiKey")

/** Device-local health and timings. None of these fields is part of the shared settings record. */
@Serializable
internal enum class SearchServerHealth { UNKNOWN, OK, SLOW, DOWN, WRONG_KEY, RATE_LIMITED, OFF, CHECKING }

@Serializable
internal data class SearchServerObservation(
    val status: SearchServerHealth,
    val responseMs: Long? = null,
    val checkedAtMs: Long? = null,
    val pausedUntilMs: Long? = null,
    val failure: StoredSearchFailure? = null,
    val rateLimitUntilMs: Long? = null,
)

@Serializable
internal data class StoredSearchFailure(
    val reason: String,
    val httpCode: Int? = null,
    val retryAfterSeconds: Long? = null,
)

@Serializable
private data class SearchDeviceState(
    val servers: Map<String, SearchServerObservation> = emptyMap(),
    val lastSuccessful: String? = null,
)

private fun SearchDeviceState.toRuntime() = SearchRuntimeState(
    servers.filterKeys(String::isNotBlank).mapKeys { SearchServerId(it.key) }.mapValues { (_, observation) ->
        val status = when (observation.status) {
            SearchServerHealth.UNKNOWN -> ServerStatus.Unknown
            SearchServerHealth.OK -> ServerStatus.Ok(observation.responseMs ?: 0L)
            SearchServerHealth.SLOW -> ServerStatus.Slow(observation.responseMs ?: 0L)
            SearchServerHealth.DOWN -> ServerStatus.Down
            SearchServerHealth.WRONG_KEY -> ServerStatus.WrongKey
            SearchServerHealth.RATE_LIMITED -> ServerStatus.RateLimited(observation.rateLimitUntilMs ?: 0L)
            SearchServerHealth.OFF -> ServerStatus.Off
            SearchServerHealth.CHECKING -> ServerStatus.Checking
        }
        ServerObservation(status, observation.checkedAtMs, observation.pausedUntilMs, observation.failure?.toReason())
    },
    lastSuccessful?.takeIf(String::isNotBlank)?.let(::SearchServerId),
)

private fun SearchRuntimeState.toStored() = SearchDeviceState(
    servers.mapKeys { it.key.value }.mapValues { (_, observation) ->
        val status = observation.status
        val (health, ms) = when (status) {
            ServerStatus.Unknown -> SearchServerHealth.UNKNOWN to null
            is ServerStatus.Ok -> SearchServerHealth.OK to status.ms
            is ServerStatus.Slow -> SearchServerHealth.SLOW to status.ms
            ServerStatus.Down -> SearchServerHealth.DOWN to null
            ServerStatus.WrongKey -> SearchServerHealth.WRONG_KEY to null
            is ServerStatus.RateLimited -> SearchServerHealth.RATE_LIMITED to null
            ServerStatus.Off -> SearchServerHealth.OFF to null
            ServerStatus.Checking -> SearchServerHealth.CHECKING to null
        }
        SearchServerObservation(health, ms, observation.checkedAtMs, observation.pausedUntilMs,
            observation.failure?.toStored(), (status as? ServerStatus.RateLimited)?.untilMs)
    },
    lastSuccessful?.value,
)

private fun StoredSearchFailure.toReason(): SearchFailureReason? = when (reason) {
    "timeout" -> SearchFailureReason.Timeout
    "network" -> SearchFailureReason.NetworkError
    "http" -> httpCode?.let { if (it in 500..599) SearchFailureReason.Http5xx(it) else SearchFailureReason.HttpError(it) }
    "rateLimited" -> SearchFailureReason.RateLimited(retryAfterSeconds)
    "wrongKey" -> SearchFailureReason.WrongKey
    "format" -> SearchFailureReason.BadFormat
    "disabled" -> SearchFailureReason.Disabled
    "paused" -> SearchFailureReason.Paused
    else -> null
}

private fun SearchFailureReason.toStored(): StoredSearchFailure = when (this) {
    SearchFailureReason.Timeout -> StoredSearchFailure("timeout")
    SearchFailureReason.NetworkError -> StoredSearchFailure("network")
    is SearchFailureReason.Http5xx -> StoredSearchFailure("http", httpCode = code)
    is SearchFailureReason.HttpError -> StoredSearchFailure("http", httpCode = code)
    is SearchFailureReason.RateLimited -> StoredSearchFailure("rateLimited", retryAfterSeconds = retryAfter)
    SearchFailureReason.WrongKey -> StoredSearchFailure("wrongKey")
    SearchFailureReason.BadFormat -> StoredSearchFailure("format")
    SearchFailureReason.Disabled -> StoredSearchFailure("disabled")
    SearchFailureReason.Paused -> StoredSearchFailure("paused")
}

internal class SearchServerStorage(
    private val store: DataStore<Preferences>,
    private val shared: SharedData,
    private val database: HistoryDatabase,
    private val secrets: SecretStore,
    /** The built-in JacRed list: the verified manifest when present, the APK fallback otherwise. */
    private val builtins: () -> List<SearchServer> = { BuiltinSearchServers.all },
) {
    private val mutex = Mutex()
    private val deviceKey = stringPreferencesKey("search.deviceState")

    fun settings(records: List<Event>, manifestBuiltins: List<SearchServer>? = null): SearchServerSettings = sharedSearchServers(records.firstOrNull {
        it.address == SEARCH_SERVERS_ADDRESS && it.action == "put"
    }?.value, manifestBuiltins ?: builtins())

    fun secret(prefs: Preferences, server: SearchServer): String = OriginSecrets.read(prefs, apiKey(server.id), server.baseUrl, secrets::decrypt)
    fun needsReentry(prefs: Preferences, server: SearchServer) = OriginSecrets.needsReentry(prefs, apiKey(server.id), server.baseUrl)
    fun invalidate(latest: MutablePreferences, previous: Preferences, server: SearchServer) {
        if (latest[apiKey(server.id)] == previous[apiKey(server.id)]) OriginSecrets.invalidate(latest, apiKey(server.id), server.baseUrl)
    }

    val deviceState = store.data.map { decodeDeviceState(it[deviceKey]).toRuntime() }

    suspend fun updateDeviceState(update: (SearchRuntimeState) -> SearchRuntimeState) {
        store.edit { prefs ->
            prefs[deviceKey] = Json.encodeToString(update(decodeDeviceState(prefs[deviceKey]).toRuntime()).toStored())
        }
    }

    private fun decodeDeviceState(value: String?): SearchDeviceState = try {
        value?.let { Json.decodeFromString<SearchDeviceState>(it) } ?: SearchDeviceState()
    } catch (_: SerializationException) {
        SearchDeviceState()
    }

    suspend fun updateSettings(
        update: (SearchServerSettings) -> SearchServerSettings,
        secretChange: Pair<SearchServerId, String?>? = null,
    ) = mutex.withLock {
        val secretValue = secretChange?.second?.takeIf(String::isNotBlank)?.let(secrets::encrypt)
        database.withTransaction {
            val previous = settings(shared.core.nonProgressRecords())
            val next = update(previous)
            if (next != previous) shared.core.change(SEARCH_SERVERS_ADDRESS, next.toSharedValue())
            store.edit { prefs ->
                next.servers.forEach { OriginSecrets.invalidate(prefs, apiKey(it.id), it.baseUrl) }
                if (secretChange != null) {
                    val server = next.servers.firstOrNull { it.id == secretChange.first }
                    val url = server?.baseUrl.orEmpty()
                    val oldUrl = previous.servers.firstOrNull { it.id == secretChange.first }?.baseUrl.orEmpty()
                    // Saving an editor after changing its URL is not an explicit re-entry/clear.
                    if (!(secretValue == null && server != null && secretOrigin(oldUrl) != secretOrigin(url) && needsReentry(prefs, server)))
                        OriginSecrets.write(prefs, apiKey(secretChange.first), secretValue, url)
                }
            }
        }
        Unit
    }

    /** Compatibility for the existing two tabs and editors until the new screens land. */
    fun legacyEndpoints(settings: SearchServerSettings, prefs: Preferences): Map<String, SearchEndpointSettings> =
        legacyKeys.map { (type, keys) ->
            val server = settings.legacyEndpoint(type)
            keys.id to SearchEndpointSettings(server?.baseUrl.orEmpty(), when {
                server == null -> prefs[draftKey(type)]?.let(secrets::decrypt).orEmpty()
                server.isBuiltin -> ""
                else -> secret(prefs, server)
            })
        }.toMap()

    fun handles(def: SettingDefinition): Boolean = legacyKeys.values.any { def == it.url || def == it.apiKey }

    suspend fun updateLegacyEditors(values: Map<SettingDefinition, String>) = mutex.withLock {
        database.withTransaction {
            val initial = settings(shared.core.nonProgressRecords())
            var next = initial
            val localChanges = mutableMapOf<Preferences.Key<String>, String?>()
            val prefs = store.data.first()
            legacyKeys.forEach { (type, keys) ->
                if (keys.url !in values && keys.apiKey !in values) return@forEach
                val original = next.legacyEndpoint(type)
                val newUrl = values[keys.url]?.let(::cleanSearchAddress)
                val server = when {
                    keys.url !in values -> original
                    newUrl == null -> {
                        if (original != null && !original.isBuiltin) {
                            val mode = next.mode
                            next = next.copy(
                                servers = next.servers.filter { it.id != original.id }
                                    .mapIndexed { index, entry -> entry.copy(position = index) },
                                mode = if (mode == SearchMode.Pinned(original.id)) SearchMode.Auto else mode,
                            )
                            localChanges[apiKey(original.id)] = null
                        }
                        null
                    }
                    original == null || original.isBuiltin -> {
                        if (newUrl == original?.baseUrl?.trimEnd('/')) original else {
                            ownServer(SearchServerId.own(), newUrl, type).also { next = next.prepend(listOf(it)) }
                        }
                    }
                    else -> original.copy(baseUrl = newUrl, name = if (original.name == original.baseUrl) newUrl else original.name)
                        .also { updated -> next = next.copy(servers = next.servers.map { if (it.id == updated.id) updated else it }) }
                }
                val newKey = values[keys.apiKey]
                if (newKey != null && server?.isBuiltin != true) {
                    val target = server?.id?.let(::apiKey) ?: draftKey(type)
                    localChanges[target] = newKey.takeIf(String::isNotEmpty)?.let(secrets::encrypt)
                } else if (server != null && !server.isBuiltin && server.id != original?.id) {
                    localChanges[apiKey(server.id)] = null // A legacy draft has no verifiable origin.
                }
                if (server != null && !server.isBuiltin) localChanges[draftKey(type)] = null
            }
            if (next != initial) shared.core.change(SEARCH_SERVERS_ADDRESS, next.toSharedValue())
            store.edit { data ->
                next.servers.forEach { OriginSecrets.invalidate(data, apiKey(it.id), it.baseUrl) }
                localChanges.forEach { (key, value) ->
                    val server = next.servers.firstOrNull { apiKey(it.id) == key }
                    if (server != null) OriginSecrets.write(data, key, value, server.baseUrl)
                    else if (value == null) data.remove(key) else data[key] = value
                }
            }
        }
    }

    private fun SearchServerSettings.legacyEndpoint(type: SearchServerType) =
        servers.firstOrNull { it.type == type && it.enabled }
}
