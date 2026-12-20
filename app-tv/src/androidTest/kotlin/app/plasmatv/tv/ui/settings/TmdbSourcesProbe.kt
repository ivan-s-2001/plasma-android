package app.plasmatv.tv.ui.settings

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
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
import app.plasmatv.design.rememberFocusShell
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.TmdbKind
import app.plasmatv.tv.data.TmdbSources
import app.plasmatv.tv.data.officialId
import app.plasmatv.tv.data.services.ManifestHost
import app.plasmatv.tv.data.services.ServiceManifest
import app.plasmatv.design.NavRail
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.profile.ProfileLanguage
import java.io.File
import kotlinx.coroutines.runBlocking

/** Disposable tv34: D-pad and persistence against the real settings UI, with a deterministic probe answer. */
class TmdbSourcesProbe : Instrumentation() {
    private lateinit var activity: ComponentActivity
    private lateinit var shots: File
    private val passed = mutableListOf<String>()
    private val container get() = (targetContext.applicationContext as PlasmaApp).container

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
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
            showSettings()
            walk()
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
                ProfileLanguage("ru-RU") {
                    PlasmaTheme {
                        val settings by container.settings.settings.collectAsState(null)
                        val shell = rememberFocusShell()
                        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                            ContentZone(shell) {
                                SettingsScreen(container, settings?.copy(serviceManifest = manifest), "CATALOG",
                                    checkTmdbSource = { kind, base ->
                                        check(kind == TmdbKind.DATA && base.host == "my-tmdb.example")
                                        ServerStatus.Ok(1)
                                    })
                            }
                            NavRail(shell, current = "settings", onHome = {}, onCatalog = {}, onSearch = {},
                                onSettings = {}, onFavorites = {}, onHistory = {}, onBack = null)
                        }
                    }
                }
            }
        }
    }

    private fun walk() {
        focus("Провайдер каталога")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Источники TMDB")
        shot("settings-catalog")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        focus("Авто")
        see("Проверяем…")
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
        shot("settings-catalog-tmdb")

        repeat(6) { key(KeyEvent.KEYCODE_DPAD_UP) }
        focus("Авто")
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        focus("Только напрямую")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        see("Зеркала отключены")
        see("Проверяем…")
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

    private fun waitFor(step: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (!ready()) {
            check(SystemClock.uptimeMillis() < deadline) {
                "$step; focus: ${text(focused(root()))}; screen: ${text(root())}"
            }
            SystemClock.sleep(50)
        }
        passed += step
    }

    private fun shot(name: String) {
        waitForIdleSync()
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        File(shots, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
