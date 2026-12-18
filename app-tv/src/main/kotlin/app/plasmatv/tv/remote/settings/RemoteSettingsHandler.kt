package app.plasmatv.tv.remote.settings

import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.model.source.*
import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.remote.protocol.*
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.SettingText
import app.plasmatv.tv.data.RemotePartialWrite
import app.plasmatv.tv.data.SearchServerSettings
import app.plasmatv.tv.data.qualityNames
import app.plasmatv.tv.data.ownServer
import app.plasmatv.tv.data.cleanSearchAddress
import app.plasmatv.tv.data.prepend
import app.plasmatv.tv.data.removeOwn
import app.plasmatv.tv.data.setEnabled
import app.plasmatv.tv.data.secretOrigin
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Adapter owns persistence and probe resources. Cancellation must propagate from every suspend call. */
internal interface RemoteSettingsStore {
    val changes: Flow<Unit>
    val profileId: StateFlow<ProfileId?>
    suspend fun read(): AppSettings
    suspend fun write(values: Map<SettingDefinition, String>, profile: ProfileId?)
    suspend fun writeProfile(values: Map<SettingDefinition, String>, expectedRevision: Long?)
    suspend fun keys(servers: Collection<SearchServer>): Map<SearchServerId, String>
    suspend fun servers(update: (SearchServerSettings) -> SearchServerSettings, secret: Pair<SearchServerId, String?>? = null)
    suspend fun testTorrServer(settings: AppSettings)
    suspend fun testSearch(server: SearchServer, key: String): ConnectionReason
    suspend fun plasmaLogin(password: String) { throw SettingsFailure(ErrorCode.UNSUPPORTED) }
    val plasmaState: StateFlow<ConnectionReason> get() = MutableStateFlow(ConnectionReason.notConfigured)
    suspend fun connect(providerId: String): SyncConnectResult
    /** Option name in both phone languages; the adapter reads the app's string resources. */
    fun optionLabel(text: SettingText): LocalizedText
}

/** A50 settings backend composed by the application bridge.
 * The store owns atomic profile revision checks and writes.
 * The transport owns command deduplication and event cursors.
 */
