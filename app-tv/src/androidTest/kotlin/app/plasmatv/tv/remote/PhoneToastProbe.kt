package app.plasmatv.tv.remote

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import app.plasmatv.remote.protocol.*
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.R
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.ownServer
import app.plasmatv.tv.data.prepend
import app.plasmatv.tv.data.removeOwn
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.playback.PlaybackController
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServerType
import java.net.URI
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * «Подключён …» over a playing video (A57): the production TV shell, PlaybackScreen, Media3 and remote
 * server; only the network peers are the loopback [RemoteStandServer]. A phone pairs while the player
 * shows its controls, hides them, has a right panel open and has the seek bar focused. Fails when the
 * notice takes or can take the focus, covers a control, changes what the keys do, or stays on screen.
 *
 * Needs `toast.mkv` (video, at least 150 s) on the host port 8027, or `-e video <url>`: the player shows
 * its controls only after a first video frame. `-e phone host` leaves the pairing to the host through
 * `adb forward`: the probe writes «port code» to `cache/phone-pair-code` and waits. Screenshots:
 * `cache/toast-*.png`. `am instrument` exits 0 on failure too: read the PASS / FAIL lines.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PhoneToastProbe : Instrumentation() {
    private lateinit var videoUrl: String
    private var hostPhone = false
    private val report = StringBuilder()
    private var failed = 0
    private lateinit var container: AppContainer
    private lateinit var controller: PlaybackController
    private val http = OkHttpClient()
    private lateinit var title: String
    private lateinit var hint: String

    override fun onCreate(arguments: Bundle?) {
        videoUrl = arguments?.getString("video") ?: "http://10.0.2.2:8027/toast.mkv"
        hostPhone = arguments?.getString("phone") == "host"
        super.onCreate(arguments); start()
    }

    override fun onStart() {
        try {
            val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)!!
            startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            container = (targetContext.applicationContext as PlasmaApp).container
            val russian = targetContext.createConfigurationContext(Configuration(targetContext.resources.configuration)
                .apply { setLocale(Locale.forLanguageTag("ru-RU")) })
            title = russian.getString(R.string.remote_connected_toast, PHONE_NAME)
            hint = russian.getString(R.string.remote_connected_toast_hint)
            runBlocking { withTimeout(240_000) {
                container.profileSetup.await()
                container.finishOnboarding()
                // A fresh install has no profile yet; the probe makes its own there.
                val profile = container.profiles.profiles.first().firstOrNull()?.id
                    ?: container.profiles.create("Проба", ProfileColor.sky)
                check(container.activateProfile(profile) == app.plasmatv.tv.data.profile.PinResult.Accepted)
                withPlayback { scenarios() }
            } }
            report.appendLine(if (failed == 0) "PASS all" else "FAILED $failed")
        } catch (e: Throwable) {
            failed++
            report.appendLine("FAILED: " + e.stackTraceToString().take(3000))
        } finally { http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll() }
        finish(if (failed == 0) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", "PhoneToastProbe\n$report") })
    }

    /** Starts the remote server and plays a stand release in the real shell, exactly as a phone launch does. */
    private suspend fun withPlayback(block: suspend () -> Unit) {
        val video = withContext(Dispatchers.IO) { URI(videoUrl).toURL().openStream().use { it.readBytes() } }
        val hash = "5".repeat(40)
        // A new movie each run: a saved position of an earlier run must not move the playback near its end.
        val movie = 910_000_000L + System.currentTimeMillis() / 1_000 % 1_000_000
        val original = container.settings.current()
        RemoteStandServer(movie, listOf(hash), video).use { stand ->
            val server = ownServer(SearchServerId.own(), stand.url, SearchServerType.JACKETT, "Стенд")
            try {
                container.settings.set(SettingKeys.PLAYER_PACKAGE, "")
                container.settings.set(SettingKeys.TMDB_KEY, "stand")
                container.settings.set(SettingKeys.TMDB_PROXY_URL, stand.url)
                container.settings.set(SettingKeys.TORRSERVER_URL, stand.url)
                container.settings.updateSearchServers({ it.prepend(listOf(server)) })
                container.remoteServer.setEnabled(true)
                container.remoteServer.state.first { it.status == RemoteServerStatus.Listening }
                val media = "tmdb:movie:$movie"
                val search = execute("releases.search", ReleasesSearchArgs(media, sourceId = server.id.value)) as CommandOutcome.Accepted
                val release = (finished(search.operationId).result!!.result as ReleasesSearchResult).items.single()
                val play = execute("play.release", PlayReleaseArgs(media, release.releaseId, server.id.value, hash, "1"))
                val done = finished((play as CommandOutcome.Accepted).operationId)
                check(done.state == OperationState.succeeded) { "Launch failed: ${done.state} ${done.error}" }
                controller = container.activePlayback.active.value!!.controller
                withTimeout(25_000) { controller.state.first { it.playing && it.started && it.player != null } }
                check(hash in stand.streamed)
                delay(1_500)
                block()
            } finally {
                withContext(Dispatchers.Main.immediate) { container.closePlayback?.invoke() }
                container.remoteServer.setEnabled(false)
                container.settings.updateSearchServers({ it.removeOwn(server.id) })
                container.settings.set(SettingKeys.TORRSERVER_URL, original.torrServerUrl)
                container.settings.set(SettingKeys.TMDB_PROXY_URL, original.tmdbProxyUrl)
                container.settings.set(SettingKeys.TMDB_KEY, original.tmdbKey)
                container.settings.set(SettingKeys.PLAYER_PACKAGE, original.playerPackage.orEmpty())
                targetContext.cacheDir.resolve(CODE_FILE).delete()
            }
        }
    }

    private suspend fun scenarios() {
        scenario("controls shown: notice over the video, OK pauses and resumes, arrows move the focus") {
            reveal()
            awaitFocus(PAUSE)
            val notice = connect()
            check(controlsShown()) { "Setup: controls hidden" }
            notice.check(PAUSE)
            shot("toast-controls")
            val before = position()
            delay(300)
            check(position() > before) { "Notice stopped the playback" }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            await("OK did not pause") { !playWhenReady() }
            notice.check(PLAY)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            await("OK did not resume") { playWhenReady() }
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            notice.check(REPLAY)
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            notice.check(PAUSE)
            notice.leaves(PAUSE)
        }
        scenario("controls hidden: notice does not reveal them, OK reveals and pauses, rewind works") {
            await("Controls did not hide", 10_000) { !controlsShown() }
            val notice = connect()
            notice.check(PAUSE)
            check(!controlsShown()) { "Notice revealed the controls" }
            shot("toast-hidden")
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            await("First OK did not reveal the controls") { controlsShown() }
            check(playWhenReady()) { "First OK must only reveal" }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            await("OK did not pause") { !playWhenReady() }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            await("OK did not resume") { playWhenReady() }
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            notice.check(REPLAY)
            await("Setup: nothing to rewind", 15_000) { position() > 11_000 }
            val before = position()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            await("«$REPLAY» did not rewind from $before") { position() in before - 10_500..before - 7_000 }
            // A rebuffer after the seek hides the controls, and the next press would only reveal them (8.7).
            await("Seek did not finish") { !controller.state.value.buffering }
            reveal()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            notice.check(PAUSE)
            notice.leaves(PAUSE)
        }
        scenario("right panel open: notice stays clear of it, the panel keeps the focus and the arrows") {
            reveal()
            walk(KeyEvent.KEYCODE_DPAD_RIGHT, SETTINGS)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            awaitFocus(NORMAL_SPEED)
            delay(500) // The panel slides in.
            val notice = connect()
            notice.check(NORMAL_SPEED)
            shot("toast-panel")
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Down did not move inside the panel") { focus()?.labels?.let { it.isNotEmpty() && it != listOf(NORMAL_SPEED) } == true }
            notice.passive()
            press(KeyEvent.KEYCODE_DPAD_UP)
            notice.check(NORMAL_SPEED)
            notice.leaves(NORMAL_SPEED)
            press(KeyEvent.KEYCODE_BACK)
            awaitFocus(SETTINGS)
        }
        scenario("seek bar focused: left and right seek by 10 s under the notice") {
            reveal()
            walk(KeyEvent.KEYCODE_DPAD_LEFT, PAUSE, PLAY)
            if (playWhenReady()) press(KeyEvent.KEYCODE_DPAD_CENTER)
            await("Setup: not paused") { !playWhenReady() }
            withContext(Dispatchers.Main) { controller.state.value.player!!.seekTo(60_000) }
            await("Setup: seek") { position() in 59_000..61_000 && !controller.state.value.buffering }
            val play = focus()!!.bounds
            press(KeyEvent.KEYCODE_DPAD_UP)
            await("Setup: seek bar not focused") { focus()?.let { it.bounds.bottom <= play.top && it.bounds.width() > 600 } == true }
            delay(1_000) // The shown position is the player's.
            val bar = focus()!!.bounds
            val notice = connect()
            notice.passive()
            awaitFocusAt(bar)
            shot("toast-seek")
            val start = position()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            await("Left did not seek back from $start: ${position()}", 2_500) { position() in start - 11_000..start - 9_000 }
            delay(600) // The next step counts from the committed position.
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            await("Right did not seek forward to $start: ${position()}", 2_500) { position() in start - 1_000..start + 1_000 }
            awaitFocusAt(bar)
            check(!playWhenReady()) { "Seeking resumed the playback" }
            notice.passive()
            notice.leaves(null)
            awaitFocusAt(bar)
        }
    }

    private suspend fun scenario(name: String, block: suspend () -> Unit) {
        try {
            block()
            report.appendLine("PASS $name")
        } catch (e: Throwable) {
            failed++
            report.appendLine("FAIL $name: ${e.message?.take(600)}")
            report.appendLine("  on screen: " + elements().joinToString { "${it.label} ${it.bounds.toShortString()}" }.take(900))
            report.appendLine("  focus: ${focus()}")
            shot("toast-failure-${failed}")
            // The next scenario starts without a panel or a standing notice.
            if (focus()?.labels == listOf(NORMAL_SPEED)) press(KeyEvent.KEYCODE_BACK)
            delay(4_500)
        }
    }

    /** One text or focusable element that was on screen before the notice. */
    private data class Element(val label: String, val bounds: Rect)
    private data class Focus(val labels: List<String>, val bounds: Rect)

    /** The notice as accessibility sees it. */
    private data class Card(val bounds: Rect, val canFocus: Boolean)

    private inner class Notice(private val appearedAt: Long, private val under: List<Element>) {
        /** On screen, unable to take the focus, while the focus is on something else. */
        suspend fun passive() {
            val card = checkNotNull(card()) { "Notice left the screen before the keys were checked" }
            assertPassive(card)
        }

        private suspend fun assertPassive(card: Card) {
            check(!card.canFocus) { "The notice is focusable or focused" }
            // One accessibility read right after a change may hold no focused node yet.
            val focused = withTimeoutOrNull(1_000) { var found = focus(); while (found == null) { delay(50); found = focus() }; found }
            check(focused != null) { "Nothing holds the focus" }
            check(focused.labels.none { it == title || it == hint } && !Rect.intersects(focused.bounds, card.bounds)) {
                "Focus went to the notice: $focused"
            }
        }

        /** [passive], the focus on [label], clear of everything the player showed before the notice. */
        suspend fun check(label: String) {
            passive() // First: a notice that takes the focus is reported as such.
            awaitFocus(label)
            passive()
            val card = card()!!
            val covered = under.filter { Rect.intersects(it.bounds, card.bounds) }
            check(covered.isEmpty()) { "Notice at ${card.bounds} covers $covered" }
            val screen = targetContext.resources.displayMetrics
            // Over the player: left half, below the title bar (130 dp).
            check(card.bounds.right < screen.widthPixels / 2 && card.bounds.top >= (130 * screen.density).toInt()) {
                "Notice placed at ${card.bounds}"
            }
        }

        /** Goes away by itself after about four seconds and never takes the focus meanwhile. */
        suspend fun leaves(focused: String?) {
            checkNotNull(withTimeoutOrNull(8_000) {
                while (true) { val card = card() ?: break; assertPassive(card); delay(100) }
            }) { "Notice did not leave" }
            val shown = SystemClock.elapsedRealtime() - appearedAt
            check(shown in 3_000..5_500) { "Notice stayed $shown ms" }
            if (focused != null) awaitFocus(focused)
            report.appendLine("  notice stayed $shown ms")
        }
    }

    /** Pairs a phone with the real server and waits for the notice. */
    private suspend fun connect(): Notice {
        await("Previous notice still shown", 6_000) { card() == null }
        val under = elements()
        val remote = container.remoteServer
        val count = remote.state.value.devices.size
        remote.openPairing()
        val state = remote.state.first { it.pairing != null }
        val port = URI(state.addresses.first()).port
        val code = state.pairing!!.code
        if (hostPhone) {
            targetContext.cacheDir.resolve(CODE_FILE).writeText("$port $code")
        } else withContext(Dispatchers.IO) {
            val request = Request.Builder().url("http://127.0.0.1:$port/api/pair").header("User-Agent", USER_AGENT)
                .post(buildJsonObject { put("code", code) }.toString().toRequestBody()).build()
            http.newCall(request).execute().use { check(it.code == 200) { "Pairing answered ${it.code}" } }
        }
        await("No notice after pairing", if (hostPhone) 30_000 else 5_000, pollMs = 30) { card() != null }
        val appeared = SystemClock.elapsedRealtime()
        check(remote.state.first { it.devices.size > count }.devices.any { it.name == PHONE_NAME })
        delay(400) // Slides in.
        return Notice(appeared, under)
    }

    private fun card(): Card? {
        val all = nodes()
        val own = all.filter { node -> label(node).let { it == title || it == hint } }
        if (own.none { label(it) == title }) return null
        val region = all.firstOrNull { node -> node.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE &&
            subtree(node).any { label(it) == title } }
        val parts = own + region?.let(::subtree).orEmpty()
        val bounds = Rect()
        parts.forEach { bounds.union(bounds(it)) }
        // The texts lie inside the card: add its 14 dp padding and the icon plate on the left.
        val density = targetContext.resources.displayMetrics.density
        bounds.set(bounds.left - (60 * density).toInt(), bounds.top - (12 * density).toInt(),
            bounds.right + (14 * density).toInt(), bounds.bottom + (12 * density).toInt())
        return Card(bounds, parts.any { it.isFocusable || it.isFocused })
    }

    private fun elements(): List<Element> = nodes().filter { it.isVisibleToUser }.mapNotNull { node ->
        val text = label(node)
        val box = bounds(node)
        val screen = targetContext.resources.displayMetrics
        // Full-screen containers are not controls.
        if (box.width() >= screen.widthPixels && box.height() >= screen.heightPixels / 2) null
        else if (text != null || node.isFocusable) Element(text ?: "focusable", box) else null
    }

    private fun focus(): Focus? = nodes().filter { node -> node.isFocused && subtree(node).none { it !== node && it.isFocused } }
        .singleOrNull()?.let { node ->
            Focus(subtree(node).mapNotNull(::label).filter { it != "10" }.distinct(), bounds(node))
        }

    private suspend fun awaitFocus(label: String) {
        var seen: Focus? = null
        checkNotNull(withTimeoutOrNull(3_000) { while (true) { seen = focus(); if (seen?.labels?.firstOrNull() == label) break; delay(80) } }) {
            "Focus not on «$label», focused: $seen"
        }
    }

    private suspend fun awaitFocusAt(bounds: Rect) =
        await("Focus left $bounds, focused: ${focus()}", 1_000) { focus()?.bounds == bounds }

    /** The title bar with its «TorrServer · …» line is composed only together with the controls. */
    private fun controlsShown() = nodes().any { label(it)?.startsWith("TorrServer") == true && bounds(it).top < 200 }

    private suspend fun reveal() {
        if (!controlsShown()) {
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Controls did not appear") { controlsShown() }
        }
    }

    private suspend fun walk(key: Int, vararg labels: String) {
        repeat(10) {
            delay(150)
            if (focus()?.labels?.firstOrNull() in labels) return
            press(key)
        }
        error("«${labels.first()}» not reached, focused: ${focus()}")
    }

    private suspend fun await(what: String, timeoutMs: Long = 3_000, pollMs: Long = 80, condition: suspend () -> Boolean) {
        check(withTimeoutOrNull(timeoutMs) { while (!condition()) delay(pollMs); true } == true) { what }
    }

    private suspend fun position() = withContext(Dispatchers.Main) { controller.state.value.player!!.currentPosition }
    private suspend fun playWhenReady() = withContext(Dispatchers.Main) { controller.state.value.player!!.playWhenReady }

    private suspend fun press(code: Int) {
        val foreground = shell("dumpsys activity activities").lineSequence()
            .firstOrNull { "topResumedActivity" in it || "mResumedActivity" in it }.orEmpty()
        check(targetContext.packageName in foreground) { "App is not in the foreground: $foreground" }
        val down = SystemClock.uptimeMillis()
        fun event(action: Int) = KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0, 0, 0, 0, InputDevice.SOURCE_DPAD)
        sendKeySync(event(KeyEvent.ACTION_DOWN))
        sendKeySync(event(KeyEvent.ACTION_UP))
        delay(150)
    }

    private fun shot(name: String) {
        uiAutomation.takeScreenshot()?.let { bitmap ->
            targetContext.cacheDir.resolve("$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun label(node: AccessibilityNodeInfo): String? = (node.text ?: node.contentDescription)?.toString()?.takeIf { it.isNotEmpty() }
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    private fun subtree(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun visit(next: AccessibilityNodeInfo) { all += next; for (i in 0 until next.childCount) next.getChild(i)?.let(::visit) }
        visit(node)
        return all
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        if (Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow?.let(::subtree).orEmpty()
    }

    private suspend fun execute(type: String, args: CommandArgs) = container.remoteBackend.execute(
        Command(UUID.randomUUID().toString(), type, args, null, container.remoteBackend.snapshot().profile.revision), CLIENT)

    private suspend fun finished(operationId: String) = withTimeout(20_000) {
        var state = container.remoteBackend.operation(operationId, CLIENT)!!
        while (state.state == OperationState.running) { delay(30); state = container.remoteBackend.operation(operationId, CLIENT)!! }
        state
    }

    private companion object {
        val CLIENT = ClientInfo("toast-probe", "Probe")
        const val USER_AGENT = "Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X) AppleWebKit/605.1.15 Version/19.0 Safari/604.1"
        const val PHONE_NAME = "iPhone · Safari"
        const val CODE_FILE = "phone-pair-code"
        const val PAUSE = "Пауза"
        const val PLAY = "Смотреть"
        const val REPLAY = "Назад 10 с"
        const val SETTINGS = "Настройки воспроизведения"
        const val NORMAL_SPEED = "Обычная"
    }
}
