package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.tv.MainActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Navigation rules of docs/25-navigation.md on a synthetic screen built like the real ones
 * (menu + loading content + page of rows + modal panel), driven by real D-pad events.
 * `-e mode legacy` builds the structure used before the navigation model (plain rows, item
 * relocation of the page, overlay without a boundary) and reports the rules it breaks.
 */
class NavigationProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); super.onCreate(arguments); start() }

    private val focused = AtomicReference("none")
    private val railFocusedEver = AtomicBoolean(false)
    private val railFocused = AtomicBoolean(false)
    private val loading = AtomicBoolean(true)
    private val modal = AtomicBoolean(false)
    private val pageScroll = AtomicInteger(-1)

    override fun onStart() {
        val strict = args.getString("mode") != "legacy"
        val failures = mutableListOf<String>()
        try {
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            val ready = CountDownLatch(1)
            runOnMainSync { activity.setContent { PlasmaTheme { Harness(strict); SideEffect { ready.countDown() } } } }
            check(ready.await(5, TimeUnit.SECONDS)) { "no composition" }

            // 1. Loading: nothing to focus yet. Focus must stay out of the menu.
            Thread.sleep(LOADING_MS + 600)
            if (railFocusedEver.get()) failures += "loading: focus fell into the menu"
            if (focused.get() != "header-0") failures += "loading: initial target is ${focused.get()}, expected header-0"

            // 2. Row end: Right on the last item of a row does not leave the row.
            key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN) // header → rowA → rowB (collection)
            repeat(ITEMS + 2) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
            if (focused.get() != "B-${ITEMS - 1}") failures += "row end: Right left the row (${focused.get()})"

            // 3. Remembered position: Up to row A, Down again lands on the remembered item of row B.
            key(KeyEvent.KEYCODE_DPAD_UP)
            val inA = focused.get()
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            if (focused.get() != "B-${ITEMS - 1}") failures += "restore: row B re-entered at ${focused.get()} (from $inA)"

            // 4. Page top: back to the first section shows the top of the page (hero).
            key(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP)
            Thread.sleep(700)
            if (!focused.get().startsWith("header")) failures += "page: Up did not reach the header (${focused.get()})"
            if (pageScroll.get() != 0) failures += "page: hero not visible after returning up (scroll=${pageScroll.get()})"

            // 4a. Top edge: Up from the topmost item stays; the invisible content anchor is out of reach.
            val topItem = focused.get()
            key(KeyEvent.KEYCODE_DPAD_UP)
            if (focused.get() != topItem) failures += "top: Up from $topItem moved focus to ${focused.get()}"
            if (railFocused.get()) failures += "top: Up from $topItem opened the menu"

            // 5. Menu only by explicit Left from the leftmost item; Right returns to the same item.
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            val before = focused.get()
            repeat(ITEMS + 1) { key(KeyEvent.KEYCODE_DPAD_LEFT) }
            if (!railFocused.get()) failures += "menu: Left from the first item did not open the menu (${focused.get()})"
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            if (focused.get() != "A-0") failures += "menu: Right returned to ${focused.get()} instead of A-0 (row was at $before)"

            // 6. Modal: arrows never leave the panel; Back closes it and returns focus to the opener.
            key(KeyEvent.KEYCODE_DPAD_UP)
            if (focused.get() != "header-0") failures += "page: Up from A-0 went to ${focused.get()} (menu focused=${railFocused.get()})"
            key(KeyEvent.KEYCODE_DPAD_CENTER) // header-0 opens the panel
            Thread.sleep(300)
            if (!focused.get().startsWith("modal")) failures += "modal: panel did not take focus (${focused.get()})"
            listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT).forEach { k ->
                key(k)
                if (!focused.get().startsWith("modal")) failures += "modal: ${KeyEvent.keyCodeToString(k)} escaped to ${focused.get()}"
            }
            key(KeyEvent.KEYCODE_BACK)
            Thread.sleep(300)
            if (modal.get()) failures += "modal: Back did not close the panel"
            else if (focused.get() != "header-0") failures += "modal: focus after closing is ${focused.get()}, expected header-0"

            val mode = if (strict) "strict" else "legacy"
            finish(if (failures.isEmpty()) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
                putString("result", if (failures.isEmpty()) "PASS ($mode): loading, row ends, restore, page top, top edge, menu entry/return, modal"
                    else "FAIL ($mode): " + failures.distinct().joinToString("; "))
            })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("result", "ERROR: ${e.javaClass.simpleName}: ${e.message}") })
        }
    }

    private fun key(vararg codes: Int) = codes.forEach { sendKeyDownUpSync(it); Thread.sleep(160) }

    // Losing focus to an untracked node (menu, content anchor) is visible as "left:<id>".
    private fun Modifier.track(id: String) = onFocusChanged {
        if (it.isFocused) focused.set(id) else focused.compareAndSet(id, "left:$id")
    }

    @Composable
    private fun Harness(strict: Boolean) {
        val shell = rememberFocusShell()
        var loaded by remember { mutableStateOf(false) }
        var panel by remember { mutableStateOf(false) }
        val opener = remember { FocusRequester() }
        LaunchedEffect(Unit) { kotlinx.coroutines.delay(LOADING_MS); loaded = true; loading.set(false) }
        LaunchedEffect(panel) { modal.set(panel); if (!panel && loaded) { withFrameNanos { }; runCatching { opener.requestFocus() } } }
        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
            // The panel lives inside the screen, as the player's panels do.
            val content: @Composable BoxScope.() -> Unit = {
                if (loaded) Page(strict, opener) { panel = true }
                if (panel) {
                    val first = remember { FocusRequester() }
                    val body: @Composable ColumnScope.() -> Unit = {
                        repeat(3) { i ->
                            OptionRow("Дорожка ${i + 1}", null, i == 0, {}, Modifier.track("modal-$i")
                                .then(if (i == 0) Modifier.focusRequester(first) else Modifier))
                        }
                    }
                    if (strict) PlayerSheet({ panel = false }, first, content = body)
                    else {
                        // Former PlayerSheet: an overlay drawn over the controls without a focus boundary.
                        androidx.activity.compose.BackHandler { panel = false }
                        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.CenterEnd) {
                            Column(Modifier.width(PlasmaSize.PlayerSheet).fillMaxHeight().background(PlasmaColors.Surface1), content = body)
                        }
                        RequestFocusOnShow(first)
                    }
                }
            }
            if (strict) ContentZone(shell, content = content)
            else Box(Modifier.fillMaxSize().focusRestorer().focusGroup(), content = content)
            Box(Modifier.onFocusChanged { railFocused.set(it.hasFocus); if (it.hasFocus) railFocusedEver.compareAndSet(false, loading.get()) }) {
                NavRail(shell, "home", {}, {}, {}, {}, {}, onHistory = {}, onBack = null)
            }
        }
    }

    @Composable
    private fun Page(strict: Boolean, opener: FocusRequester, onOpen: () -> Unit) {
        val scroll = rememberScrollState()
        val page = rememberFocusPageState(scroll)
        SideEffect { pageScroll.set(scroll.value) }
        LaunchedEffect(scroll) { snapshotFlow { scroll.value }.collect { pageScroll.set(it) } }
        val header = remember { FocusRequester() }
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { header.requestFocus() } }
        val column: @Composable () -> Unit = {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.x16),
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                Column(if (strict) Modifier.focusSection(page, 0) else Modifier) {
                    Spacer(Modifier.height(PlasmaSize.HeroHeight)) // hero/backdrop area: not focusable
                    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                        Button(onClick = onOpen, modifier = Modifier.focusRequester(header).focusRequester(opener).track("header-0")) { Text("Смотреть") }
                        OutlinedButton(onClick = {}, modifier = Modifier.track("header-1")) { Text("В избранное") }
                        OutlinedButton(onClick = {}, modifier = Modifier.track("header-2")) { Text("Подробнее") }
                    }
                }
                // key(): focus memory identifies children by composite key; unkeyed loop items collide.
                listOf("A", "B", "C").forEachIndexed { index, name -> key(name) {
                    Column(if (strict) Modifier.focusSection(page, index + 1) else Modifier) {
                        Text("Ряд $name")
                        val items: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                            items((0 until ITEMS).toList()) { i ->
                                ContentCard({}, Modifier.size(PlasmaSize.PosterWidth, PlasmaSize.PosterHeight).track("$name-$i")) { Text("$name$i") }
                            }
                        }
                        if (strict) FocusRow(content = items)
                        else LazyRow(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), content = items)
                    }
                } }
                Spacer(Modifier.height(PlasmaSize.HeroHeight))
            }
        }
        if (strict) FocusPage(page, column) else column()
    }

    private companion object {
        const val LOADING_MS = 1_500L
        const val ITEMS = 3 // short rows: their end lies left of the header buttons' right edge
    }
}
