package app.plasmatv.tv.ui.settings

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextLayoutResult
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaIcon
import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.design.SettingsNavItem
import app.plasmatv.design.StatusLevel
import java.io.File
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Programmatic check of the one-line section title (design system 4, 8.5, A59-P2 3): every real menu pair
 * «title + status» of `menuStatus` (SettingsScreen.kt), in Russian and in English, is rendered as the real
 * [SettingsNavItem] in the real 280 dp menu width, and the title is checked as the component itself lays it out —
 * the probe reads the component's real `TextLayoutResult` (REV-PQ1 P2-6). Every title is one line and is not cut;
 * a long server name of the search section is cut in the status, never in the title. A screenshot goes to
 * `files/settings-menu-title/`.
 */
class SettingsMenuTitleProbe : Instrumentation() {
    private lateinit var activity: ComponentActivity
    private lateinit var shots: File
    private val passed = mutableListOf<String>()

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        try {
            shots = File(targetContext.filesDir, "settings-menu-title").apply { deleteRecursively(); mkdirs() }
            // The activity first: it waits until the application container exists.
            activity = startActivitySync(Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            waitForIdleSync()
            // The first query connects accessibility; Compose publishes its tree only after that.
            root()
            settle(1_000)
            grid()
            shot("grid")
            result.putString("passed", passed.joinToString("\n"))
            result.putInt("count", passed.size)
            runOnMainSync { activity.finish() }
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            runCatching { shot("failure") }
            result.putString("passed", passed.joinToString("\n"))
            result.putString("failure", e.stackTraceToString())
            // The activity may never have started; touching it then crashes the process before the result.
            if (::activity.isInitialized) runCatching { runOnMainSync { activity.finish() } }
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    /** The menu column of the real screen: every case as the real [SettingsNavItem] at its real width. */
    private fun grid() {
        // REV-PQ1 P2-6: the probe observes the title as the component actually lays it out, through
        // the component's own onTitleLayout seam. The previous version re-measured a copy of the
        // title with its own TextMeasurer at a hard-coded maxLines = 2, so mutating the component's
        // maxLines to 1 stayed green — it measured the probe, not the component.
        val layouts = AtomicReferenceArray<TextLayoutResult?>(CASES.size)
        runOnMainSync {
            activity.setContent {
                app.plasmatv.tv.ui.PlasmaTheme {
                    // REV-PQ1 P2: the menu width lives in an inner column. As one chain
                    // `.fillMaxSize().…width(…)` it did nothing: fillMaxSize pins the minimum width
                    // to the screen width and width(…) then hits that floor — the rows stretched to
                    // 960 dp and the "real 280 dp menu width" claim above was false.
                    // The scroll wrapper is a measurement aid (REV-PQ1 P2-6): the seventeen status
                    // variants do not fit one screen the way the real nine-item menu does, and a
                    // Column below the fold lays its rows out with zero remaining height — the
                    // scroll gives every row its natural layout; the width the title checks rely on
                    // is unchanged.
                    Column(Modifier.fillMaxSize().background(PlasmaColors.Bg).padding(PlasmaSpace.x4)
                        .verticalScroll(rememberScrollState())) {
                        Column(Modifier.width(PlasmaSize.SettingsMenu)) {
                            CASES.forEachIndexed { index, case ->
                                SettingsNavItem(case.icon, case.title, selected = false, onClick = { },
                                    status = case.status, level = case.level,
                                    onTitleLayout = { layouts.set(index, it) })
                            }
                        }
                    }
                }
            }
        }
        settle(1_500)

        CASES.forEachIndexed { index, case ->
            val layout = checkNotNull(layouts.get(index)) {
                "«${case.title}» + «${case.status}»: компонент не отрисовал заголовок"
            }
            check(layout.lineCount == 1) { "«${case.title}» + «${case.status}»: ${layout.lineCount} стр., ожидалась одна" }
            check(!layout.hasVisualOverflow) {
                "«${case.title}» + «${case.status}» обрезается компонентом: ${layout.size.width}×${layout.size.height}"
            }
            passed += "«${case.title}» + ${case.status ?: "—"}: одна строка, ${layout.size.width}×${layout.size.height} px, без обрезки"
        }
    }

    private fun settle(ms: Long = 450) { waitForIdleSync(); SystemClock.sleep(ms); waitForIdleSync() }

    private fun root() {
        // The client-side cache lags behind content changes; the query connects accessibility.
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        uiAutomation.rootInActiveWindow?.refresh()
    }

    private fun shot(name: String) {
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        File(shots, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * Every pair `statusOf` (SettingsScreen.kt) can put next to a menu title, with the menu's own icons.
     * The search server name is free text; «Авто» stands for the default choice.
     */
    private data class Case(val title: String, val icon: PlasmaIcon, val status: String?, val level: StatusLevel?)

    private companion object {
        val CASES = listOf(
            Case("Профили", PlasmaIcon.Person, "8", null),
            Case("Каталог", PlasmaIcon.Catalog, "Свой ключ", null),
            Case("Каталог", PlasmaIcon.Catalog, "Ключ приложения", null),
            Case("Каталог", PlasmaIcon.Catalog, "Нет ключа", StatusLevel.Error),
            Case("Поиск раздач", PlasmaIcon.Search, "Авто", null),
            Case("Поиск раздач", PlasmaIcon.Search, "Очень длинное имя своего сервера", null),
            Case("Торрент", PlasmaIcon.Server, "Встроенный", null),
            Case("Торрент", PlasmaIcon.Server, "Не настроен", StatusLevel.Warning),
            Case("Торрент", PlasmaIcon.Server, "Проверка", StatusLevel.Busy),
            Case("Торрент", PlasmaIcon.Server, "Подключён", StatusLevel.Ok),
            Case("Торрент", PlasmaIcon.Server, "Нет связи", StatusLevel.Error),
            Case("Воспроизведение", PlasmaIcon.Play, null, null),
            Case("Синхронизация", PlasmaIcon.Sync, "Нужен вход", StatusLevel.Warning),
            Case("Синхронизация", PlasmaIcon.Sync, "Включена", StatusLevel.Ok),
            Case("Пульт с телефона", PlasmaIcon.Phone, null, null),
            Case("Интерфейс", PlasmaIcon.Display, null, null),
            Case("О приложении", PlasmaIcon.Info, "1.0.0", null),
            // English profile.
            Case("Profiles", PlasmaIcon.Person, "8", null),
            Case("Catalog", PlasmaIcon.Catalog, "App key", null),
            Case("Release search", PlasmaIcon.Search, "Auto", null),
            Case("Torrent", PlasmaIcon.Server, "Not set up", StatusLevel.Warning),
            Case("Torrent", PlasmaIcon.Server, "Connected", StatusLevel.Ok),
            Case("Playback", PlasmaIcon.Play, null, null),
            Case("Sync", PlasmaIcon.Sync, "Sign-in needed", StatusLevel.Warning),
            Case("Phone remote", PlasmaIcon.Phone, null, null),
            Case("About", PlasmaIcon.Info, "1.0.0", null),
        )
    }
}
