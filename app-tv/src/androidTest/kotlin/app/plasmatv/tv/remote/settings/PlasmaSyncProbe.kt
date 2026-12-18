package app.plasmatv.tv.remote.settings

import android.app.Instrumentation
import android.os.Bundle
import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.sync.AndroidCredentialFile
import app.plasmatv.providers.sync.plasmasync.*
import app.plasmatv.remote.protocol.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Credentials supplied externally, results contain booleans only. Assigned disposable tv34 only. */
class PlasmaSyncProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) { args = checkNotNull(arguments); super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        var stage = "application"
        try {
            runBlocking {
                val activity = startActivitySync(android.content.Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                val app = (activity.application as PlasmaApp).container
                delay(1000) // allow the normal process-start credential restore to finish
                stage = "httpPolicy"
                val legacyUrl = "http://0177.0.0.1/".toHttpUrl()
                check(PlasmaSyncClient.httpConnectionUrl(legacyUrl).host == "127.0.0.1")
                val publicUrl = "http://[::ffff:203.0.113.9]/".toHttpUrl()
                val refusal = runCatching { PlasmaSyncClient.httpConnectionUrl(publicUrl) }.exceptionOrNull()
                check(refusal is SyncFailure && refusal.reason == SyncError.HTTPS_REQUIRED)
                result.putBoolean("httpLiteralPolicy", true)
                stage = "sharedAddressSpace"
                for (ip in listOf("100.64.0.1", "100.127.255.254")) {
                    val url = "http://$ip/"
                    check(PlasmaSyncClient.httpConnectionUrl(url.toHttpUrl()).host == ip)
                    check(SettingsValidation.validate(mapOf(SettingKeys.PLASMA_URL.name to JsonPrimitive(url)))[SettingKeys.PLASMA_URL] == url)
                }
                for (ip in listOf("100.63.255.255", "100.128.0.0")) {
                    val url = "http://$ip/"
                    val failure = runCatching { PlasmaSyncClient.httpConnectionUrl(url.toHttpUrl()) }.exceptionOrNull()
                    check(failure is SyncFailure && failure.reason == SyncError.HTTPS_REQUIRED)
                    check(runCatching { SettingsValidation.validate(mapOf(SettingKeys.PLASMA_URL.name to JsonPrimitive(url))) }
                        .exceptionOrNull() is InvalidSetting)
                }
                result.putBoolean("sharedAddressSpace", true)
                stage = "discovery"
                val discovered = app.plasmaSyncDiscovery.discover()
                val expectedPort = args.getString("address")!!.toHttpUrl().port
                val selected = discovered.firstOrNull { it.url.toHttpUrl().port == expectedPort }
                result.putBoolean("mdnsFound", selected != null)
                val password = checkNotNull(args.getString("password"))
                val address = selected?.url ?: checkNotNull(args.getString("address"))
                val h = RemoteSettingsHandler(ApplicationSettingsStore(app), app.appScope,
                    { ProfileSnapshot(null, 0, emptyList()) }, 60_000)
                val client = ClientInfo("plasma-probe", "Probe")
                stage = "address"
                check(h.execute(Command("ps-url", "settings.update", SettingsUpdateArgs(mapOf(
                    SettingKeys.PLASMA_URL.name to JsonPrimitive(address)))), client) is CommandOutcome.Result)
                stage = "serverName"
                val name = selected?.name ?: "Семейный сервер"
                app.settings.setPlasmaSyncServer(address, name)
                check(app.settings.current().plasmaSyncName == name)
                val sharedName = app.sync.core.nonProgressRecords().single { it.address.entity == SettingKeys.PLASMA_NAME.name }
                check(sharedName.value.toString().contains(name))
                stage = "loginRateLimit"
                val rejected = h.execute(Command("ps-wrong", "secret.set", SecretSetArgs(
                    SettingKeys.PLASMA_PASSWORD.name, java.util.UUID.randomUUID().toString())), client)
                check(rejected is CommandOutcome.Failure && rejected.error.code == ErrorCode.UNAUTHORIZED)
                val limited = h.execute(Command("ps-limited", "secret.set", SecretSetArgs(
                    SettingKeys.PLASMA_PASSWORD.name, password)), client)
                check(limited is CommandOutcome.Failure && limited.error.code == ErrorCode.RATE_LIMITED)
                val retryAfterMs = checkNotNull(limited.error.retryAfterMs)
                check(retryAfterMs in 1..32_000)
                result.putBoolean("phoneLoginRateLimit", true)
                delay(retryAfterMs)
                stage = "login"
                check(h.execute(Command("ps-login", "secret.set", SecretSetArgs(SettingKeys.PLASMA_PASSWORD.name, password)), client) is CommandOutcome.Result)
                stage = "keystore"
                val file = AndroidCredentialFile(targetContext, "sync-plasma-grant.enc")
                val grant = checkNotNull(PlasmaSyncTokenVault(file).load())
                check(grant.token.isNotEmpty())
                val bytes = targetContext.noBackupFilesDir.resolve("sync-plasma-grant.enc").readText()
                check(!bytes.contains(grant.token) && !bytes.contains(password))
                val preferences = targetContext.filesDir.resolve("datastore").walkTopDown().filter { it.isFile }.toList()
                check(preferences.none { String(it.readBytes()).contains(password) })
                app.plasmaSync.pause()
                val restored = PlasmaSyncProvider(okhttp3.OkHttpClient(), PlasmaSyncTokenVault(file))
                restored.restore()
                check(restored.serverId() == grant.serverId)
                check(restored.devices().isNotEmpty())
                val get = h.execute(Command("ps-get", "settings.get", SettingsGetArgs()), client)
                val wire = ProtocolCodec.encodeOutcome("settings.get", get).toString()
                check(!wire.contains(password) && !wire.contains(grant.token))
                check(!(get as CommandOutcome.Result).result.let { it as SettingsGetResult }.settings.secrets.getValue("sync.plasma.password").set)
                result.putBoolean("loginAndKeystoreRestore", true)
                stage = "addressHint"
                // The shared address is only a hint for a TV without a sign-in: the token and the own address stay.
                app.settings.set(SettingKeys.PLASMA_URL, "https://example.org/")
                delay(5000)
                check(app.plasmaSyncProvider.authenticatedAddress() == grant.address)
                check(PlasmaSyncTokenVault(file).load()?.token == grant.token)
                check(app.settings.current().plasmaSyncDeviceUrl == grant.address)
                check(app.settings.current().plasmaSyncName == null)
                result.putBoolean("addressHintKeepsDeviceGrant", true)
                result.putBoolean("sharedServerName", true)
            }
            finish(0, result)
        } catch (e: Exception) { result.putString("failure", "$stage:${e.javaClass.simpleName}"); finish(1, result) }
    }
}
