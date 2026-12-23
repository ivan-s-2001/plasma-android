package app.plasmatv.tv.ui.settings

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.design.ContentZone
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.rememberFocusShell
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.TmdbCustomSource
import app.plasmatv.tv.data.TmdbKind
import app.plasmatv.tv.data.TmdbSources
import app.plasmatv.tv.data.officialBase
import app.plasmatv.tv.data.officialId
import app.plasmatv.tv.data.services.ManifestHost
import app.plasmatv.tv.data.services.ServiceManifest
import app.plasmatv.design.NavRail
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.profile.ProfileLanguage
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import kotlinx.coroutines.runBlocking

/** Disposable tv34: D-pad and persistence against the real settings UI, with a deterministic probe answer. */
class TmdbSourcesProbe : Instrumentation() {
    private lateinit var activity: ComponentActivity
    private lateinit var shots: File
    private var english = false
    private var badgesOnly = false
    private var coldStart = false
    private val passed = mutableListOf<String>()
    private val container get() = (targetContext.applicationContext as PlasmaApp).container

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        english = arguments?.getString("locale") == "en-US"
        badgesOnly = arguments?.getString("badges") == "only"
        coldStart = arguments?.getString("mode") == "coldroute"
        start()
    }

    override fun onStart() {
        val result = Bundle()
        var original: TmdbSources? = null
        try {
            shots = File(targetContext.filesDir, "tmdb-sources-ui").apply { mkdirs() }
            activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            original = runBlocking { container.settings.current().tmdbSources }
            runBlocking { container.settings.updateTmdbSources { TmdbSources() } }
            uiAutomation.serviceInfo = uiAutomation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            if (coldStart) coldRoute() else if (english || badgesOnly) walkBadges() else {
                showSettings()
                walk()
            }
            result.putString("passed", passed.joinToString("\n"))
        } catch (e: Throwable) {
            result.putString("failure", e.stackTraceToString())
            runCatching { shot("failure") }
        } finally {
            original?.let { previous -> runBlocking { container.settings.updateTmdbSources { previous } } }
            if (::activity.isInitialized) runOnMainSync { activity.finish() }
        }
        finish(if (result.containsKey("failure")) Activity.RESULT_CANCELED else Activity.RESULT_OK, result)
    }

    private fun showSettings() {
        val manifest = ServiceManifest(0,
            listOf(ManifestHost("test-api", "https://metadata-mirror.example/3/")),
            listOf(ManifestHost("test-image", "https://images-mirror.example/t/p/")), emptyList())
        runOnMainSync {
            activity.setContent {
                ProfileLanguage(if (english) "en-US" else "ru-RU") {
                    PlasmaTheme {
                        val settings by container.settings.settings.collectAsState(null)
                        val shell = rememberFocusShell()
                        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                            ContentZone(shell) {
                                SettingsScreen(container, settings?.copy(serviceManifest = manifest), "CATALOG",
                                    checkTmdbSource = { kind, base ->
                                        check(kind == TmdbKind.DATA && base.host == "my-tmdb.example")
                                        ServerStatus.Ok(1)
                                    },
                                    // 206: the card resolves the route itself; the probe pins it to the
                                    // official hosts so the walk does not depend on live network answers.
                                    resolveRoute = { kind, _ -> kind.officialBase })
                            }
                            NavRail(shell, current = "settings", onHome = {}, onCatalog = {}, onSearch = {},
                                onSettings = {}, onFavorites = {}, onHistory = {}, onBack = null)
                        }
                    }
                }
            }
        }
    }

    /**
     * 206: cold start, no catalog visit, no injected answers — the card must resolve both routes
     * itself (a host or «Не отвечает») and never stay on «Проверяем…».
     */
    private fun coldRoute() {
        runOnMainSync {
            activity.setContent {
                ProfileLanguage("ru-RU") {
                    PlasmaTheme {
                        val settings by container.settings.settings.collectAsState(null)
                        val shell = rememberFocusShell()
                        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                            ContentZone(shell) {
                                SettingsScreen(container, settings, "CATALOG")
                            }
                            NavRail(shell, current = "settings", onHome = {}, onCatalog = {}, onSearch = {},
                                onSettings = {}, onFavorites = {}, onHistory = {}, onBack = null)
                        }
                    }
                }
            }
        }
        focus("Провайдер каталога")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Источники TMDB")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("карточка «Текущие маршруты» завершена", 25_000) { "Проверяем…" !in text(root()) }
        val card = text(root()).substringAfter("Текущие маршруты", "").substringBefore("Авто")
        passed += "карточка:$card"
        shot("tmdb-route-status-coldstart")
        key(KeyEvent.KEYCODE_BACK)
    }

    private fun walk() {
        focus("Провайдер каталога")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Источники TMDB")
        shot("settings-catalog")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        focus("Авто")
        see("Данные | api.themoviedb.org | Картинки | image.tmdb.org")
        key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        focus("Адрес · только HTTPS")
        key(KeyEvent.KEYCODE_BACK)
        focus("Добавить свой")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        focus("Адрес · только HTTPS")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("keyboard opens with the address editor") { keyboardVisible() && focused(root())?.isEditable == true }
        val input = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "my-tmdb.example") }
        check(focused(root())?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, input) == true)
        focus("my-tmdb.example")
        key(KeyEvent.KEYCODE_BACK)
        waitFor("Back closes the keyboard and keeps the address editor") {
            !keyboardVisible() && focused(root())?.isEditable == true
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Применить")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        focus("Адрес · только HTTPS")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Данные")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Проверить")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        see("Источник данных отвечает")
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        focus("Добавить")
        shot("settings-catalog-tmdb-add")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        focus("my-tmdb.example")
        shot("settings-catalog-tmdb", checkFocusFrame = true)

        repeat(6) { key(KeyEvent.KEYCODE_DPAD_UP) }
        focus("Авто")
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        focus("Только напрямую")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        see("Зеркала отключены")
        see("Данные | api.themoviedb.org | Картинки | image.tmdb.org")
        check("Добавить свой" !in text(root()))
        shot("settings-catalog-tmdb-direct")
        key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        focus("Выбранный")
        waitFor("official routes selected") {
            val settings = runBlocking { container.settings.current() }.tmdbSources
            settings.mode == TmdbSourceMode.CHOSEN && TmdbKind.entries.all { settings.selectedId(it) == it.officialId }
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
        focus("api.themoviedb.org")
        key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        focus("images-mirror.example")
        key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        focus("metadata-mirror.example")
        key(KeyEvent.KEYCODE_DPAD_UP)
        focus("images-mirror.example")
        shot("settings-catalog-tmdb-chosen")
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        focus("my-tmdb.example")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        longOk()
        focus("Удалить")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        focus("Отмена")
        key(KeyEvent.KEYCODE_BACK)
        focus("Удалить")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        focus("Отмена")
        key(KeyEvent.KEYCODE_DPAD_UP)
        focus("Подтвердить")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        focus("image.tmdb.org")
        waitFor("deletion restored the official data route") {
            val settings = runBlocking { container.settings.current() }.tmdbSources
            settings.customSources.isEmpty() && settings.selectedId(TmdbKind.DATA) == TmdbKind.DATA.officialId
        }
        see("Выбран официальный адрес")
        key(KeyEvent.KEYCODE_BACK)
        focus("Источники TMDB")
        key(KeyEvent.KEYCODE_BACK)
        focus("Каталог")
    }

    private fun walkBadges() {
        fun label(ru: String, en: String) = if (english) en else ru
        // Keep the first image request on a loopback TLS connection while observing its route badge.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val imageBase = "https://127.0.0.1:${server.localPort}/t/p/"
            val fixture = TmdbSources(customSources = listOf(
                TmdbCustomSource("own:en-data", TmdbKind.DATA, "https://my-tmdb.example/"),
                TmdbCustomSource("own:en-image", TmdbKind.IMAGE, imageBase),
            ))
            runBlocking {
                container.settings.updateTmdbSources { fixture }
                withTimeout(5_000) { container.tmdbImageRoutingState.first { it?.sources == fixture } }
            }
            val call = container.tmdbImages.newCall(Request.Builder().url(imageBase + "w342/poster.jpg").build())
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit
                override fun onResponse(call: Call, response: Response) = response.close()
            })
            try {
                runBlocking {
                    withTimeout(5_000) { container.tmdbImages.lastRequestedRoute.first { it?.second?.toString() == imageBase } }
                }
            } finally {
                call.cancel()
            }
            showSettings()
            focus(label("Провайдер каталога", "Catalog provider"))
            key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
            focus(label("Авто", "Auto"))
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            focus(label("Добавить свой", "Add custom"))
            repeat(6) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            focus("127.0.0.1")
            see(label("image.tmdb.org | Картинки | Напрямую", "image.tmdb.org | Images | Direct"))
            see(label("Из списка", "From list"))
            see(label("Свой", "Custom"))
            see(label("Сейчас", "In use"))
            shot(if (english) "settings-catalog-tmdb-en" else "settings-catalog-tmdb-current",
                checkFocusFrame = true)
            if (!english) return

            repeat(7) { key(KeyEvent.KEYCODE_DPAD_UP) }
            focus("Auto")
            key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
            focus("Chosen")
            key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
            focus("api.themoviedb.org")
            key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
            focus("images-mirror.example")
            see("images-mirror.example | Images | From list | Chosen")
            shot("settings-catalog-tmdb-chosen-en", checkFocusFrame = true)
        }
    }

    private fun key(vararg keys: Int) {
        keys.forEach { sendKeyDownUpSync(it); waitForIdleSync() }
    }

    private fun longOk() {
        val start = SystemClock.uptimeMillis()
        val code = KeyEvent.KEYCODE_DPAD_CENTER
        uiAutomation.injectInputEvent(KeyEvent(start, start, KeyEvent.ACTION_DOWN, code, 0), true)
        SystemClock.sleep(550)
        uiAutomation.injectInputEvent(KeyEvent(start, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, code, 1), true)
        uiAutomation.injectInputEvent(KeyEvent(start, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0), true)
    }

    private fun keyboardVisible(): Boolean =
        uiAutomation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    private fun root(): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow?.also { it.refresh() }
    }

    private fun text(node: AccessibilityNodeInfo?): String = if (node == null) "" else
        listOfNotNull(node.text?.toString(), *(0 until node.childCount).map { text(node.getChild(it)) }.toTypedArray())
            .filter { it.isNotBlank() }.joinToString(" | ")

    private fun focused(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        for (i in 0 until node.childCount) focused(node.getChild(i))?.let { return it }
        return node.takeIf { it.isFocused }
    }

    private fun focus(expected: String) = waitFor("focus: $expected") {
        text(focused(root())).startsWith(expected)
    }

    private fun see(expected: String) = waitFor("visible: $expected") { expected in text(root()) }

    private fun waitFor(step: String, deadlineMs: Long = 5_000, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + deadlineMs
        while (!ready()) {
            check(SystemClock.uptimeMillis() < deadline) {
                "$step; focus: ${text(focused(root()))}; screen: ${text(root())}"
            }
            SystemClock.sleep(50)
        }
        passed += step
    }

    private fun shot(name: String, checkFocusFrame: Boolean = false) {
        waitForIdleSync()
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        File(shots, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (checkFocusFrame) {
            val bounds = Rect().also { checkNotNull(focused(root())).getBoundsInScreen(it) }
            val outset = (targetContext.resources.displayMetrics.density * PlasmaSize.FocusOutset.value).roundToInt()
            val edge = (bounds.bottom - outset * 2..bounds.bottom + outset * 2)
                .filter { it in 0 until bitmap.height }
            fun white(x: Int, y: Int) = bitmap.getPixel(x, y) == android.graphics.Color.WHITE
            // Accessibility bounds may extend beyond the fill. Look for the white frame after the gap below the fill.
            val stroke = edge.dropWhile { !white(bounds.centerX(), it) }
                .dropWhile { white(bounds.centerX(), it) }
                .firstOrNull { white(bounds.centerX(), it) }
            check(stroke != null && (bounds.left + outset * 3..bounds.right - outset * 3 step outset)
                .all { white(it, stroke) }) {
                "Focus frame below ${text(focused(root()))} is clipped"
            }
            passed += "focus frame below $name is visible"
        }
    }
}