internal class RemoteSettingsHandler(
    private val store: RemoteSettingsStore,
    scope: CoroutineScope,
    private val profileSnapshot: suspend () -> ProfileSnapshot,
    private val timeoutMs: Long = 15_000,
) : RemoteBackend {
    private val mutex = Mutex()
    private var revision = 0L
    private var observed: Pair<AppSettings, Map<SearchServerId, String>>? = null
    private val connectionStatuses = java.util.concurrent.ConcurrentHashMap<String, ConnectionReason>()
    // Changes invalidate a cache; a slow subscriber must always receive the latest revision.
    private val invalidations = MutableStateFlow(0L)
    override val events: Flow<BackendEvent> = invalidations.drop(1).map {
        BackendEvent("settings.changed", SettingsChangedEvent(it))
    }

    init {
        scope.launch { store.plasmaState.drop(1).collect { mutex.withLock { revision++; invalidations.value = revision } } }
        scope.launch {
            store.changes.collect { mutex.withLock { changed() } }
        }
    }

    override suspend fun snapshot(): BackendSnapshot = mutex.withLock {
        BackendSnapshot(profileSnapshot(), null, Connections(ConnectionStatus.notConfigured,
            ConnectionStatus.notConfigured, ConnectionStatus.notConfigured), Revisions(0, 0, revision))
    }

    override suspend fun operation(operationId: String, client: ClientInfo): Operation? = null

    override suspend fun execute(command: Command, client: ClientInfo): CommandOutcome = withContext(Dispatchers.IO) {
        run {
            val outcome = try {
                val result = if (command.args is SettingsTestArgs || command.args is SyncConnectArgs ||
                    (command.args as? SecretSetArgs)?.key == SettingKeys.PLASMA_PASSWORD.name || command.type == "search.servers.test") dispatch(command)
                    else mutex.withLock { changed(); dispatch(command) }
                CommandOutcome.Result(command.id, result)
            } catch (e: TimeoutCancellationException) {
                failure(command, ErrorCode.TIMEOUT, "Settings operation timed out")
            } catch (e: CancellationException) { throw e
            } catch (e: SettingsFailure) {
                CommandOutcome.Failure(command.id, e.error)
            } catch (e: InvalidSetting) {
                // Only registry keys may appear in field errors; unknown input keys are not echoed.
                failure(command, ErrorCode.BAD_REQUEST, "Invalid field: " + (SettingKeys.ALL.firstOrNull { it.name == e.key }?.name ?: "unknown"))
            } catch (e: RemotePartialWrite) {
                mutex.withLock { changed() }
                failure(command, ErrorCode.INTERNAL, (if (e.applied.isEmpty()) "Settings write failed" else "Partial settings write") + "; applied=" + e.applied.joinToString(",") + "; unapplied=" + e.unapplied.joinToString(","))
            } catch (_: Exception) {
                failure(command, ErrorCode.INTERNAL, "Settings operation failed")
            }
            outcome
        }
    }

    private suspend fun dispatch(c: Command): CommandResult {
        val profile = store.profileId.value
        return when (val args = c.args) {
            is SettingsSchemaArgs -> schema(store.read())
            is SettingsGetArgs -> SettingsGetResult(values(store.read(), args.keys))
            is SettingsUpdateArgs -> {
                val validated = SettingsValidation.validate(args.values)
                if (validated.keys.any { it.name in SharedSchema.profileSettings })
                    store.writeProfile(validated, c.expectedProfileRevision)
                else store.write(validated, profile)
                changed()
                SettingsUpdateResult(values(store.read(), null))
            }
            is SecretSetArgs -> {
                if (args.value.isEmpty() || args.value.length > 4096) fail(ErrorCode.BAD_REQUEST)
                secret(args.key, args.value, profile)
                if (args.key != SettingKeys.PLASMA_PASSWORD.name) changed()
                SecretSetResult(SecretStatus(args.key != SettingKeys.PLASMA_PASSWORD.name))
            }
            is SecretClearArgs -> {
                if (c.confirmed != true) fail(ErrorCode.CONFIRMATION_REQUIRED)
                secret(args.key, null, profile)
                changed()
                SecretClearResult(SecretStatus(false))
            }
            is SettingsTestArgs -> test(args.target, args.sourceId)
            is SyncConnectArgs -> {
                if (args.providerId != "google-drive") fail(ErrorCode.UNSUPPORTED)
                withTimeout(timeoutMs) { store.connect(args.providerId) }
            }
            is SearchServersArgs -> search(c, args)
            else -> fail(ErrorCode.UNSUPPORTED)
        }
    }

    private suspend fun secret(key: String, value: String?, profile: ProfileId?) {
        if (key == SettingKeys.PLASMA_PASSWORD.name) {
            if (value == null) fail(ErrorCode.BAD_REQUEST)
            if (store.read().plasmaSyncUrl.isEmpty()) fail(ErrorCode.NOT_CONFIGURED)
            withTimeout(timeoutMs) { store.plasmaLogin(value) }; return
        }
        val def = SettingKeys.ALL.firstOrNull { it.name == key && it.secret && it.remoteWritable }
        if (def != null) {
            if (value != null && secretOrigin(store.read().torrServerUrl) == null) fail(ErrorCode.NOT_CONFIGURED)
            store.write(mapOf(def to value.orEmpty()), profile); return
        }
        val id = key.removePrefix("search.server.").removeSuffix(".apiKey")
        val server = store.read().searchServers.servers.firstOrNull {
            key == "search.server.${it.id.value}.apiKey" && it.id.value == id && !it.isBuiltin
        } ?: fail(ErrorCode.BAD_REQUEST)
        if (value != null && (server.type != SearchServerType.JACKETT || value.isBlank())) fail(ErrorCode.BAD_REQUEST)
        store.servers({ it }, server.id to value)
    }

    private suspend fun changed() {
        // Notifications and command completion observe the same committed state. A delayed
        // notification for our own write must not account for that write a second time.
        val state = store.read()
        val next = state to store.keys(state.searchServers.servers.filterNot { it.isBuiltin })
        val previous = observed
        observed = next
        if (previous == null || previous == next) return
        connectionStatuses.clear()
        revision++
        invalidations.value = revision
    }

    private suspend fun values(s: AppSettings, requested: List<String>?): SettingsValues {
        val plain = linkedMapOf<String, JsonElement>()
        val secrets = linkedMapOf<String, SecretStatus>()
        SettingKeys.ALL.filter { it.remoteWritable }.forEach { def ->
            if (requested != null && def.name !in requested) return@forEach
            if (def.secret) secrets[def.name] = if (def == SettingKeys.PLASMA_PASSWORD) SecretStatus(false)
                else SecretStatus(s.torrServerPassword.isNotEmpty(), s.torrServerPasswordNeedsReentry)
            else plain[def.name] = value(s, def)
        }
        val keys = store.keys(s.searchServers.servers.filterNot { it.isBuiltin })
        keys.forEach { (id, key) ->
            val name = "search.server.${id.value}.apiKey"
            if (requested == null || name in requested) secrets[name] = SecretStatus(key.isNotEmpty(), id in s.searchKeysNeedReentry)
        }
        return SettingsValues(revision, plain, secrets)
    }

    private suspend fun schema(s: AppSettings): SettingsSchemaResult {
        val statuses = values(s, null).secrets
        val order = listOf("CATALOG", "SEARCH", "TORRSERVER", "PLAYBACK", "SYNC", "INTERFACE")
        val labels = listOf("Каталог" to "Catalog", "Поиск раздач" to "Torrent search", "TorrServer" to "TorrServer",
            "Воспроизведение" to "Playback", "Синхронизация" to "Sync", "Интерфейс" to "Interface")
        val fields = SettingKeys.ALL.filter { it.remoteWritable }.sortedBy { order.indexOf(it.remote!!.section) }.map { def ->
            val m = checkNotNull(def.remote)
            SettingField(key = def.name, version = 1, section = m.section, label = LocalizedText(m.ru, m.en), type = when {
                def.secret -> SettingType.secret
                def.address -> SettingType.address
                def.type == app.plasmatv.tv.data.SettingType.LIST -> SettingType.list
                def.type == app.plasmatv.tv.data.SettingType.BOOLEAN -> SettingType.boolean
                m.options.isNotEmpty() -> SettingType.choice
                def.type == app.plasmatv.tv.data.SettingType.INT -> SettingType.integer
                else -> SettingType.text
            }, scope = when {
                def.name in SharedSchema.profileSettings -> SettingScope.PROFILE
                def.scope == app.plasmatv.tv.data.SettingScope.DEVICE -> SettingScope.DEVICE
                else -> SettingScope.SHARED
            }, isSecret = def.secret, remoteWritable = true, secretStatus = statuses[def.name],
                options = m.options.map {
                    SettingOption(if (def.type == app.plasmatv.tv.data.SettingType.INT) JsonPrimitive(it.toInt()) else JsonPrimitive(it),
                        store.optionLabel(m.optionText(it)))
                }, minimum = m.minimum?.toDouble(), maximum = m.maximum?.toDouble(), description = when (def) {
                    SettingKeys.PLASMA_PASSWORD -> LocalizedText("Используется один раз для входа и не сохраняется",
                        "Used once to sign in and never saved")
                    SettingKeys.TMDB_PROXY_URL -> LocalizedText("Прокси получит ключ TMDB; используйте https",
                        "The proxy will receive your TMDB key; use https")
                    SettingKeys.AUTOPICK_QUALITY -> LocalizedText("Без отметок — любое разрешение",
                        "With no boxes checked, any resolution is allowed")
                    else -> null
                })
        }
        return SettingsSchemaResult(fields, order.mapIndexed { i, section ->
            SettingSection(section, LocalizedText(labels[i].first, labels[i].second), i, when (section) {
                "TORRSERVER" -> if (s.torrServerUrl.isBlank()) ConnectionReason.notConfigured else if (s.torrServerUser.isNotEmpty() && s.torrServerPassword.isEmpty()) ConnectionReason.passwordRequired else connectionStatuses["torrserver"]
                "SYNC" -> store.plasmaState.value
                "SEARCH" -> connectionStatuses["search"]
                else -> null
            })
        })
    }

    private suspend fun test(target: SettingsTestTarget, source: String?): SettingsTestResult = withTimeout(timeoutMs) {
        val s = store.read()
        val reason = if (target == SettingsTestTarget.torrServer) {
            if (SettingsValidation.serverUrl(s.torrServerUrl) == null) return@withTimeout SettingsTestResult(ConnectionStatus.notConfigured, ConnectionReason.notConfigured)
            try { store.testTorrServer(s); ConnectionReason.ok }
            catch (e: CancellationException) { throw e }
            catch (e: app.plasmatv.core.model.torrent.TorrentEngineException) {
                when (e.error) {
                    is app.plasmatv.core.model.torrent.TorrentEngineError.Unauthorized -> if (s.torrServerPassword.isEmpty()) ConnectionReason.passwordRequired else ConnectionReason.invalidCredentials
                    app.plasmatv.core.model.torrent.TorrentEngineError.Timeout -> ConnectionReason.timeout
                    is app.plasmatv.core.model.torrent.TorrentEngineError.UnsupportedVersion -> ConnectionReason.unsupported
                    else -> ConnectionReason.unreachable
                }
            }
            catch (_: Exception) { ConnectionReason.unreachable }
        } else {
            val server = s.searchServers.servers.firstOrNull { it.id.value == source } ?: fail(ErrorCode.NOT_FOUND)
            store.testSearch(server, store.keys(listOf(server))[server.id].orEmpty())
        }
        SettingsTestResult(if (reason == ConnectionReason.ok) ConnectionStatus.connected else ConnectionStatus.unreachable, reason)
    }.also { connectionStatuses[if (target == SettingsTestTarget.torrServer) "torrserver" else "search"] = it.reason }


    private suspend fun search(c: Command, a: SearchServersArgs): SearchServersResult {
        var status: ConnectionStatus? = null
        if (c.type == "search.servers.test") status = test(SettingsTestTarget.search, a.id).status
        else if (c.type != "search.servers.list") {
            if (c.type == "search.servers.remove" && c.confirmed != true) fail(ErrorCode.CONFIRMATION_REQUIRED)
            store.servers({ old ->
                val server = a.id?.let { id -> old.servers.firstOrNull { it.id.value == id } ?: fail(ErrorCode.NOT_FOUND) }
                when (c.type) {
                    "search.servers.add" -> {
                        val url = a.url?.let(::cleanSearchAddress) ?: fail(ErrorCode.BAD_REQUEST)
                        val type = SearchServerType.entries.firstOrNull { it.name == a.serverType } ?: fail(ErrorCode.BAD_REQUEST)
                        old.prepend(listOf(ownServer(SearchServerId.own(), url, type, safeName(a.name, url))))
                    }
                    "search.servers.update" -> {
                        val entry = server ?: fail(ErrorCode.BAD_REQUEST)
                        if (entry.isBuiltin && (a.url != null || a.name != null || a.serverType != null)) fail(ErrorCode.BAD_REQUEST)
                        val type = a.serverType?.let { value -> SearchServerType.entries.firstOrNull { it.name == value } ?: fail(ErrorCode.BAD_REQUEST) } ?: entry.type
                        val url = a.url?.let { cleanSearchAddress(it) ?: fail(ErrorCode.BAD_REQUEST) } ?: entry.baseUrl
                        val updated = old.setEnabled(entry.id, a.enabled ?: entry.enabled)
                        updated.copy(servers = updated.servers.map { if (it.id == entry.id) it.copy(baseUrl = url, type = type, name = safeName(a.name, it.name)) else it })
                    }
                    "search.servers.remove" -> {
                        val entry = server?.takeUnless { it.isBuiltin } ?: fail(ErrorCode.BAD_REQUEST)
                        old.removeOwn(entry.id)
                    }
                    "search.servers.reorder" -> {
                        val order = a.order ?: fail(ErrorCode.BAD_REQUEST)
                        if (order.size != old.servers.size || order.toSet() != old.servers.map { it.id.value }.toSet()) fail(ErrorCode.BAD_REQUEST)
                        old.copy(servers = order.mapIndexed { i, id -> old.servers.first { it.id.value == id }.copy(position = i) })
                    }
                    "search.servers.select" -> old.copy(mode = server?.takeIf { it.enabled }?.let { SearchMode.Pinned(it.id) }
                        ?: if (a.id == null) SearchMode.Auto else fail(ErrorCode.BAD_REQUEST))
                    else -> fail(ErrorCode.UNSUPPORTED)
                }
            }, if (c.type == "search.servers.remove" || c.type == "search.servers.update" && a.serverType == "JACRED")
                a.id?.let { SearchServerId(it) to null } else null)
            changed()
        }
        val settings = store.read()
        val s = settings.searchServers
        val keys = store.keys(s.servers)
        return SearchServersResult(s.servers.map { SearchServerView(it.id.value, displayName(it.name), displayAddress(it.baseUrl),
            it.type.name, it.isBuiltin, it.enabled, it.position, SecretStatus(!keys[it.id].isNullOrEmpty(), it.id in settings.searchKeysNeedReentry)) },
            (s.mode as? SearchMode.Pinned)?.serverId?.value, status)
    }

    private fun safeName(name: String?, fallback: String): String {
        if (name != null && (name.length > 100 || name.any { it.isISOControl() } || "://" in name || '@' in name)) fail(ErrorCode.BAD_REQUEST)
        return name?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
    }

    private fun failure(c: Command, code: ErrorCode, message: String) = CommandOutcome.Failure(c.id, RemoteError(code, message))
    private fun fail(code: ErrorCode): Nothing = throw SettingsFailure(code)
}

