package app.plasmatv.tv.ui.sync

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import app.plasmatv.design.NavRail
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.RootBackHandler
import app.plasmatv.design.SyncIndicatorPhase
import app.plasmatv.design.rememberFocusShell
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.ui.PlasmaTheme
import java.io.File
import kotlin.math.abs

/**
 * ДС 7.8 против макетов `sync-indicator-home.html` (свёрнутый: спиннер 56 dp под логотипом, по центру
 * колонки) и `sync-indicator-menu-open.html` (раскрытый: строка 62 dp, спиннер ~64 dp): позиция ±4 dp,
 * индикатор не получает фокус, пункты меню не сдвигаются. «Главная» — тяжёлый экран: дуга статична.
 */
class SyncIndicatorProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        try {
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            runOnMainSync {
                activity.setContent {
                    PlasmaTheme {
                        val shell = rememberFocusShell()
                        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                            // Back — публичный вход в меню (FocusShell.openRail): без фокуса в контенте стрелка не открывает rail.
                            RootBackHandler(shell, enabled = true)
                            NavRail(shell, "home", {}, {}, {}, {}, {}, {}, null,
                                syncPhase = SyncIndicatorPhase.Syncing, syncAnimate = false)
                        }
                    }
                }
            }
            Thread.sleep(400)
            waitForIdleSync()
            val density = targetContext.resources.displayMetrics.density

            // Свёрнутый rail: кольцо спиннера под логотипом, по центру колонки (макет: 56 dp, центр 36 dp).
            // Дуга — 90°, её bbox смещён вправо (то же в макете); центрирование проверяется по кольцу.
            val collapsed = checkNotNull(uiAutomation.takeScreenshot())
            val ring = scanColor(collapsed, PlasmaColors.Surface4, 0f, 54f, 72f, 100f, density)
            check(ring != null) { "Sync indicator ring missing in the collapsed rail" }
            val topDp = ring.top / density
            check(abs(topDp - 56f) <= 4f) { "Collapsed indicator top $topDp dp, mockup 56 dp (±4)" }
            val centerDp = (ring.left + ring.right) / 2f / density
            check(abs(centerDp - 36f) <= 4f) { "Collapsed indicator center $centerDp dp, rail center 36 dp (±4)" }
            save(collapsed, "sync-indicator-collapsed.png")
            val homeCollapsed = bounds("Главная")

            // Раскрытый rail: Back открывает меню (единственный публичный вход без фокуса в контенте).
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            Thread.sleep(500)
            waitForIdleSync()
            val expanded = checkNotNull(uiAutomation.takeScreenshot())
            val rowRing = scanColor(expanded, PlasmaColors.Surface4, 12f, 56f, 44f, 84f, density)
            check(rowRing != null) { "Sync indicator ring missing in the expanded rail" }
            val rowTopDp = rowRing.top / density
            check(abs(rowTopDp - 64f) <= 4f) { "Expanded indicator top $rowTopDp dp, mockup 64 dp (±4)" }
            val rowCenterDp = (rowRing.left + rowRing.right) / 2f / density
            check(abs(rowCenterDp - 26f) <= 4f) { "Expanded indicator center $rowCenterDp dp, mockup 26 dp (±4)" }
            val syncing = node("Синхронизация…")
            check(syncing != null) { "«Синхронизация…» text missing in the expanded rail; tree: ${treeText()}" }
            check(syncing?.isFocusable == false) { "Indicator took focus" }
            val focusedBounds = Rect().also { uiAutomation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.getBoundsInScreen(it) }
            val homeExpanded = bounds("Главная")
            check(homeExpanded != null && focusedBounds != null &&
                focusedBounds.contains(homeExpanded.centerX(), homeExpanded.centerY())) {
                "Focus did not stay in «Главная»: $focusedBounds vs $homeExpanded"
            }
            check(homeCollapsed != null) { "«Главная» bounds not measured collapsed" }
            check(abs(homeExpanded.top - homeCollapsed.top) <= 4f * density) {
                "Menu items shifted vertically: $homeCollapsed -> $homeExpanded"
            }
            save(expanded, "sync-indicator-expanded.png")
            finish(Activity.RESULT_OK, Bundle().apply {
                putString("result", "PASS: collapsed top $topDp dp (mockup 56), center $centerDp dp (36); " +
                    "expanded top $rowTopDp dp (mockup 64); focus in «Главная», items unmoved")
            })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("result", "FAIL: ${e.message}") })
        }
    }

    private fun save(bitmap: Bitmap, name: String) {
        File(targetContext.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun bounds(label: String): Rect? = node(label)?.let { Rect().also(it::getBoundsInScreen) }

    /** Все тексты и описания узлов дерева доступности — для отладки расхождения макета и кода. */
    private fun treeText(): String {
        val out = mutableListOf<String>()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            node.text?.toString()?.takeIf { it.isNotEmpty() }?.let { out += "t:$it" }
            node.contentDescription?.toString()?.takeIf { it.isNotEmpty() }?.let { out += "d:$it" }
            repeat(node.childCount) { walk(node.getChild(it)) }
        }
        walk(uiAutomation.rootInActiveWindow)
        return out.joinToString(" | ")
    }

    private fun node(label: String) = find(uiAutomation.rootInActiveWindow, label)

    private fun find(root: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val description = root.contentDescription?.toString()
        if (root.text?.toString() == label || description == label) return root
        repeat(root.childCount) { find(root.getChild(it), label)?.let { return it } }
        return null
    }

    /** Ограничивающий прямоугольник пикселей, близких к [color], в области в dp; null, если нет. */
    private fun scanColor(bitmap: Bitmap, color: androidx.compose.ui.graphics.Color,
        leftDp: Float, topDp: Float, rightDp: Float, bottomDp: Float, density: Float): Rect? {
        val target = android.graphics.Color.rgb(
            (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
        val x0 = (leftDp * density).toInt().coerceIn(0, bitmap.width)
        val y0 = (topDp * density).toInt().coerceIn(0, bitmap.height)
        val x1 = (rightDp * density).toInt().coerceIn(0, bitmap.width)
        val y1 = (bottomDp * density).toInt().coerceIn(0, bitmap.height)
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                if (distance(bitmap.getPixel(x, y), target) <= 40 * 40) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x += 2
            }
            y += 2
        }
        return if (minX == Int.MAX_VALUE) null else Rect(minX, minY, maxX + 2, maxY + 2)
    }

    private fun distance(pixel: Int, color: Int): Int {
        val dr = android.graphics.Color.red(pixel) - android.graphics.Color.red(color)
        val dg = android.graphics.Color.green(pixel) - android.graphics.Color.green(color)
        val db = android.graphics.Color.blue(pixel) - android.graphics.Color.blue(color)
        return dr * dr + dg * dg + db * db
    }
}