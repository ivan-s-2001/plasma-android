package app.plasmatv.tv.ui.sync

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.design.PlasmaColors
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncRateLimitFailure
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncServer
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.DiscoveredPlasmaSyncServer
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.sync.PlasmaSyncDevice
import app.plasmatv.tv.ui.PlasmaTheme
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

private const val SERVER = "Тестовый сервер синхронизации"
private const val DEVICE = "Телевизор в детской комнате на втором этаже (запасной)"
private const val HOME = "http://192.0.2.10:8080/"

private fun at(date: LocalDate, hour: Int, minute: Int) =
    date.atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/**
 * Remote-control walk through every state of the Plasma Sync panel with synthetic data and the longest names
 * of the mockups: asserts the focused node after each key and saves a screenshot per state to
 * `files/ps-ui/`. No network, no app data.
 *
 * `-e mode seed` instead adds one favorite to the app's own data, so that a sign-in meets data on both sides;
 * only for a disposable emulator. `-e mode state` reports, after a normal start, which Plasma Sync address this
 * TV works with, the shared one, and whether the route is on; no secrets. With `-e hint URL` it first writes
 * that shared address, as a sync from another TV would.
 */
class PlasmaSyncUiProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); super.onCreate(arguments); start() }

    private class Fake : PlasmaSyncActions {
        override var signedIn = false
        var found = CompletableDeferred(listOf(
            DiscoveredPlasmaSyncServer(SERVER, HOME, "1.0.0"),
            DiscoveredPlasmaSyncServer("plasma-sync", "http://192.0.2.24:8080/", "1.0.0")))
        var checkError: Exception? = null
        var loginError: Exception? = null
        var loginHangs = false
        var choice: PendingChoice? = null
        // The moments of the mockups, so that screenshots compare line for line.
        var devices = listOf(
            PlasmaSyncDevice("tv", "Гостиная", true, System.currentTimeMillis()),
            PlasmaSyncDevice("kids", DEVICE, false, at(LocalDate.now().minusDays(1), 21, 40)),
            PlasmaSyncDevice("bed", "Спальня", false, at(LocalDate.of(2026, 12, 5), 19, 12)))

        override suspend fun saved() = SavedPlasmaServer(if (signedIn) HOME else "", if (signedIn) SERVER else null, DEVICE)
        override suspend fun discover() = found.await()
        override suspend fun check(address: String): PlasmaSyncServer {
            checkError?.let { throw it }
            return PlasmaSyncServer("srv", "1.0.0", address)
        }
        override suspend fun login(address: String, serverName: String?, password: String, deviceName: String): PendingChoice? {
            if (loginHangs) awaitCancellation()
            loginError?.let { throw it }
            signedIn = true
            return choice
        }
        override suspend fun saveDeviceName(name: String) = Unit
        override suspend fun connect() = choice
        override suspend fun devices() = devices
        override suspend fun revoke(deviceId: String) { devices = devices.filterNot { it.id == deviceId } }
        override suspend fun pause() = Unit
        override suspend fun signOut() = Unit
        override fun syncNow() = Unit
    }

    private lateinit var activity: ComponentActivity
    private var generation = 0
    private var closed = 0
    private val passed = mutableListOf<String>()
    private lateinit var shots: File

    override fun onStart() {
        val result = Bundle()
        var code = -1
        try {
            when (args.getString("mode")) {
                "seed" -> seed()
                "state" -> state()
                else -> walk()
            }
            result.putString("checks", passed.joinToString("\n"))
            result.putInt("passed", passed.size)
        } catch (e: Throwable) {
            code = 0
            runCatching { shot("failure") }
            result.putString("passedBefore", passed.joinToString("\n"))
            result.putString("failure", e.message ?: e.javaClass.name)
        }
        finish(code, result)
    }

    private fun seed() = runBlocking {
        val app = (launch().application as PlasmaApp).container
        app.profileSetup.await()
        if (app.currentProfile.id.value == null) {
            val profiles = app.profiles.profiles.first()
            val id = profiles.firstOrNull()?.id ?: app.profiles.create("QA", ProfileColor.lavender)
            app.activateProfile(id)
        }
        app.favorites.toggle(MediaSummary(MediaId.tmdb(MediaType.MOVIE, args.getString("title")?.toLong() ?: 550L), "Fixture",
            originalTitle = null, year = null, overview = null, genres = emptyList(), rating = null, artwork = Artwork(posterUrl = null, backdropUrl = null)))
        SystemClock.sleep(1500)
        passed += "favorite stored"
    }

    private fun state() = runBlocking {
        val app = (launch().application as PlasmaApp).container
        // Restore of the stored grant and the check of the shared address run at process start.
        SystemClock.sleep(8000)
        args.getString("hint")?.let {
            app.settings.set(SettingKeys.PLASMA_URL, it)
            SystemClock.sleep(8000)
        }
        passed += "own=${app.plasmaSyncProvider.authenticatedAddress()}"
        passed += "shared=${app.settings.current().plasmaSyncUrl}"
        passed += "device=${app.settings.current().plasmaSyncDeviceUrl}"
        passed += "enabled=${app.plasmaSync.enabled.value}"
        passed += "auth=${app.plasmaSync.authState.value}"
    }

    private fun launch() = startActivitySync(Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as ComponentActivity

    private fun show(fake: Fake, route: PlasmaRoute = PlasmaRoute()) =
        host { PlasmaSyncPanel(fake, route, reauth = false) { closed++ } }

    private fun host(content: @androidx.compose.runtime.Composable () -> Unit) {
        generation++
        val id = generation
        closed = 0
        // Remove the previous dialog first: a new panel must not inherit its window.
        runOnMainSync { activity.setContent { } }
        waitForIdleSync()
        SystemClock.sleep(300)
        runOnMainSync {
            activity.setContent {
                PlasmaTheme {
                    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                        key(id) { content() }
                    }
                }
            }
        }
        settle()
    }

    private fun settle() {
        waitForIdleSync()
        SystemClock.sleep(700)
    }

    private fun press(vararg keys: Int) = keys.forEach { sendKeyDownUpSync(it); settle() }
    private fun ok() = press(KeyEvent.KEYCODE_DPAD_CENTER)
    private fun up(times: Int = 1) = repeat(times) { press(KeyEvent.KEYCODE_DPAD_UP) }
    private fun down(times: Int = 1) = repeat(times) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
    private fun back() = press(KeyEvent.KEYCODE_BACK)

    private fun root(): AccessibilityNodeInfo? {
        // The client-side cache lags behind focus changes made by the keys just sent.
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow?.also { it.refresh() }
    }

    private fun texts(node: AccessibilityNodeInfo?, into: MutableList<String>) {
        if (node == null) return
        (node.text ?: node.contentDescription)?.let { into += it.toString().replace("​", "") }
        for (i in 0 until node.childCount) texts(node.getChild(i), into)
    }

    private fun focusedNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        for (i in 0 until node.childCount) focusedNode(node.getChild(i))?.let { return it }
        return node.takeIf { it.isFocused }
    }

    private fun focused(): String = mutableListOf<String>().also {
        texts(focusedNode(root()), it)
    }.joinToString(" | ")

    private fun screen(): String = mutableListOf<String>().also { texts(root(), it) }.joinToString(" | ")

    private fun focus(expected: String, step: String) {
        val actual = focused()
        check(actual.startsWith(expected)) { "$step: focus '$actual', expected '$expected'; screen: ${screen()}" }
        passed += "$step: focus «$expected»"
    }

    private fun sees(text: String, step: String) {
        check(text in screen()) { "$step: '$text' is not on screen: ${screen()}" }
        passed += "$step: «$text»"
    }

    private fun shot(name: String) {
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        File(shots, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Opens the editor of the focused row, types and applies. */
    private fun type(text: String) {
        ok()
        sendStringSync(text)
        settle()
        press(KeyEvent.KEYCODE_ENTER)
    }

    private fun signIn(fake: Fake) {
        show(fake)
        up()
        up()
        ok()
    }

    private fun walk() {
        shots = File(checkNotNull(targetContext.getExternalFilesDir(null)), "ps-ui").apply { deleteRecursively(); mkdirs() }
        // Compose publishes its semantics only once an accessibility client is connected.
        root()
        activity = launch()
        settle()

        // Server list
        var fake = Fake().apply { found = CompletableDeferred() }
        show(fake)
        focus("Ввести адрес вручную", "searching")
        shot("searching")
        fake.found.complete(listOf(DiscoveredPlasmaSyncServer(SERVER, HOME, "1.0.0"),
            DiscoveredPlasmaSyncServer("plasma-sync", "http://192.0.2.24:8080/", "1.0.0")))
        settle()
        focus("Ввести адрес вручную", "results arrive")
        up(2)
        focus(SERVER, "first server")
        shot("server")
        ok()
        focus("Пароль сервера", "password step")
        back()
        focus(SERVER, "back from password")
        down()
        focus("plasma-sync", "second server")
        ok()
        back()
        focus("plasma-sync", "back to the chosen server")
        down()
        focus("Ввести адрес вручную", "manual row")
        type("nas.local:8080")
        focus("Пароль сервера", "typed address")
        back()
        focus("Ввести адрес вручную", "back from a typed address")
        back()
        check(closed == 1) { "Back on the server list did not close: $closed" }

        show(Fake().apply { found = CompletableDeferred(emptyList()) })
        focus("Ввести адрес вручную", "empty")
        shot("empty")
        ok()
        back()
        back()
        focus("Ввести адрес вручную", "address editor cancelled")

        // Sign-in and every failure
        fake = Fake()
        signIn(fake)
        sees("Сервер отвечает", "check")
        type("fixture")
        focus("Подключить", "password typed")
        up()
        focus("Имя этого устройства", "up from buttons")
        down()
        focus("Подключить", "down to the primary button")
        up()
        up()
        focus("Пароль сервера | ••••••••••", "dots only")
        shot("password")
        check("fixture" !in screen()) { "The password is visible" }

        fake = Fake().apply { loginError = SyncFailure(SyncError.AUTHORIZATION) }
        signIn(fake)
        type("fixture")
        ok()
        focus("Пароль сервера | Не подошёл", "wrong password")
        sees("Неверный пароль", "wrong password")
        shot("error-password")

        fake = Fake().apply { loginError = SyncFailure(SyncError.OFFLINE) }
        signIn(fake)
        type("fixture")
        ok()
        focus("Проверить", "offline")
        sees("Сервер не отвечает", "offline")
        shot("error-offline")

        fake = Fake().apply { loginError = PlasmaSyncRateLimitFailure(272) }
        signIn(fake)
        type("fixture")
        ok()
        focus("Адрес сервера", "rate limit")
        sees("Повторить можно через 4:", "rate limit")
        shot("error-limit")
        ok()
        back()
        back()
        focus("Адрес сервера", "address editor cancelled during the limit")
        sees("Слишком много попыток", "limit survives the address editor")

        fake = Fake().apply { loginError = SyncFailure(SyncError.UPDATE_REQUIRED) }
        signIn(fake)
        type("fixture")
        ok()
        focus("Проверить", "update required")
        sees("Нужна более новая версия", "update required")
        shot("error-update")

        fake = Fake().apply { checkError = SyncFailure(SyncError.HTTPS_REQUIRED) }
        show(fake)
        focus("Ввести адрес вручную", "public http: manual")
        type("http://sync.example.org")
        focus("Адрес сервера", "public http")
        sees("Нужен https://", "public http")
        shot("error-http")

        fake = Fake().apply { loginHangs = true }
        signIn(fake)
        type("fixture")
        ok()
        sees("Подключаемся…", "connecting")
        check(focused().isNotEmpty()) { "Focus lost while connecting" }
        shot("connecting")
        back()
        focus("Подключить", "sign-in cancelled")

        // Data choice
        val answers = mutableListOf<Boolean>()
        val now = System.currentTimeMillis()
        val today = LocalDate.now()
        val changed = at(today, 14, 5).takeIf { now - it > 60 * 60 * 1000L } ?: at(today, 0, 5)
        fake = Fake().apply { choice = PendingChoice(at(LocalDate.of(2026, 12, 5), 21, 40), changed) { answers += it } }
        signIn(fake)
        type("fixture")
        ok()
        focus("Отмена", "data choice")
        shot("choice")
        up()
        focus("Данные этого ТВ", "choice: local")
        up()
        focus("Данные с сервера", "choice: server")
        back()
        check(closed == 1 && answers.isEmpty()) { "Back on the choice changed something: $closed $answers" }
        passed += "choice: Back changes nothing"

        // The Google Drive sheet of Settings and onboarding: each row must reach its own side.
        for ((row, expected) in listOf("Данные из Google Диска" to true, "Данные этого ТВ" to false)) {
            val sides = mutableListOf<Boolean>()
            var linked = 0
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main)
            val data = DataChoiceState(scope, { PendingChoice(null, now) { sides += it } }, linked = { linked++ })
            host { CloudDataChoiceSheet(CloudService.GOOGLE_DRIVE, data, { it.name }) { closed++ } }
            runOnMainSync { data.compare() }
            settle()
            focus("Отмена", "Google choice")
            up(if (expected) 2 else 1)
            focus(row, "Google choice row")
            if (expected) shot("choice-google")
            ok()
            check(sides == listOf(expected) && linked == 1) { "$row answered $sides, linked $linked" }
            passed += "Google «$row» → useCloud=$expected"
        }

        // The place of the actions does not depend on the devices: one TV, three, and seven with names of two lines (A59-P2).
        fun tops(devices: List<PlasmaSyncDevice>): Pair<Int, Int> {
            val f = Fake().apply { signedIn = true; this.devices = devices }
            show(f, PlasmaRoute(enabled = true, lastSuccessMs = now - 2 * 60 * 1000L))
            focus("Синхронизировать сейчас", "tops")
            down()
            focus("Отключить синхронизацию", "tops disconnect")
            val disconnect = android.graphics.Rect().also { focusedNode(root())!!.getBoundsInScreen(it) }.top
            down()
            focus("Выйти на этом ТВ", "tops sign out")
            val signOut = android.graphics.Rect().also { focusedNode(root())!!.getBoundsInScreen(it) }.top
            return disconnect to signOut
        }
        val alone = tops(listOf(PlasmaSyncDevice("tv", "Гостиная", true, System.currentTimeMillis())))
        val three = tops(Fake().devices)
        val seven = tops(List(7) { PlasmaSyncDevice("d$it", if (it == 0) "Гостиная" else "$DEVICE $it", it == 0, at(LocalDate.of(2026, 12, 5), 19, 12)) })
        check(alone == three && three == seven) { "the actions moved with the devices: 1 → $alone, 3 → $three, 7 → $seven" }
        passed += "actions keep their place for 1, 3 and 7 devices: $alone"

        // Connected
        fake = Fake().apply { signedIn = true }
        show(fake, PlasmaRoute(enabled = true, lastSuccessMs = now - 2 * 60 * 1000L))
        focus("Синхронизировать сейчас", "connected")
        shot("connected")
        // A59-P2: the actions stand above the devices — the first reach is «Отключить синхронизацию», then «Выйти на этом ТВ».
        down()
        focus("Отключить синхронизацию", "after primary")
        ok()
        focus("Отмена", "disconnect dialog")
        back()
        focus("Отключить синхронизацию", "disconnect cancelled")
        down()
        focus("Выйти на этом ТВ", "sign out row")
        ok()
        focus("Отмена", "sign out sheet")
        shot("sign-out")
        back()
        focus("Выйти на этом ТВ", "sign out cancelled")
        down()
        focus(DEVICE, "this TV is skipped")
        ok()
        focus("Отмена", "revoke dialog")
        shot("revoke")
        back()
        focus(DEVICE, "revoke cancelled")
        ok()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        focus("Отключить", "revoke confirm")
        ok()
        focus("Спальня", "revoked: neighbour")
        back()
        check(closed == 1) { "Back on the connected panel did not close: $closed" }
        runOnMainSync { activity.finish() }
    }
}
