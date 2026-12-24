package app.plasmatv.tv.ui.settings

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaIcon
import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.tv.ui.PlasmaTheme
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Programmatic check of the «Путь сохранения» row (REV-Q3B-TAILS P1): the value is a server path
 * of any length, and the criterion is that the title and the description stay visible at the
 * normal row height while the value truncates within its share of the row width. The probe
 * renders the real [SettingField] — the same component the TorrServer parameters page composes —
 * inside the real container chain of the settings screen (the ContentStart/SafeEnd padding, the
 * 280 dp menu column and the gap decide the details-column width), so the row receives its real
 * width — 488 dp in the 960 × 540 viewport — without a hard-coded bound. The value is read
 * through the component's own [SettingField.onValueLayout] seam, the pattern of the menu title
 * probe (REV-PQ1 P2-6): it measures the component, not a copy of it. The row height comes from
 * [androidx.compose.ui.layout.onGloballyPositioned] on the modifier the real page passes.
 */
class SettingFieldValueProbe : Instrumentation() {
    private lateinit var activity: ComponentActivity
    private val passed = mutableListOf<String>()

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        try {
            // The activity first: it waits until the application container exists.
            activity = startActivitySync(Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            waitForIdleSync()
            // The first query connects accessibility; Compose publishes its tree only after that.
            root()
            settle(1_000)
            rows()
            result.putString("passed", passed.joinToString("\n"))
            result.putInt("count", passed.size)
            runOnMainSync { activity.finish() }
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("passed", passed.joinToString("\n"))
            result.putString("failure", e.stackTraceToString())
            // The activity may never have started; touching it then crashes the process before the result.
            if (::activity.isInitialized) runCatching { runOnMainSync { activity.finish() } }
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    /** Every case as the real [SettingField] at the real details-column width of the settings screen. */
    private fun rows() {
        lateinit var density: Density
        val layouts = AtomicReferenceArray<TextLayoutResult?>(CASES.size)
        val rowHeights = AtomicReferenceArray<Int>(CASES.size)
        runOnMainSync {
            activity.setContent {
                app.plasmatv.tv.ui.PlasmaTheme {
                    density = LocalDensity.current
                    // The chain of the settings screen (SettingsScreen.kt): the padding, the menu
                    // column and the gap decide the details-column width; the heading above it
                    // shifts the rows down without changing their width.
                    Column(Modifier.fillMaxSize().background(PlasmaColors.Bg)
                        .padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.SafeTop)) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x8)) {
                            Column(Modifier.width(PlasmaSize.SettingsMenu)) { /* the menu column only sets the width */ }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                                CASES.forEachIndexed { index, case ->
                                    SettingField(case.label, case.value, {},
                                        modifier = Modifier.onGloballyPositioned { rowHeights.set(index, it.size.height) },
                                        icon = PlasmaIcon.Folder,
                                        description = DESCRIPTION,
                                        onValueLayout = { layouts.set(index, it) })
                                }
                            }
                        }
                    }
                }
            }
        }
        settle(1_500)

        // The caps the criterion names: the value stays within its share, the row keeps its height.
        val capPx = with(density) { PlasmaSize.SettingValueMax.toPx() }
        val rowPx = with(density) { PlasmaSize.SettingRow.toPx() }
        CASES.forEachIndexed { index, case ->
            val layout = checkNotNull(layouts.get(index)) { "«${case.label}»: the component did not lay out the value" }
            val rowHeight = checkNotNull(rowHeights.get(index)) { "«${case.label}»: the row was not laid out" }
            check(layout.lineCount == 1) {
                "«${case.label}» «${case.value.take(24)}»: the value took ${layout.lineCount} lines — the row grows and the description drops out"
            }
            check(layout.size.width <= capPx) {
                "«${case.label}» «${case.value.take(24)}»: the value is ${layout.size.width.toInt()} px wide, over its ${capPx.toInt()} px share"
            }
            check(rowHeight <= rowPx.toInt() + 1) {
                "«${case.label}» «${case.value.take(24)}»: the row is ${rowHeight} px tall, the normal height is ${rowPx.toInt()} px"
            }
            passed += "«${case.label}» «${case.value.take(20)}…»: значение ${layout.size.width.toInt()} px ≤ ${capPx.toInt()} px, одна строка, высота ${rowHeight} px"
        }
        // The title and the description of the real row are on screen.
        check(TITLE in screen()) { "the title is not on screen: ${screen()}" }
        check(DESCRIPTION in screen()) { "the description is not on screen: ${screen()}" }
        passed += "название «$TITLE» и описание «$DESCRIPTION» на экране"
    }

    private fun settle(ms: Long = 450) { waitForIdleSync(); SystemClock.sleep(ms); waitForIdleSync() }

    private fun root(): AccessibilityNodeInfo? {
        // The client-side cache lags behind content changes; the query connects accessibility.
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow?.also { it.refresh() }
    }

    private fun texts(node: AccessibilityNodeInfo?, into: MutableList<String>) {
        if (node == null) return
        (node.text ?: node.contentDescription)?.let { into += it.toString().replace("\u2060", "") }
        for (i in 0 until node.childCount) texts(node.getChild(i), into)
    }

    private fun screen(): String = mutableListOf<String>().also { texts(root(), it) }.joinToString(" | ")

    private data class Case(val label: String, val value: String)

    private companion object {
        /** The real row of the TorrServer parameters page (TorrServerParams.kt). */
        const val TITLE = "Путь сохранения"
        const val DESCRIPTION = "Папка для файла кеша на диске"

        /** The review scenario path; the criterion is «при любом пути», so more lengths follow. */
        val REVIEW_PATH = "/storage/emulated/0/Android/data/ru.yourok.torrserve/files/torrents-cache"
        val CASES = listOf(
            Case(TITLE, REVIEW_PATH),
            Case(TITLE, REVIEW_PATH + "/0123456789abcdef/".repeat(6)),
            Case(TITLE, "/storage/defaults"),
        )
    }
}