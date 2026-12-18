package app.plasmatv.tv.ui.settings

import android.app.Activity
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import app.plasmatv.design.PlasmaColors
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.ui.PlasmaTheme
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Remote-control walk through the pages of A59-P3 on the real settings screen: choosing a language is stored for the
 * current profile, Back from «Автовыбор раздачи» returns the focus to its row. Asserts the stored value and the focused
 * node; screenshots go to `files/pages-ui/`. Changes the language of the current profile and restores it:
 * a disposable emulator only.
 */
class SettingsPagesProbe : Instrumentation() {
    private lateinit var activity: ComponentActivity
    private lateinit var shots: File
    private val passed = mutableListOf<String>()
    private val container get() = (targetContext.applicationContext as PlasmaApp).container

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        try {
            shots = File(targetContext.filesDir, "pages-ui").apply { deleteRecursively(); mkdirs() }
            activity = startActivitySync(Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            waitForIdleSync()
            root()
            settle(1_000)
            language("ru-RU")
            try {
                updateDialog()
                languageIsStored()
                autoPickBack()
                pages()
                longName()
            } finally {
                language("ru-RU")
            }
            result.putString("passed", passed.joinToString("\n"))
            result.putInt("count", passed.size)
            runOnMainSync { activity.finish() }
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            runCatching { shot("failure") }
            result.putString("passed", passed.joinToString("\n"))
            result.putString("failure", e.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    /**
     * The offer is saved in the device preferences before the run (`pending`, 9.9.9) and shown by home on start:
     * the dialog says the same in the language of the profile.
     */
    private fun updateDialog() {
        sees("Доступна версия 9.9.9", "the offer of the saved release opens on home")
        sees("Позже", "Russian buttons")
        sees("вышла 5 декабря", "Russian date")
        shot("update-ru")
        language("en-US")
        settle(1_000)
        sees("Version 9.9.9 is available", "English title")
        sees("Later", "English button")
        sees("released December 5", "English date")
        check("Доступна" !in screen() && "Позже" !in screen() && "вышла" !in screen()) { "Russian is left in English: ${screen()}" }
        passed += "no Russian text is left in the English dialog"
        shot("update-en")
        back()
        language("ru-RU")
        settle(500)
    }

    /**
     * The longest names fit whole: the tile is as wide as the name needs. The first profile is renamed for the walk
     * (tiles outside the screen are not composed) and gets its name back.
     */
    private fun longName() {
        val first = runBlocking { container.profiles.profiles.first().first() }
        try {
            for (name in listOf("Ждановская-Щербакова", "Александра-Мирослава")) {
                runBlocking { container.profiles.edit(first.id, name, first.color) }
                show("PROFILES")
                shot("page-long-name-" + name.take(4).lowercase())
                sees(name, "the long name is on screen")
                val width = tileWidthPx(name)
                val base = 158 * targetContext.resources.displayMetrics.density
                check(width > base) { "tile of $name is $width px, not wider than the common $base px" }
                passed += "tile of «$name» is wider than the common one: $width px"
            }
        } finally {
            runBlocking { container.profiles.edit(first.id, first.name, first.color) }
        }
    }

    private fun tileWidthPx(name: String): Int {
        fun find(node: AccessibilityNodeInfo?): android.graphics.Rect? {
            if (node == null) return null
            if (node.text?.toString() == name) {
                // The tile is the clickable ancestor.
                var tile: AccessibilityNodeInfo? = node
                while (tile != null && !tile.isClickable) tile = tile.parent
                return android.graphics.Rect().also { (tile ?: node).getBoundsInScreen(it) }
            }
            for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
            return null
        }
        return checkNotNull(find(root())) { "no tile for $name: ${screen()}" }.width()
    }

    private fun language(code: String) = runBlocking { container.settings.setAll(mapOf(SettingKeys.LANGUAGE to code)) }
    private fun storedLanguage() = runBlocking { container.settings.current().language }

    private fun show(section: String?) {
        runOnMainSync { activity.setContent { } }
        settle()
        runOnMainSync {
            activity.setContent {
                PlasmaTheme {
                    val settings by container.settings.settings.collectAsState(initial = null)
                    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                        key(section) { SettingsScreen(container, settings, initialSection = section) }
                    }
                }
            }
        }
        settle(1_500)
    }

    private fun languageIsStored() {
        show("INTERFACE")
        focus("Язык интерфейса", "interface page opens on the language row")
        sees("Русский", "the row names the stored language")
        ok()
        sees("Язык профиля", "the sheet names the profile")
        shot("language-sheet")
        down()
        shot("language-english")
        ok()
        check(storedLanguage() == "en-US") { "language after choosing English: ${storedLanguage()}; screen: ${screen()}" }
        passed += "OK on English stores en-US for the current profile"
        sees("English", "the row shows the new language")
        shot("language-after")
        language("ru-RU")
    }

    /** A frame of every page this package touched, for the comparison with the mockups. */
    private fun pages() {
        for (section in listOf("PROFILES", "ABOUT", "INTERFACE", "PLAYBACK")) {
            show(section)
            shot("page-" + section.lowercase())
            passed += "snapshot page-${section.lowercase()}"
        }
    }

    private fun autoPickBack() {
        show("PLAYBACK")
        focus("Автовыбор раздачи", "playback page opens on the auto-pick row")
        ok()
        sees("Воспроизведение", "the nested page shows its crumb")
        check(!focused().startsWith("Автовыбор раздачи")) { "focus did not move into the page: ${focused()}" }
        passed += "focus is inside the nested page"
        shot("autopick-page")
        back()
        focus("Автовыбор раздачи", "Back returns the focus to the row that opened the page")
        shot("autopick-back")
    }

    private fun settle(ms: Long = 450) { waitForIdleSync(); SystemClock.sleep(ms); waitForIdleSync() }
    private fun press(code: Int) { sendKeyDownUpSync(code); settle() }
    private fun ok() = press(KeyEvent.KEYCODE_DPAD_CENTER)
    private fun up(times: Int = 1) = repeat(times) { press(KeyEvent.KEYCODE_DPAD_UP) }
    private fun down(times: Int = 1) = repeat(times) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
    private fun left() = press(KeyEvent.KEYCODE_DPAD_LEFT)
    private fun right() = press(KeyEvent.KEYCODE_DPAD_RIGHT)
    private fun back() = press(KeyEvent.KEYCODE_BACK)

    private fun root(): AccessibilityNodeInfo? {
        // The client-side cache lags behind focus changes made by the keys just sent.
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow?.also { it.refresh() }
    }

    private fun texts(node: AccessibilityNodeInfo?, into: MutableList<String>) {
        if (node == null) return
        (node.text ?: node.contentDescription)?.let { into += it.toString().replace("\u2060", "") }
        for (i in 0 until node.childCount) texts(node.getChild(i), into)
    }

    private fun focusedNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        for (i in 0 until node.childCount) focusedNode(node.getChild(i))?.let { return it }
        return node.takeIf { it.isFocused }
    }

    private fun focused(): String = mutableListOf<String>().also { texts(focusedNode(root()), it) }.joinToString(" | ")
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
}
