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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import app.plasmatv.design.LazyOptionSheet
import app.plasmatv.design.OptionRow
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.SkeletonTextLine
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.ui.PlasmaTheme
import androidx.tv.material3.MaterialTheme
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/**
 * Emulator probe for LIC-SCREEN-P2:
 * 1. Cold entry into «Лицензии открытого ПО»: focus lands on the first license row, not «Готово».
 * 2. Navigating to a row in the middle of the list (~70 steps down), opening its license text and
 *    pressing Back restores scroll position and focus onto that exact row.
 * 3. D-pad Down reaches the end of the list and moves to «Готово».
 *
 * Screenshots are written to `files/lic-screen-p2/`.
 */
class OpenSourceLicensesProbe : Instrumentation() {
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
        try {
            shots = File(targetContext.filesDir, "lic-screen-p2").apply { deleteRecursively(); mkdirs() }
            activity = startActivitySync(
                Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as ComponentActivity
            waitForIdleSync()
            root()
            settle(1_000)
            runBlocking { container.settings.setAll(mapOf(SettingKeys.LANGUAGE to "ru-RU")) }
            delayedManifestFocus()
            offscreenRestoreFocus()
            showAbout()

            // Navigate down to «Лицензии открытого ПО» and open it (cold entry).
            moveToRow("Лицензии открытого ПО", maxSteps = 10)
            ok()
            settle(1_200)

            sees("Лицензии открытого ПО", "licenses sheet opened")
            val firstRow = focused()
            check(firstRow.startsWith("@solidjs/signals")) {
                "Cold entry focused '$firstRow' instead of '@solidjs/signals'; screen: ${screen()}"
            }
            passed += "cold entry focused first row: $firstRow"
            shot("01-cold-entry-first-row")

            // Move to the middle of the ~145-item list (off-screen from index 0).
            var steps = 0
            while (steps < 70) {
                down(fast = true)
                steps++
                if (focused().startsWith("Готово")) break
            }
            settle(400)
            val middleRow = focused()
            check(middleRow.isNotBlank() && middleRow != firstRow && !middleRow.startsWith("Готово")) {
                "Expected middle license row after $steps steps, got '$middleRow'"
            }
            passed += "reached middle row after $steps steps: $middleRow"

            // Open license text, then press Back to return to the list.
            ok()
            settle(800)
            sees("Прокрутка", "license text sheet opened")
            back()
            settle(800)

            val restoredRow = focused()
            check(restoredRow == middleRow) {
                "Expected focus restored to '$middleRow' after Back, got '$restoredRow'; screen: ${screen()}"
            }
            passed += "restored focus and scroll to middle row: $restoredRow"
            shot("02-return-middle-row")

            // Walk D-pad Down to the end of the list until «Готово» is reached.
            var lastLicenseRow = restoredRow
            var tailSteps = 0
            while (tailSteps < 200) {
                down(fast = true)
                tailSteps++
                val current = focused()
                if (current.startsWith("Готово")) break
                if (current.isNotBlank()) lastLicenseRow = current
            }
            settle(400)
            check(focused().startsWith("Готово")) {
                "Did not reach 'Готово' at end of list after $tailSteps steps; focused='${focused()}'"
            }
            // Step back up once so the last license row is focused for the end-of-list frame.
            up()
            settle(400)
            val endRow = focused()
            check(endRow == lastLicenseRow && !endRow.startsWith("Готово")) {
                "Expected last license row '$lastLicenseRow' above 'Готово', got '$endRow'"
            }
            passed += "reached end of list ($tailSteps steps down): $endRow"
            shot("03-end-of-list")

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

    private fun delayedManifestFocus() {
        runOnMainSync { activity.setContent { } }
        settle(200)
        runOnMainSync {
            activity.setContent {
                PlasmaTheme {
                    var entries by remember { mutableStateOf<List<String>?>(null) }
                    LaunchedEffect(Unit) {
                        delay(500)
                        entries = listOf("First delayed license", "Second delayed license")
                    }
                    val firstFocus = remember { FocusRequester() }
                    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                        LazyOptionSheet(
                            title = "Задержка манифеста",
                            onDismiss = {},
                            closeLabel = "Готово",
                            initialFocus = firstFocus,
                            focusReady = entries != null,
                            focusKey = entries?.firstOrNull(),
                            initialScrollIndex = if (entries != null) 0 else null,
                        ) {
                            val items = entries
                            if (items == null) {
                                items(4) { SkeletonTextLine(1f, MaterialTheme.typography.bodySmall) }
                            } else {
                                items(items, key = { it }) { item ->
                                    OptionRow(
                                        item,
                                        null,
                                        false,
                                        {},
                                        modifier = if (item == items.first()) Modifier.focusRequester(firstFocus) else Modifier,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        settle(150)
        val loadingFocus = focused()
        check(loadingFocus.startsWith("Готово")) {
            "During loading expected focus on 'Готово', got '$loadingFocus'"
        }
        settle(700)
        val loadedFocus = focused()
        check(loadedFocus.startsWith("First delayed license")) {
            "After delayed manifest arrived expected focus on 'First delayed license', got '$loadedFocus'"
        }
        passed += "delayed manifest moved focus from 'Готово' to '$loadedFocus'"
    }

    private fun offscreenRestoreFocus() {
        runOnMainSync { activity.setContent { } }
        settle(200)
        val allItems = List(150) { "License item $it" }
        val targetIndex = 70
        val targetId = allItems[targetIndex]
        runOnMainSync {
            activity.setContent {
                PlasmaTheme {
                    val restoreFocus = remember { FocusRequester() }
                    val listState = rememberLazyListState(0)
                    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                        LazyOptionSheet(
                            title = "Восстановление вне экрана",
                            onDismiss = {},
                            closeLabel = "Готово",
                            listState = listState,
                            initialFocus = restoreFocus,
                            focusReady = true,
                            focusKey = targetId,
                            initialScrollIndex = targetIndex,
                        ) {
                            items(allItems, key = { it }) { item ->
                                OptionRow(
                                    item,
                                    null,
                                    false,
                                    {},
                                    modifier = if (item == targetId) Modifier.focusRequester(restoreFocus) else Modifier,
                                )
                            }
                        }
                    }
                }
            }
        }
        settle(600)
        val restored = focused()
        check(restored.startsWith(targetId)) {
            "Expected offscreen item '$targetId' scrolled into view and focused, got '$restored'"
        }
        passed += "offscreen item scrolled and focused: $restored"
    }

    private fun showAbout() {
        runOnMainSync { activity.setContent { } }
        settle()
        runOnMainSync {
            activity.setContent {
                PlasmaTheme {
                    val settings by container.settings.settings.collectAsState(initial = null)
                    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                        SettingsScreen(container, settings, initialSection = "ABOUT")
                    }
                }
            }
        }
        settle(1_200)
    }

    private fun moveToRow(prefix: String, maxSteps: Int) {
        if (focused().startsWith(prefix)) return
        repeat(maxSteps) {
            down()
            if (focused().startsWith(prefix)) return
        }
        error("Could not focus row starting with '$prefix'; focused='${focused()}', screen='${screen()}'")
    }

    private fun settle(ms: Long = 350) {
        waitForIdleSync()
        SystemClock.sleep(ms)
        waitForIdleSync()
    }

    private fun press(code: Int, fast: Boolean = false) {
        sendKeyDownUpSync(code)
        if (fast) {
            waitForIdleSync()
            SystemClock.sleep(60)
        } else {
            settle()
        }
    }

    private fun ok() = press(KeyEvent.KEYCODE_DPAD_CENTER)
    private fun up() = press(KeyEvent.KEYCODE_DPAD_UP)
    private fun down(fast: Boolean = false) = press(KeyEvent.KEYCODE_DPAD_DOWN, fast)
    private fun back() = press(KeyEvent.KEYCODE_BACK)

    private fun root(): AccessibilityNodeInfo? {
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

    private fun sees(text: String, step: String) {
        check(text in screen()) { "$step: '$text' is not on screen: ${screen()}" }
        passed += "$step: «$text»"
    }

    private fun shot(name: String) {
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        File(shots, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