internal class SettingsFailure(code: ErrorCode, retryAfterMs: Long? = null) : Exception(code.name) {
    val error = RemoteError(code, code.name, retryAfterMs)
}

private fun value(s: AppSettings, d: SettingDefinition): JsonElement = when (d) {
    SettingKeys.PLASMA_URL -> JsonPrimitive(s.plasmaSyncUrl)
    SettingKeys.TMDB_PROXY_URL -> JsonPrimitive(displayAddress(s.tmdbProxyUrl))
    SettingKeys.TORRSERVER_URL -> JsonPrimitive(displayAddress(s.torrServerUrl))
    SettingKeys.TORRSERVER_USER -> JsonPrimitive(s.torrServerUser)
    SettingKeys.PLAYER_PACKAGE -> JsonPrimitive(s.playerPackage.orEmpty())
    SettingKeys.FRAME_RATE_AUTO -> JsonPrimitive(s.frameRateAuto)
    SettingKeys.REDUCED_MOTION -> JsonPrimitive(s.reducedMotion)
    SettingKeys.SCREENSAVER_MINUTES -> JsonPrimitive(s.screensaverMinutes)
    SettingKeys.AUTOPICK_ENABLED -> JsonPrimitive(s.autoPick.enabled)
    SettingKeys.AUTOPICK_QUALITY -> JsonArray(qualityNames(s.autoPick.qualities).map(::JsonPrimitive))
    SettingKeys.AUTOPICK_VOICES -> JsonArray(s.autoPick.voices.map { JsonPrimitive(it.name) })
    SettingKeys.AUTOPICK_LANGUAGE -> JsonPrimitive(s.autoPick.voiceLanguage)
    SettingKeys.AUTOPICK_MIN_SEEDERS -> JsonPrimitive(s.autoPick.minSeeders)
    SettingKeys.AUTOPICK_HDR -> JsonPrimitive(s.autoPick.allowHdr)
    SettingKeys.SUBTITLE_DEFAULT -> JsonPrimitive(s.subtitleDefault?.name ?: "OFF")
    SettingKeys.LANGUAGE -> JsonPrimitive(s.language)
    SettingKeys.RECO_USE_HISTORY -> JsonPrimitive(s.recoUseHistory)
    else -> error("Missing registry reader")
}

private fun displayAddress(raw: String): String = app.plasmatv.tv.data.cleanSearchAddress(raw)?.let { app.plasmatv.tv.data.sharedAddress(it) }.orEmpty()
private fun displayName(raw: String): String = if ("://" in raw || "@" in raw) displayAddress(raw) else raw
