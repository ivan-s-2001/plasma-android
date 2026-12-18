package app.plasmatv.tv.remote.settings

import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.model.source.*
import app.plasmatv.remote.protocol.*
import app.plasmatv.tv.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteSettingsTest {
    private class Store : RemoteSettingsStore {
        override val changes = MutableSharedFlow<Unit>()
        override val profileId = MutableStateFlow<ProfileId?>(ProfileId("00000000-0000-4000-8000-000000000053"))
        var settings = AppSettings("", "", emptyMap(), "", "http://192.0.2.1:8090/", "", "")
        var writes = 0
        var writtenProfile: ProfileId? = null
        val secretKeys = mutableMapOf<SearchServerId, String>()
        var waitProbe = false
        var probeCancelled = false
        var probeStarted = CompletableDeferred<Unit>()
        var partialWrite = false
        var plasmaLogins = 0
        var plasmaFailure: SettingsFailure? = null
        override suspend fun plasmaLogin(password: String) { plasmaLogins++; check(password.isNotEmpty()); plasmaFailure?.let { throw it } }
        override suspend fun read() = settings
        override suspend fun write(values: Map<SettingDefinition, String>, profile: ProfileId?) {
            writes++
            if (partialWrite) throw RemotePartialWrite(listOf("torrserver.url"), listOf("torrserver.user"))
            writtenProfile = profile
            values.forEach { (d, v) -> settings = when (d) {
                SettingKeys.TORRSERVER_URL -> settings.copy(torrServerUrl = v)
                SettingKeys.PLASMA_URL -> settings.copy(plasmaSyncUrl = v)
                SettingKeys.TORRSERVER_PASSWORD -> settings.copy(torrServerPassword = v)
                SettingKeys.TORRSERVER_USER -> settings.copy(torrServerUser = v)
                SettingKeys.LANGUAGE -> settings.copy(language = v)
                SettingKeys.AUTOPICK_QUALITY -> settings.copy(autoPick = autoPickPreferences(mapOf(
                    d.name to sharedValue(d, v),
                )))
                else -> settings
            } }
        }
        override suspend fun writeProfile(values: Map<SettingDefinition, String>, expectedRevision: Long?) {
            val profile = profileId.value ?: throw SettingsFailure(ErrorCode.NO_ACTIVE_PROFILE)
            if (expectedRevision != 7L) throw SettingsFailure(ErrorCode.PROFILE_CHANGED)
            write(values, profile)
        }
        override suspend fun keys(servers: Collection<SearchServer>) = servers.associate { it.id to secretKeys[it.id].orEmpty() }
        override suspend fun servers(update: (SearchServerSettings) -> SearchServerSettings, secret: Pair<SearchServerId, String?>?) {
            settings = settings.copy(searchServers = update(settings.searchServers))
            if (secret != null) { if (secret.second == null) secretKeys.remove(secret.first) else secretKeys[secret.first] = secret.second!! }
        }
        override suspend fun testTorrServer(settings: AppSettings) {
            if (waitProbe) try { probeStarted.complete(Unit); delay(Long.MAX_VALUE) } finally { probeCancelled = true }
        }
        override suspend fun testSearch(server: SearchServer, key: String) = ConnectionReason.ok
        override suspend fun connect(providerId: String) = SyncConnectResult("https://example.org/verify", "fixture-code")
        override fun optionLabel(text: SettingText) = TvStrings.label(text)
    }
    private val client = ClientInfo("fixture", "Test")
    private var id = 0
    private fun cmd(type: String, args: CommandArgs, revision: Long? = null, confirmed: Boolean? = null) =
        Command("test-${++id}", type, args, confirmed, revision)
    private fun handler(store: Store, scope: CoroutineScope, timeout: Long = 1000) = RemoteSettingsHandler(store, scope,
        { ProfileSnapshot(store.profileId.value?.value, 7, emptyList()) }, timeout)
    private fun code(outcome: CommandOutcome) = (outcome as CommandOutcome.Failure).error.code

    @Test fun `phone quality list round trips sorted and an empty list allows any`() = runTest {
        val s = Store()
        val h = handler(s, backgroundScope)
        val key = SettingKeys.AUTOPICK_QUALITY.name
        val schema = (h.execute(cmd("settings.schema", SettingsSchemaArgs()), client) as CommandOutcome.Result)
            .result as SettingsSchemaResult
        val field = schema.fields.single { it.key == key }
        assertEquals(app.plasmatv.remote.protocol.SettingType.list, field.type)
        assertEquals(SettingScope.PROFILE, field.scope)
        assertEquals(listOf("UHD_4K", "FULL_HD", "HD", "SD"), field.options.map { it.value.content })

        suspend fun update(vararg names: String): JsonElement? {
            val value = JsonArray(names.map(::JsonPrimitive))
            val outcome = h.execute(cmd("settings.update", SettingsUpdateArgs(mapOf(key to value)), 7), client)
            return ((outcome as CommandOutcome.Result).result as SettingsUpdateResult).settings.values[key]
        }
        assertEquals(JsonArray(listOf(JsonPrimitive("UHD_4K"), JsonPrimitive("HD"))), update("HD", "UHD_4K"))
        assertEquals(setOf(VideoResolution.UHD_4K, VideoResolution.HD), s.settings.autoPick.qualities)
        assertEquals(JsonArray(emptyList()), update())
        assertTrue(s.settings.autoPick.qualities.isEmpty())
    }

    @Test fun `plasma address is shared and password is an ephemeral login action`() = runTest {
        val s = Store(); val h = handler(s, backgroundScope)
        assertTrue(h.execute(cmd("settings.update", SettingsUpdateArgs(mapOf("sync.plasma.url" to
            JsonPrimitive("http://10.0.2.2:18081")))), client) is CommandOutcome.Result)
        val writes = s.writes
        assertTrue(h.execute(cmd("secret.set", SecretSetArgs("sync.plasma.password", java.util.UUID.randomUUID().toString())), client) is CommandOutcome.Result)
        assertEquals(1, s.plasmaLogins)
        assertEquals(writes, s.writes)
        val schema = (h.execute(cmd("settings.schema", SettingsSchemaArgs()), client) as CommandOutcome.Result).result as SettingsSchemaResult
        assertEquals(SettingScope.SHARED, schema.fields.first { it.key == "sync.plasma.url" }.scope)
        assertEquals(SettingScope.DEVICE, schema.fields.first { it.key == "sync.plasma.password" }.scope)
        assertFalse(schema.fields.first { it.key == "sync.plasma.password" }.secretStatus!!.set)
        assertFalse(schema.fields.any { it.key == "sync.plasma.token" })
    }

    @Test fun `plasma login rate limit reaches the phone with its delay`() = runTest {
        val s = Store(); val h = handler(s, backgroundScope)
        s.settings = s.settings.copy(plasmaSyncUrl = "http://10.0.2.2:18081/")
        s.plasmaFailure = SettingsFailure(ErrorCode.RATE_LIMITED, 4_000)
        val outcome = h.execute(cmd("secret.set", SecretSetArgs("sync.plasma.password", java.util.UUID.randomUUID().toString())), client)
        assertEquals(ErrorCode.RATE_LIMITED, code(outcome))
        val wire = ProtocolCodec.encodeOutcome("secret.set", outcome).toString()
        assertTrue(wire, "\"retryAfterMs\":4000" in wire)
    }

    @Test fun `schema covers exactly writable registry and excludes phone remote and service settings`() = runTest {
        val h = handler(Store(), backgroundScope)
        val schema = ((h.execute(cmd("settings.schema", SettingsSchemaArgs()), client) as CommandOutcome.Result).result as SettingsSchemaResult)
        assertEquals(SettingKeys.ALL.filter { it.remoteWritable }.map { it.name }.toSet(), schema.fields.map { it.key }.toSet())
        schema.fields.forEach { assertTrue(it.label.ru.isNotBlank()); assertTrue(it.label.en.isNotBlank()) }
        assertEquals("Прокси получит ключ TMDB; используйте https", schema.fields.first { it.key == "tmdb.proxyUrl" }.description?.ru)
        assertFalse(schema.sections.any { "REMOTE" in it.id })
        assertFalse(schema.fields.any { it.key == "tmdb.credential" || it.key == "search.lastAdapter" })
        assertEquals(SettingScope.PROFILE, schema.fields.first { it.key == "ui.language" }.scope)
    }

    @Test fun `every option is named in both languages as on the TV`() = runTest {
        val h = handler(Store(), backgroundScope)
        val schema = (h.execute(cmd("settings.schema", SettingsSchemaArgs()), client) as CommandOutcome.Result).result as SettingsSchemaResult
        fun labels(key: String) = schema.fields.first { it.key == key }.options.associate {
            (it.value as JsonPrimitive).content to (it.label.ru to it.label.en)
        }
        val options = schema.fields.flatMap { field -> field.options.map { field.key to it } }
        assertTrue(options.size > 20)
        options.forEach { (key, option) ->
            assertTrue(key, option.label.ru.isNotBlank() && option.label.en.isNotBlank())
            // No enum names or locale tags reach a person.
            listOf(option.label.ru, option.label.en).forEach { assertFalse("$key $it", Regex("[A-Z]+_[A-Z0-9_]+|^(ANY|OFF|ALWAYS|DUB|ru|uk|en)$|^[a-z]{2}-[A-Z]{2}$").containsMatchIn(it)) }
        }
        assertEquals(VoiceKind.entries.map { it.title }, VoiceKind.entries.map { labels("autopick.voices").getValue(it.name).first })
        val qualities = labels("autopick.quality")
        VideoResolution.entries.forEach { assertEquals(AutoPick.qualityLabel(it), qualities.getValue(it.name).first) }
        assertEquals(app.plasmatv.tv.ui.settings.VOICE_LANGUAGES, labels("autopick.voiceLanguage").mapValues { it.value.first })
        assertEquals(app.plasmatv.tv.ui.profile.languages, labels("ui.language").mapValues { it.value.first })
        val screensaver = labels("ui.screensaverMinutes")
        app.plasmatv.design.ScreensaverTiming.TIMEOUT_CHOICES.forEach {
            assertEquals(if (it <= 0) "Выкл" else "Через $it мин", screensaver.getValue(it.toString()).first)
        }
        assertEquals("After 5 min", screensaver.getValue("5").second)
        assertEquals("1080p" to "1080p", qualities.getValue("FULL_HD"))
    }

    @Test fun `recommendation reset is an action of the TV and not a phone field`() = runTest {
        val s = Store(); val h = handler(s, backgroundScope)
        val schema = (h.execute(cmd("settings.schema", SettingsSchemaArgs()), client) as CommandOutcome.Result).result as SettingsSchemaResult
        assertFalse(schema.fields.any { it.key == "reco.resetAt" })
        val values = (h.execute(cmd("settings.get", SettingsGetArgs()), client) as CommandOutcome.Result).result as SettingsGetResult
        assertFalse("reco.resetAt" in values.settings.values)
        assertEquals(ErrorCode.BAD_REQUEST, code(h.execute(cmd("settings.update", SettingsUpdateArgs(mapOf(
            "reco.resetAt" to JsonPrimitive("1")))), client)))
        assertEquals(0, s.writes)
    }

    @Test fun `invalid batch writes nothing and URL normalization matches TV`() = runTest {
        val s = Store(); val h = handler(s, backgroundScope)
        val bad = h.execute(cmd("settings.update", SettingsUpdateArgs(mapOf("torrserver.user" to JsonPrimitive("alice"),
            "ui.language" to JsonPrimitive("invalid"))), 7), client)
        assertEquals(ErrorCode.BAD_REQUEST, code(bad)); assertEquals(0, s.writes)
        val good = h.execute(cmd("settings.update", SettingsUpdateArgs(mapOf("torrserver.url" to JsonPrimitive("192.0.2.1:8090"),
            "torrserver.user" to JsonPrimitive("alice")))), client)
        assertTrue(good is CommandOutcome.Result); assertEquals("http://192.0.2.1:8090/", s.settings.torrServerUrl)
        assertEquals("alice", s.settings.torrServerUser)
        assertEquals(ErrorCode.BAD_REQUEST, code(h.execute(cmd("settings.update", SettingsUpdateArgs(mapOf(
            "torrserver.url" to JsonPrimitive("http://alice:credential@example.org")))), client)))
    }

    @Test fun `secret never appears in serialized schema values events or response and clear needs confirmation`() = runTest {
        val s = Store(); val h = handler(s, backgroundScope)
        val output = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.events.collect { output += ProtocolCodec.encodeEvent(RemoteEvent("test-epoch", 1, it.type, it.data)).toString() } }
        val marker = "fictional-write-only-value"
        assertFalse(SearchServersArgs(url = "http://user:$marker@example.org").toString().contains(marker))
        for ((type, args) in listOf("secret.set" to SecretSetArgs("torrserver.password", marker),
            "settings.get" to SettingsGetArgs(), "settings.schema" to SettingsSchemaArgs())) {
            val c = cmd(type, args)
            output += ProtocolCodec.encodeOutcome(type, h.execute(c, client)).toString()
        }
        assertTrue(output.any { "\"set\":true" in it })
        output.forEach { assertFalse(it.contains(marker)) }
        assertEquals(marker, s.settings.torrServerPassword)
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED, code(h.execute(cmd("secret.clear", SecretClearArgs("torrserver.password")), client)))
        assertEquals(ErrorCode.BAD_REQUEST, code(h.execute(cmd("secret.set", SecretSetArgs("torrserver.password", "")), client)))
        h.execute(cmd("secret.clear", SecretClearArgs("torrserver.password"), confirmed = true), client)
        assertEquals("", s.settings.torrServerPassword)
    }

    @Test fun `profile revision prevents writing into another active profile`() = runTest {
        val s = Store(); val h = handler(s, backgroundScope)
        val args = SettingsUpdateArgs(mapOf("ui.language" to JsonPrimitive("en-US")))
        assertEquals(ErrorCode.PROFILE_CHANGED, code(h.execute(cmd("settings.update", args, 6), client)))
        assertEquals(0, s.writes)
        h.execute(cmd("settings.update", args, 7), client)
        assertEquals(ProfileId("00000000-0000-4000-8000-000000000053"), s.writtenProfile)
        s.profileId.value = null
        assertEquals(ErrorCode.NO_ACTIVE_PROFILE, code(h.execute(cmd("settings.update", args, 7), client)))
    }

    @Test fun `probe succeeds times out and releases work on cancellation`() = runTest {
        val s = Store(); s.settings = s.settings.copy(torrServerUrl = "http://192.0.2.1:8090/")
        val h = handler(s, backgroundScope, 50)
        val success = h.execute(cmd("settings.test", SettingsTestArgs(SettingsTestTarget.torrServer)), client) as CommandOutcome.Result
        assertEquals(ConnectionStatus.connected, (success.result as SettingsTestResult).status)
        s.waitProbe = true
        assertEquals(ErrorCode.TIMEOUT, code(h.execute(cmd("settings.test", SettingsTestArgs(SettingsTestTarget.torrServer)), client)))
        assertTrue(s.probeCancelled)
        s.probeCancelled = false
        s.probeStarted = CompletableDeferred()
        val slow = handler(s, backgroundScope, 5000)
        val job = async { slow.execute(cmd("settings.test", SettingsTestArgs(SettingsTestTarget.torrServer)), client) }
        s.probeStarted.await()
        withTimeout(500) { slow.snapshot() } // A network wait cannot hold the transport's snapshot lock.
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertTrue(s.probeCancelled)
    }

    @Test fun `search commands preserve builtin constraints ordering source and write only keys`() = runTest {
        val s = Store(); val h = handler(s, backgroundScope)
        suspend fun call(action: String, a: SearchServersArgs, confirmed: Boolean? = null) =
            h.execute(cmd("search.servers.$action", a, confirmed = confirmed), client)
        assertTrue(call("add", SearchServersArgs(url = "192.0.2.2:9117", serverType = "JACKETT")) is CommandOutcome.Result)
        val own = s.settings.searchServers.servers.first()
        s.settings = s.settings.copy(searchServers = s.settings.searchServers.copy(servers = s.settings.searchServers.servers.map {
            if (it.id == own.id) it.copy(name = "http://user:fictional-hidden@host") else it
        }))
        h.execute(cmd("secret.set", SecretSetArgs("search.server.${own.id.value}.apiKey", "fictional-key")), client)
        assertEquals(ErrorCode.BAD_REQUEST, code(h.execute(cmd("secret.set", SecretSetArgs("search.server.${own.id.value}.apiKey", " ")), client)))
        assertEquals("fictional-key", s.secretKeys[own.id])
        val listed = call("list", SearchServersArgs()) as CommandOutcome.Result
        val json = ProtocolCodec.encodeOutcome("search.servers.list", listed).toString()
        assertFalse(json.contains("fictional-hidden"))
        assertFalse(json.contains("fictional-key")); assertTrue(json.contains("\"set\":true"))
        call("update", SearchServersArgs(id = own.id.value, serverType = "JACRED"))
        assertEquals(SearchServerType.JACRED, s.settings.searchServers.servers.first().type)
        assertFalse(s.secretKeys.containsKey(own.id))
        call("select", SearchServersArgs(id = own.id.value))
        assertEquals(SearchMode.Pinned(own.id), s.settings.searchServers.mode)
        call("update", SearchServersArgs(id = own.id.value, enabled = false))
        assertEquals(SearchMode.Auto, s.settings.searchServers.mode)
        val order = s.settings.searchServers.servers.reversed().map { it.id.value }
        call("reorder", SearchServersArgs(order = order))
        assertEquals(order, s.settings.searchServers.servers.map { it.id.value })
        assertEquals(ErrorCode.BAD_REQUEST, code(call("update", SearchServersArgs(id = "builtin.jac.red", url = "http://example.org"))))
        assertEquals(ErrorCode.BAD_REQUEST, code(call("remove", SearchServersArgs(id = "builtin.jac.red"), true)))
        call("remove", SearchServersArgs(id = own.id.value), true)
        assertFalse(s.secretKeys.containsKey(own.id))
    }

    @Test fun `unsupported command has no mutation`() = runTest {
        val s = Store(); val h = handler(s, backgroundScope)
        val c = cmd("catalog.search", CatalogSearchArgs("fixture"))
        assertEquals(ErrorCode.UNSUPPORTED, code(h.execute(c, client))); assertEquals(0, s.writes)
    }

    @Test fun `partial IO write reports only applied and unapplied keys`() = runTest {
        val s = Store(); s.partialWrite = true
        val h = handler(s, backgroundScope)
        val result = h.execute(cmd("settings.update", SettingsUpdateArgs(mapOf("torrserver.url" to JsonPrimitive("192.0.2.1"),
            "torrserver.user" to JsonPrimitive("fixture-user")))), client)
        assertEquals(ErrorCode.INTERNAL, code(result))
        val wire = ProtocolCodec.encodeOutcome("settings.update", result).toString()
        assertTrue(wire.contains("applied=torrserver.url; unapplied=torrserver.user"))
        assertFalse(wire.contains("fixture-user"))
    }
    @Test fun `one committed write and its delayed notification advance revision once`() = runTest {
        val s = Store()
        val h = handler(s, backgroundScope)
        val events = mutableListOf<BackendEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.events.toList(events) }
        runCurrent()
        val before = h.snapshot().revisions.settings
        val result = h.execute(cmd("settings.update", SettingsUpdateArgs(mapOf(
            "torrserver.user" to JsonPrimitive("revision-test")))), client) as CommandOutcome.Result
        val revision = (result.result as SettingsUpdateResult).settings.revision
        assertEquals(before + 1, revision)
        s.changes.emit(Unit)
        runCurrent()
        assertEquals(revision, h.snapshot().revisions.settings)
        assertEquals(listOf(revision), events.map { (it.data as SettingsChangedEvent).revision })
        // An edit made by the TV still invalidates the remote state once.
        s.settings = s.settings.copy(torrServerUser = "tv-edit")
        s.changes.emit(Unit)
        runCurrent()
        assertEquals(revision + 1, h.snapshot().revisions.settings)
    }

}
