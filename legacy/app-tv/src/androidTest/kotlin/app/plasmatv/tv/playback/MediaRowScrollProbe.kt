package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import app.plasmatv.design.*
import app.plasmatv.tv.MainActivity
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.*
import kotlin.math.roundToInt

/** Real D-pad, per-frame coordinates, nested scrolling and actual fade pixels; no network fixtures. */
class MediaRowScrollProbe : Instrumentation() {
    private data class Frame(val x: Float, val top: Float, val height: Float, val cardTop: Float, val width: Float, val parentIndex: Int, val parentOffset: Int)
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        try {
            val ready = CountDownLatch(1)
            val selected = AtomicInteger(0)
            val sample = AtomicBoolean(false)
            val sampleTarget = AtomicInteger(1)
            val positions = AtomicReferenceArray<Rect>(8)
            val rowBounds = AtomicReference<Rect>()
            val frames = ConcurrentLinkedQueue<Frame>()
            val moving = AtomicBoolean(false)
            val rowDebug = AtomicReference<androidx.compose.foundation.lazy.LazyListState>()
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            runOnMainSync {
                activity.setContent {
                    PlasmaTheme {
                        
                        val first = remember { FocusRequester() }
                        val parent = rememberLazyListState()
                        val row = rememberLazyListState()
                        SideEffect { rowDebug.set(row) }
                        LaunchedEffect(row) { snapshotFlow { row.isScrollInProgress }.collect { moving.set(it) } }
                        Column(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                            Spacer(Modifier.height(PlasmaSize.HeroHeight))
                            FocusManagedViewport {
                                LazyColumn(state = parent, modifier = Modifier.weight(1f)) {
                                    item {
                                        Spacer(Modifier.height(PlasmaSpace.x6))
                                        MediaRow(row, Modifier.onGloballyPositioned { rowBounds.set(it.boundsInRoot()) }) {
                                            items(8, key = { it }) { index ->
                                                MediaArtworkCard("Карточка ${index + 1}", null, null, null, null, {},
                                                    Modifier.onGloballyPositioned { positions.set(index, it.boundsInRoot()) }
                                                        .then(if (index == 0) Modifier.focusRequester(first) else Modifier)
                                                        .onFocusChanged { if (it.isFocused) { selected.set(index) } })
                                            }
                                        }
                                    }
                                    item { Spacer(Modifier.height(PlasmaSize.HeroHeight)) }
                                }
                            }
                        }
                        LaunchedEffect(Unit) {
                            withFrameNanos { }; first.requestFocus(); ready.countDown()
                            while (true) withFrameNanos {
                                if (sample.get()) {
                                    val card = positions.get(sampleTarget.get())
                                    val bounds = rowBounds.get()
                                    if (card != null && bounds != null) frames.add(Frame(card.left, bounds.top, bounds.height, card.top, card.width,
                                        parent.firstVisibleItemIndex, parent.firstVisibleItemScrollOffset))
                                }
                            }
                        }
                    }
                }
            }
            check(ready.await(5, TimeUnit.SECONDS)) { "Initial focus missing" }
            Thread.sleep(2_000) // Let the preceding poster expand before the navigation under test.
            sample.set(true)
            sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            Thread.sleep(900)
            sample.set(false)
            check(selected.get() == 1) { "D-pad did not reach next card" }
            val observed = frames.toList()
            check(observed.size >= 4) { "Not enough rendered frames" }
            check(observed.map { it.parentIndex to it.parentOffset }.distinct().size == 1) { "Horizontal focus scrolled vertical parent" }
            check(observed.maxOf { it.top } - observed.minOf { it.top } <= 1f) { "Row moved vertically" }
            check(observed.maxOf { it.height } - observed.minOf { it.height } <= 1f) { "Row height changed" }
            val xs = observed.map { it.x }.distinct()
            check(xs.size >= 4) { "Scroll jumped straight to target" }
            val distance = xs.max() - xs.min()
            check(observed.zipWithNext().maxOf { (a, b) -> kotlin.math.abs(a.x - b.x) } < distance * .8f) { "Single-frame scroll jump" }
            check(observed.zipWithNext().none { (a, b) -> b.x - a.x > 1f }) {
                "Forward scroll reverses: ${observed.map { it.x }}"
            }
            check(observed.maxOf { it.cardTop } - observed.minOf { it.cardTop } <= 1f) { "Card top moved vertically" }
            checkFade(rowBounds.get())
            // Retarget a running animation through real remote events.
            repeat(4) { sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT); Thread.sleep(100) }
            Thread.sleep(900)
            check(selected.get() == 5) { "Rapid navigation lost focus: expected 5, got ${selected.get()}" }
            check(!moving.get()) { "Scroll never settled" }
            repeat(2) { sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT); Thread.sleep(100) }
            Thread.sleep(700)
            check(selected.get() == 7) { "Could not reach last card" }
            val endWait = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (moving.get() && System.nanoTime() < endWait) Thread.sleep(20)
            waitForIdleSync()
            val density = targetContext.resources.displayMetrics.density
            val expectedEnd = rowBounds.get().right - PlasmaSpace.SafeEnd.value * density
            val narrowLast = checkNotNull(positions.get(7))
            check(kotlin.math.abs(narrowLast.right - expectedEnd) <= 2f) {
                "Row stops before trailing edge: $narrowLast, expected $expectedEnd, moving=${moving.get()}, canForward=${rowDebug.get().canScrollForward}, last=${rowDebug.get().layoutInfo.visibleItemsInfo.lastOrNull()?.let { Triple(it.index,it.offset,it.size) }}, viewport=${rowDebug.get().layoutInfo.viewportEndOffset}"
            }
            // Every rendered frame of the expansion, not only the settled result: the row must
            // move together with the growing width instead of catching up after it.
            sampleTarget.set(7); frames.clear(); sample.set(true)
            Thread.sleep(2_000)
            sample.set(false); waitForIdleSync()
            val growth = frames.toList()
            check(growth.maxOf { it.width } > narrowLast.width * 2) { "Expansion not sampled" }
            growth.firstOrNull { it.x + it.width > expectedEnd + 2f }?.let { f ->
                error("Expanding last card crossed trailing edge: right=${f.x + f.width}, limit=$expectedEnd, frames=${growth.map { (it.x + it.width).roundToInt() }.distinct()}")
            }
            val expandedLast = checkNotNull(positions.get(7))
            check(expandedLast.width > narrowLast.width * 2) { "Last card did not expand: narrow=$narrowLast expanded=$expandedLast moving=${moving.get()} focused=${selected.get()} canForward=${rowDebug.get().canScrollForward}" }
            check(expandedLast.right <= expectedEnd + 2f) { "Expanded last card clipped: ${expandedLast.right}" }
            sampleTarget.set(7); frames.clear(); sample.set(true)
            Thread.sleep(900)
            sample.set(false); waitForIdleSync()
            val held = frames.toList()
            check(held.maxOf { it.width } - held.minOf { it.width } <= 1f) { "Expanded card oscillates during relocation" }
            sampleTarget.set(6); frames.clear(); sample.set(true)
            sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            Thread.sleep(900)
            sample.set(false); waitForIdleSync()
            val reverse = frames.toList()
            check(selected.get() == 6) { "Left navigation lost focus" }
            check(reverse.zipWithNext().none { (a, b) -> a.x - b.x > 1f }) {
                "Collapse/left navigation reverses: ${reverse.map { it.x }}"
            }
            check(reverse.maxOf { it.top } - reverse.minOf { it.top } <= 1f) { "Collapse moves row vertically" }
            finish(Activity.RESULT_OK, Bundle().apply {
                putString("result", "PASS: monotonic forward/return, stable vertical geometry, last-card alignment, in-bounds expansion on every frame, expansion latch, fade, rapid retarget")
            })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("result", "FAIL: ${e.message}") })
        }
    }

    private fun checkFade(row: Rect) {
        val density = targetContext.resources.displayMetrics.density
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        try {
            val y = (row.top + (PlasmaSpace.x3.value + PlasmaSize.PosterHeight.value / 4) * density).roundToInt()
            val hidden = bitmap.getPixel((PlasmaSpace.RailCollapsed.value / 2 * density).roundToInt(), y)
            val middle = bitmap.getPixel(((PlasmaSpace.RowFadeStart.value + PlasmaSpace.RowFadeEnd.value) / 2 * density).roundToInt(), y)
            val visible = bitmap.getPixel(((PlasmaSpace.ContentStart.value + PlasmaSpace.x5.value) * density).roundToInt(), y)
            check(hidden == PlasmaColors.Bg.toArgb()) { "Poster visible under rail" }
            check(middle != hidden && middle != visible) { "Fade is a hard clip rather than gradual alpha" }
            check(visible == PlasmaColors.Surface2.toArgb()) { "Content after fade is not opaque" }
        } finally { bitmap.recycle() }
    }
}
