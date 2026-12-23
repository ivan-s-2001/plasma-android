package app.plasmatv.tv.ui.catalog

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelStore
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.Page
import app.plasmatv.design.ContentZone
import app.plasmatv.design.NavRail
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.RootBackHandler
import app.plasmatv.design.rememberFocusShell
import app.plasmatv.tv.MainActivity
import app.plasmatv.remote.server.SessionStore
import app.plasmatv.remote.server.StoredSession
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.remote.RemoteControllerEnvironment
import app.plasmatv.tv.remote.RemoteServerController
import app.plasmatv.tv.ui.PlasmaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Deterministic catalog with real D-pad, IME and accessibility focus. */
class SearchProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val store = ViewModelStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            val settings = MutableStateFlow(searchSettings().copy(recentSearches = listOf("Дюна", "Сёгун")))
            val cards = (1..14).map { index ->
                MediaSummary(MediaId.tmdb(MediaType.MOVIE, 9000 + index.toLong()), "Постер $index",
                    null, 2026, null, emptyList(), null, Artwork(null, null))
            }
            val vm = SearchViewModel(settings, { "" to "" }, {
                { text, page ->
                    if (text.isNotEmpty()) delay(300)
                    Page(if (text == "bynthcntkkfh") emptyList() else cards, page, 1)
                }
            }, { change -> settings.update { it.copy(recentSearches = change(it.recentSearches)) } })
            val details = mutableStateOf<MediaId?>(null)
            // A real controller over fake boundaries: the switch and the network change under the probe.
            val remoteEnabled = MutableStateFlow(false)
            val addresses = MutableStateFlow(setOf("10.0.2.15"))
            val remote = RemoteServerController(RemoteControllerEnvironment(scope, remoteEnabled, { remoteEnabled.value = it },
                addresses, object : SessionStore {
                    override suspend fun read() = emptyList<StoredSession>()
                    override suspend fun write(sessions: List<StoredSession>) = Unit
                }, { null }, debug = true, ports = 8195..8199))
            val settingsOpened = AtomicBoolean()
            runOnMainSync {
                store.put("search", vm)
                vm.configure(settings.value)
                activity.setContent {
                    PlasmaTheme {
                        val shell = rememberFocusShell()
                        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                            ContentZone(shell) {
                                if (details.value == null) {
                                    SearchScreen(vm, { details.value = it }, {}, remote = remote,
                                        remoteEnabled = remoteEnabled, onRemoteSettings = { settingsOpened.set(true) })
                                } else {
                                    BackHandler { details.value = null }
                                    androidx.tv.material3.Text("Карточка фильма")
                                }
                            }
                            RootBackHandler(shell, enabled = details.value == null)
                            NavRail(shell, "search", {}, {}, {}, {}, {}, {}, null)
                        }
                    }
                }
            }

            await("initial focus on microphone with history and popular titles") {
                focused("Голосовой поиск") && node("Дюна") != null && node("Постер 1") != null
            }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Down from microphone reaches history") { focused("Дюна") }
            move(KeyEvent.KEYCODE_DPAD_DOWN, "Постер 1")
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("Up from first row focuses the field") { fieldFocused() }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Down from the field after Up reaches history") { focused("Дюна") }
            move(KeyEvent.KEYCODE_DPAD_DOWN, "Постер 1")
            key(KeyEvent.KEYCODE_BACK)
            await("Back from the grid focuses the field") { fieldFocused() }
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "Ввести с телефона")
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("remote off offers to turn it on") { focused("Включить пульт с телефона") }
            check(node("Отсканируйте камерой телефона") == null)
            key(KeyEvent.KEYCODE_BACK)
            await("focus returns from phone sheet") { focused("Ввести с телефона") }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("the button of the off sheet") { focused("Включить пульт с телефона") }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("it asks for the remote settings and closes the sheet") {
                settingsOpened.get() && focused("Ввести с телефона")
            }
            remoteEnabled.value = true
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("the sheet asks to scan") { node("Отсканируйте камерой телефона") != null }
            await("the sheet shows the QR") { node("QR-код: поиск на телефоне") != null }
            await("the sheet spells the address") {
                val port = remote.state.value.addresses.firstOrNull()?.substringAfterLast(':')
                node("10.0.2.15:$port") != null
            }
            await("QR sheet puts the focus on close") { focused("Закрыть") }
            check(remote.state.value.pairing != null) { "Opening the sheet opens pairing" }
            addresses.value = emptySet()
            await("no network: a message and no QR") {
                node("Нет сети") != null && node("QR-код: поиск на телефоне") == null && focused("Закрыть")
            }
            addresses.value = setOf("10.0.2.15")
            await("the network is back with the same open code") {
                node("QR-код: поиск на телефоне") != null && node("Обновить код") == null && focused("Закрыть")
            }
            // Switching the remote off and on drops the pairing: the sheet offers a new code and does not open one itself.
            fun closePairing() {
                remoteEnabled.value = false
                await("switched off under the sheet") { node("Включить пульт с телефона") != null }
                remoteEnabled.value = true
                await("pairing is closed, the search address stays") {
                    node("QR-код: поиск на телефоне") != null && node("Обновить код") != null && focused("Закрыть")
                }
            }
            closePairing()
            check(remote.state.value.pairing == null)
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("Up reaches the new code button") { focused("Обновить код") }
            addresses.value = emptySet()
            await("a vanished button leaves the focus to close") { node("Нет сети") != null && focused("Закрыть") }
            addresses.value = setOf("10.0.2.15")
            await("new code offered again") { node("Обновить код") != null }
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("Up reaches the new code button again") { focused("Обновить код") }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("new code: the button goes, focus stays on close") {
                node("Обновить код") == null && remote.state.value.pairing != null && focused("Закрыть")
            }
            key(KeyEvent.KEYCODE_BACK)
            await("focus returns from the QR sheet") { focused("Ввести с телефона") }
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            await("Left from phone focuses the field") { fieldFocused() }
            check(!imeVisible(activity))
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Down from the field reaches search history") { focused("Дюна") }
            key(KeyEvent.KEYCODE_BACK)
            await("Back from search history focuses the field") { fieldFocused() }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("system IME opens only after OK") { imeVisible(activity) }
            val edit = AtomicReference<Boolean>()
            runOnMainSync {
                val info = EditorInfo()
                val connection = activity.window.decorView.findFocus().onCreateInputConnection(info)
                edit.set(info.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEARCH &&
                    connection?.commitText("интер", 1) == true)
            }
            check(edit.get() == true) { "IME must accept Cyrillic via an input connection with action Search" }
            await("live Cyrillic search leaves field focused") {
                vm.query.value == "интер" && vm.resultsQuery.value == "интер" && vm.pager.state.value.items.isNotEmpty() &&
                    !vm.pager.state.value.stale && imeVisible(activity)
            }
            submitIme(activity, EditorInfo.IME_ACTION_SEARCH)
            await("Search hides IME and focuses the first result") { !imeVisible(activity) && focused("Постер 1") }
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "Постер 2")
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("open the selected result") { node("Карточка фильма") != null }
            check(details.value == cards[1].id)
            key(KeyEvent.KEYCODE_BACK)
            await("return restores the selected result") { focused("Постер 2") }
            key(KeyEvent.KEYCODE_BACK)
            await("Back from search results focuses the field") { fieldFocused() }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("IME reopens") { imeVisible(activity) }
            runOnMainSync { vm.setQuery("bynthcntkkfh") }
            submitIme(activity, EditorInfo.IME_ACTION_DONE)
            await("Done focuses the layout correction on an empty result") {
                !imeVisible(activity) && focused("Искать «интерстеллар»")
            }
            key(KeyEvent.KEYCODE_BACK)
            await("Back from the empty state focuses the field") { fieldFocused() }
            key(KeyEvent.KEYCODE_BACK)
            await("Back from the top row opens the section menu") { focused("Поиск") }

            finish(Activity.RESULT_OK, Bundle().apply { putString("result", "PASS: D-pad focus, return, phone sheet, system IME, Cyrillic and empty state") })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("result", "FAIL: ${e.message}") })
        } finally {
            runOnMainSync { store.clear() }
            scope.cancel()
        }
    }

    private fun submitIme(activity: Activity, action: Int) = runOnMainSync {
        val connection = activity.window.decorView.findFocus().onCreateInputConnection(EditorInfo())
        check(connection?.performEditorAction(action) == true)
    }

    private fun imeVisible(activity: Activity): Boolean {
        val shown = AtomicBoolean()
        runOnMainSync {
            shown.set(ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
        }
        return shown.get()
    }

    private fun fieldFocused(): Boolean {
        val label = "Фильм, сериал или актёр"
        if (focused(label)) return true
        val focus = focusedNode() ?: return false
        val field = node(label) ?: return false
        val focusBounds = Rect().also(focus::getBoundsInScreen)
        val fieldBounds = Rect().also(field::getBoundsInScreen)
        return focusBounds.height() in 1..(fieldBounds.height() * 2) &&
            focusBounds.contains(fieldBounds.centerX(), fieldBounds.centerY())
    }
    private fun focusedNode() = uiAutomation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    private fun focused(label: String): Boolean {
        // Focus lookup can still point to the previous semantics node just after a TV button redraw.
        val current = node(label)
        return (current?.refresh() == true && current.isFocused) || find(focusedNode(), label) != null
    }
    private fun node(label: String) = find(uiAutomation.rootInActiveWindow, label)

    private fun find(root: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val description = root.contentDescription?.toString()
        if (root.text?.toString() == label || description == label ||
            (label.startsWith("Постер ") && description?.substringBefore(", ") == label)) return root
        repeat(root.childCount) { find(root.getChild(it), label)?.let { return it } }
        return null
    }

    private fun move(code: Int, label: String) {
        key(code)
        await("focus on $label") { focused(label) }
    }

    private fun key(code: Int) {
        sendKeyDownUpSync(code)
        waitForIdleSync()
    }

    private fun await(step: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 7_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        val focused = focusedNode()
        val bounds = Rect().also { focused?.getBoundsInScreen(it) }
        val field = Rect().also { node("Фильм, сериал или актёр")?.getBoundsInScreen(it) }
        error("$step (focused: ${focused?.text ?: focused?.contentDescription}, class: ${focused?.className}, " +
            "window: ${uiAutomation.rootInActiveWindow?.packageName}, bounds: $bounds, field: $field)")
    }
}

private fun searchSettings() = AppSettings(
    tmdbKey = "", catalogAdapter = "", searchEndpoints = emptyMap(), lastSearchAdapter = "",
    torrServerUrl = "", torrServerUser = "", torrServerPassword = "",
)
