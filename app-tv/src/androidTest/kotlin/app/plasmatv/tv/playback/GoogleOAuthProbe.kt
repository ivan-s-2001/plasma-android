package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.os.Bundle
import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.googledrive.*
import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.tv.BuildConfig
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.AndroidCredentialFile
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.sync.SyncSwitchPromptHost
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Actual HTTP + Android Keystore with runtime-generated synthetic credentials. No Google account or personal DB. */
class GoogleOAuthProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); super.onCreate(arguments); start() }
    override fun onStart() {
        val report = Bundle()
        try {
            val phase = args.getString("phase") ?: "flow"
            if (phase == "window") recoveryWindow() else runBlocking(Dispatchers.IO) { runProbe(phase) }
            report.putString("stream", "GoogleOAuthProbe ${args.getString("phase") ?: "flow"} PASS\n")
            finish(Activity.RESULT_OK, report)
        } catch (e: Throwable) {
            report.putString("stream", "GoogleOAuthProbe FAILED ${e.javaClass.simpleName}\n")
            finish(Activity.RESULT_CANCELED, report)
        }
    }
    private fun recoveryWindow() {
        check(BuildConfig.GOOGLE_CLIENT_ID == WINDOW_CLIENT)
        val app = targetContext.applicationContext as PlasmaApp
        val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
        runOnMainSync {
            activity.setContent { PlasmaTheme { SyncSwitchPromptHost(app.container, playerOnScreen = false) } }
        }
        fun root(): AccessibilityNodeInfo? {
            if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
            return uiAutomation.rootInActiveWindow
        }
        fun AccessibilityNodeInfo.nodes(): Sequence<AccessibilityNodeInfo> = sequence {
            yield(this@nodes)
            for (index in 0 until childCount) getChild(index)?.let { yieldAll(it.nodes()) }
        }
        fun await(predicate: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (!predicate()) {
                check(SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(100)
            }
        }
        fun shows(label: String) = root()?.nodes()?.any { it.text?.toString() == label } == true
        fun focuses(label: String) = root()?.nodes()?.any { node ->
            node.isFocused && node.nodes().any { it.text?.toString() == label }
        } == true
        fun screenshot(name: String) {
            File(targetContext.filesDir, name).outputStream().use {
                checkNotNull(uiAutomation.takeScreenshot()).compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }

        val resources = targetContext.createConfigurationContext(Configuration(targetContext.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ru-RU"))
        }).resources
        val title = resources.getString(R.string.profile_onb_sync_reauth)
        val login = resources.getString(R.string.sync_switch_sign_in)
        val disconnect = resources.getString(R.string.sync_switch_disconnect)
        await { shows(title) && focuses(login) }
        check(!shows(resources.getString(R.string.sync_switch_error)))
        screenshot("google-reauth-login.png")
        sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        await { focuses(disconnect) }
        screenshot("google-reauth-disconnect.png")
        sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await { !shows(title) && app.container.googleSync.authState.value.phase == ProviderAuthPhase.SIGNED_OUT }
        runBlocking(Dispatchers.IO) {
            check(GoogleTokenVault(AndroidCredentialFile(targetContext, GOOGLE_GRANT)).load() == null)
        }
        runOnMainSync { activity.finish() }
    }

    private suspend fun runProbe(phase: String) = coroutineScope {
        val name = "google-oauth-probe.enc"
        val vault = GoogleTokenVault(AndroidCredentialFile(targetContext, name))
        when (phase) {
            "seed-window" -> {
                check(BuildConfig.GOOGLE_CLIENT_ID == WINDOW_CLIENT)
                val expired = OAuthGrant(WINDOW_CLIENT, UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0, reauthRequired = true)
                GoogleTokenVault(AndroidCredentialFile(targetContext, GOOGLE_GRANT)).save(expired)
            }
            "persist" -> vault.save(OAuthGrant("probe-client", UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(), System.currentTimeMillis() + 3_600_000))
            "restore" -> {
                val original = vault.load() ?: error("no persisted credential")
                val api = object : DeviceOAuthApi {
                    override suspend fun start(): DeviceCode = error("network not needed")
                    override suspend fun poll(code: DeviceCode): Poll = error("network not needed")
                    override suspend fun refresh(refreshToken: String): Tokens = error("network not needed")
                    override suspend fun revoke(token: String) = Unit
                }
                val session = DeviceAuthSession(api, vault, "probe-client"); session.restore()
                check(session.state.value.phase == ProviderAuthPhase.AUTHORIZED)
                check(session.tokenFor(original.credentialId).current() == original.accessToken)
                val raw = targetContext.noBackupFilesDir.resolve(name).readText()
                check(!raw.contains(original.accessToken) && !raw.contains(original.refreshToken))
                vault.clear()
            }
            "flow" -> {
                vault.clear()
                Fixture().use { fixture ->
                    val time = AtomicLong(0)
                    val api = GoogleDeviceOAuth(OkHttpClient(), "probe-client", fixture.secret, api = fixture.url.toHttpUrl())
                    val session = DeviceAuthSession(api, vault, "probe-client", clock = time::get, elapsed = time::get, sleep = { time.addAndGet(it) })
                    session.authorize()
                    check(session.state.value.phase == ProviderAuthPhase.AUTHORIZED)
                    check(time.get() == 20_000L && fixture.polls.get() == 3)
                    val credential = session.credentialId()!!
                    time.set(400_000)
                    val token = session.tokenFor(credential)
                    val concurrent = (1..12).map { async { token.current() } }.awaitAll()
                    check(concurrent.distinct().size == 1 && fixture.refreshes.get() == 1)
                    val disk = GoogleTokenVault(AndroidCredentialFile(targetContext, name)).load()!!
                    check(disk.refreshToken == fixture.refresh && disk.accessToken == fixture.newAccess)
                    val raw = targetContext.noBackupFilesDir.resolve(name).readText()
                    check(!raw.contains(disk.accessToken) && !raw.contains(disk.refreshToken))
                    session.revoke()
                    check(vault.load() == null && fixture.revokes.get() == 1)
                    check(fixture.protocolValid)
                }
                Fixture(stall = true).use { fixture ->
                    val api = GoogleDeviceOAuth(OkHttpClient(), "probe-client", fixture.secret, api = fixture.url.toHttpUrl())
                    val job = launch { api.start() }
                    withContext(Dispatchers.IO) { check(fixture.request.await(5, TimeUnit.SECONDS)) }
                    delay(100)
                    withTimeout(2000) { job.cancelAndJoin() }
                }
            }
            else -> error("unknown phase")
        }
    }
    private companion object {
        const val WINDOW_CLIENT = "tv-bug-1-emulator-fixture"
        const val GOOGLE_GRANT = "sync-google-grant.enc"
    }

    private class Fixture(private val stall: Boolean = false) : AutoCloseable {
        val secret = UUID.randomUUID().toString(); val refresh = UUID.randomUUID().toString()
        private val access = UUID.randomUUID().toString(); val newAccess = UUID.randomUUID().toString()
        private val code = UUID.randomUUID().toString()
        val polls = AtomicInteger(); val refreshes = AtomicInteger(); val revokes = AtomicInteger()
        val request = CountDownLatch(1); private val release = CountDownLatch(1)
        private val listener = ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        val url get() = "http://127.0.0.1:${listener.localPort}/"
        @Volatile private var stopped = false
        @Volatile var protocolValid = true; private set
        @Volatile private var current: Socket? = null
        private val thread = Thread {
            while (!stopped) try {
                listener.accept().use { socket -> current = socket; handle(socket) }; current = null
            } catch (_: Exception) { if (!stopped) protocolValid = false }
        }.apply { isDaemon = true; start() }
        private fun handle(socket: Socket) {
            socket.soTimeout = 5000
            val input = socket.getInputStream().bufferedReader()
            val first = input.readLine().split(' ')
            val path = first[1]; var length = 0
            while (true) {
                val line = input.readLine() ?: return
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
            }
            require(length in 0..32_768)
            val body = CharArray(length); var offset = 0
            while (offset < length) { val n = input.read(body, offset, length - offset); require(n > 0); offset += n }
            val form = String(body).split('&').associate { val p = it.split('=', limit = 2); URLDecoder.decode(p[0], "UTF-8") to URLDecoder.decode(p.getOrElse(1) { "" }, "UTF-8") }
            request.countDown()
            val output = socket.getOutputStream()
            if (stall) {
                output.write("HTTP/1.1 200 OK\r\nContent-Length: 1\r\nConnection: close\r\n\r\n".toByteArray()); output.flush(); release.await(30, TimeUnit.SECONDS); return
            }
            var status = 200
            val json = when(path) {
                "/device/code" -> {
                    protocolValid = protocolValid && form["scope"] == GoogleDeviceOAuth.SCOPE && form["client_id"] == "probe-client"
                    buildJsonObject { put("device_code", code); put("user_code", "TEST CODE"); put("verification_url", "https://www.google.com/device"); put("expires_in", 100); put("interval", 5) }.toString()
                }
                "/token" -> {
                    protocolValid = protocolValid && form["client_secret"] == secret
                    if (form["grant_type"] == "refresh_token") {
                        refreshes.incrementAndGet(); protocolValid = protocolValid && form["refresh_token"] == refresh
                        buildJsonObject { put("access_token", newAccess); put("expires_in", 3600); put("token_type", "Bearer") }.toString()
                    } else {
                        protocolValid = protocolValid && form["device_code"] == code && form["grant_type"] == "urn:ietf:params:oauth:grant-type:device_code"
                        when(polls.incrementAndGet()) {
                            1 -> { status = 428; "{\"error\":\"authorization_pending\"}" }
                            2 -> { status = 403; "{\"error\":\"slow_down\"}" }
                            else -> buildJsonObject { put("access_token", access); put("refresh_token", refresh); put("expires_in", 300); put("token_type", "Bearer") }.toString()
                        }
                    }
                }
                "/revoke" -> { revokes.incrementAndGet(); protocolValid = protocolValid && form["token"] == refresh; "" }
                else -> { status = 404; "{}" }
            }
            val bytes = json.toByteArray()
            output.write("HTTP/1.1 $status Result\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray()); output.write(bytes); output.flush()
        }
        override fun close() { stopped = true; release.countDown(); runCatching { current?.close() }; runCatching { listener.close() }; thread.join(2000) }
    }
}
