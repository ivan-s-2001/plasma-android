package app.plasmatv.tv.remote.settings

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.plasmatv.design.PlasmaTheme
import app.plasmatv.remote.protocol.*
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.ui.settings.SettingsScreen
import app.plasmatv.tv.ui.settings.SettingField
import app.plasmatv.design.OptionSheet
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.*
import app.plasmatv.tv.remote.RemoteBackendImpl
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.data.profile.PinResult
import app.plasmatv.core.model.profile.ProfileColor

/** Uses only a fictional password in an assigned disposable emulator. Prints no input values. */
class RemoteSettingsProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            val app = (activity.application as PlasmaApp).container
            runBlocking {
                profileAndRevisionRegression(app)
                fixtureRouting(app)
                val backend = app.remoteBackend
                val events = mutableListOf<String>()
                val collector = launch(start = CoroutineStart.UNDISPATCHED) { backend.events.collect {
                    events += ProtocolCodec.encodeEvent(RemoteEvent("probe", 1, it.type, it.data)).toString()
                } }
                val client = ClientInfo("emulator-probe", "Probe")
                val marker = "a53-" + "fictional-" + "password-probe"
                check(backend.execute(Command("a53-mixed", "settings.update", SettingsUpdateArgs(mapOf(
                    "torrserver.url" to JsonPrimitive("192.0.2.1:8090"),
                    "torrserver.user" to JsonPrimitive("a53-user")
                ))), client) is CommandOutcome.Result)
                val set = backend.execute(Command("a53-set", "secret.set", SecretSetArgs("torrserver.password", marker)), client)
                check(set is CommandOutcome.Result)
                val get = backend.execute(Command("a53-get", "settings.get", SettingsGetArgs()), client)
                val wire = ProtocolCodec.encodeOutcome("settings.get", get).toString()
                check(!wire.contains(marker))
                check((get as CommandOutcome.Result).result.let { it as SettingsGetResult }.settings.secrets.getValue("torrserver.password").set)
                check(app.settings.current().torrServerPassword == marker)
                check(!ProtocolCodec.json.encodeToString(BackendSnapshot.serializer(), backend.snapshot()).contains(marker))
                check(events.none { marker in it })
                check(backend.snapshot().revisions.settings >= 1)
                check(backend.execute(Command("origin-change", "settings.update", SettingsUpdateArgs(mapOf(
                    "torrserver.url" to JsonPrimitive("192.0.2.2:8090")
                ))), client) is CommandOutcome.Result)
                val detached = backend.execute(Command("origin-get", "settings.get", SettingsGetArgs()), client) as CommandOutcome.Result
                check(!(detached.result as SettingsGetResult).settings.secrets.getValue("torrserver.password").set)
                check(events.none { marker in it })
                // Restore the fictional credential for the native auth mask check below.
                check(backend.execute(Command("restore", "secret.set", SecretSetArgs("torrserver.password", marker)), client) is CommandOutcome.Result)
                collector.cancelAndJoin()
                val persisted = app.settings.current()
                val xml = targetContext.filesDir.resolve("datastore/settings.preferences_pb")
                check(!xml.readBytes().toString(Charsets.ISO_8859_1).contains(marker))
                runOnMainSync {
                    activity.setContent {
                        val settings by app.settings.settings.collectAsState(initial = persisted)
                        PlasmaTheme {
                            SettingsScreen(app, settings, "TORRSERVER")
                            // The same native fields and mask as TorrServerSection's private auth sheet.
                            // Compose them directly: UI navigation is outside this storage/contract probe.
                            settings?.let { saved ->
                                OptionSheet("Авторизация", {}) {
                                    SettingField("Логин", saved.torrServerUser, {})
                                    SettingField("Пароль", saved.torrServerPassword, {}, secret = true, revealTail = false)
                                }
                            }
                        }
                    }
                }
                delay(2000)
                val image = checkNotNull(uiAutomation.takeScreenshot())
                targetContext.filesDir.resolve("a53-auth.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
            }
            result.putString("stream", "RemoteSettingsProbe PASS: mixed update, secret.set, Keystore ciphertext, settings.get write-only, native auth field host rendered\n")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "RemoteSettingsProbe FAILED: ${e.javaClass.simpleName}\n" + e.stackTrace.take(5).joinToString("\n"))
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun profileAndRevisionRegression(app: AppContainer) = coroutineScope {
        app.profileSetup.await()
        val first = app.profiles.profiles.first().first()
        check(app.activateProfile(first.id) == PinResult.Accepted)
        val second = app.profiles.create("W9 regression", ProfileColor.mint)
        val backend = app.remoteBackend
        val client = ClientInfo("regression", "Regression")
        check(app.activateProfile(second) == PinResult.Accepted)
        val secondLanguage = app.settings.current().language
        check(app.activateProfile(first.id) == PinResult.Accepted)
        val revision = backend.snapshot().profile.revision
        val original = app.settings.current().language
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val realStore = ApplicationSettingsStore(app)
        val pausedStore = object : RemoteSettingsStore by realStore {
            override suspend fun writeProfile(values: Map<app.plasmatv.tv.data.SettingDefinition, String>, expectedRevision: Long?) {
                entered.complete(Unit)
                release.await() // Switch after accepting the request, before the guarded write.
                realStore.writeProfile(values, expectedRevision)
            }
        }
        val handler = RemoteSettingsHandler(pausedStore, app.appScope, { backend.snapshot().profile })
        val bridge = RemoteBackendImpl(app, settingsBackend = handler)
        val write = async {
            bridge.execute(Command("race", "settings.update", SettingsUpdateArgs(mapOf(
                "ui.language" to JsonPrimitive(if (original == "ru-RU") "en-US" else "ru-RU")
            )), expectedProfileRevision = revision), client)
        }
        withTimeout(5000) { entered.await() }
        check(app.activateProfile(second) == PinResult.Accepted)
        release.complete(Unit)
        check((write.await() as CommandOutcome.Failure).error.code == ErrorCode.PROFILE_CHANGED)
        check(app.settings.current().language == secondLanguage) { "Stale write reached the new profile" }
        check(app.activateProfile(first.id) == PinResult.Accepted)
        val events = mutableListOf<Long>()
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            backend.events.filter { it.type == "settings.changed" }.collect { events += (it.data as SettingsChangedEvent).revision }
        }
        delay(300) // Drain profile-switch invalidations before measuring one device write.
        events.clear()
        val before = backend.snapshot().revisions.settings
        val result = backend.execute(Command("revision", "settings.update", SettingsUpdateArgs(mapOf(
            "torrserver.user" to JsonPrimitive("w9-revision-test")
        ))), client) as CommandOutcome.Result
        val after = (result.result as SettingsUpdateResult).settings.revision
        delay(300) // Include the real DataStore/Room notification for this write.
        check(after == before + 1)
        check(backend.snapshot().revisions.settings == after)
        check(events == listOf(after)) { "One write emitted more than one revision" }
        observer.cancelAndJoin()
    }

    /** Fixtures contain illustrative data; this verifies exact wire preservation at the composition seam. */
    private suspend fun fixtureRouting(app: AppContainer) = coroutineScope {
        val snapshot = app.remoteBackend.snapshot()
        val fixtureEvents = MutableSharedFlow<BackendEvent>()
        var expected: CommandOutcome? = null
        val delegate = object : RemoteBackend {
            override val events = fixtureEvents
            override suspend fun snapshot() = snapshot.copy(revisions = snapshot.revisions.copy(settings = 53))
            override suspend fun operation(operationId: String, client: ClientInfo): Operation? = null
            override suspend fun execute(command: Command, client: ClientInfo) = checkNotNull(expected)
        }
        val bridge = RemoteBackendImpl(app, settingsBackend = delegate)
        val names = context.assets.list("commands")!!.filter { it.endsWith(".request.json") &&
            (it.startsWith("settings.") || it.startsWith("secret.") || it.startsWith("search.servers.") || it.startsWith("sync.")) }
        check(names.size == 14)
        for (name in names) {
            val request = context.assets.open("commands/$name").bufferedReader().use { it.readText() }
            val command = (ProtocolCodec.decodeCommand(request) as CommandDecode.Valid).command
            val response = context.assets.open("commands/" + name.replace(".request.", ".response.")).bufferedReader().use { it.readText() }
            val wire = ProtocolCodec.json.parseToJsonElement(response).jsonObject
            expected = ProtocolCodec.decodeOutcome(command.type, wire)
            check(ProtocolCodec.encodeOutcome(command.type, bridge.execute(command, ClientInfo("fixture", "Fixture"))) == wire) { command.type }
        }
        check(bridge.snapshot().revisions.settings == 53L)
        val event = async(start = CoroutineStart.UNDISPATCHED) { bridge.events.first { it.type == "settings.changed" } }
        fixtureEvents.emit(BackendEvent("settings.changed", SettingsChangedEvent(54)))
        check(withTimeout(5000) { event.await() }.data == SettingsChangedEvent(54))
    }

}
