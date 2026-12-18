package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import app.plasmatv.design.*
import app.plasmatv.tv.MainActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.roundToInt

/** Offline regression: painted focus frame must fit before the next poster, not cover it. */
class PosterGeometryProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        try {
            val positions = AtomicReferenceArray<Rect>(3)
            val ready = CountDownLatch(1)
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            runOnMainSync {
                activity.setContent {
                    PlasmaTheme {
                        val first = remember { FocusRequester() }
                        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                            Row(Modifier.padding(start = PlasmaSpace.ContentStart, top = PlasmaSpace.x16),
                                horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                                repeat(3) { index ->
                                    MediaArtworkCard("Карточка ${index + 1}", null, null, null, null, {},
                                        Modifier.onGloballyPositioned { positions.set(index, it.boundsInRoot()) }
                                            .then(if (index == 0) Modifier.focusRequester(first) else Modifier))
                                }
                            }
                        }
                        LaunchedEffect(Unit) { withFrameNanos { }; first.requestFocus(); ready.countDown() }
                    }
                }
            }
            check(ready.await(5, TimeUnit.SECONDS)) { "No initial focus" }
            // This is the instrumentation thread; UI drawing and animation remain unblocked.
            Thread.sleep(350)
            waitForIdleSync()
            val narrow = checkFrame(positions)
            check(narrow.first.width < narrow.second.width * 1.3f) { "Poster expanded before dwell" }
            Thread.sleep(PlasmaMotion.PosterDwell + PlasmaMotion.Medium)
            waitForIdleSync()
            val expanded = checkFrame(positions)
            check(expanded.first.left == narrow.first.left) { "Left edge moved" }
            check(expanded.first.width > narrow.first.width * 2) { "Poster did not expand" }
            check(expanded.second.left > narrow.second.left) { "Neighbour did not move" }
            finish(Activity.RESULT_OK, Bundle().apply {
                putString("result", "PASS: narrow and expanded frames fit their measured widths; neighbour stays clear")
            })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("result", "FAIL: ${e.message}") })
        }
    }

    private fun checkFrame(positions: AtomicReferenceArray<Rect>): Pair<Rect, Rect> {
        val first = checkNotNull(positions.get(0))
        val next = checkNotNull(positions.get(1))
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        try {
            val y = (first.top + first.height / 4).roundToInt()
            val white = (0 until bitmap.width).filter { x ->
                val pixel = bitmap.getPixel(x, y)
                android.graphics.Color.red(pixel) > 250 && android.graphics.Color.green(pixel) > 250 && android.graphics.Color.blue(pixel) > 250
            }
            check(white.isNotEmpty()) { "Focus frame missing" }
            val paintedRight = white.last()
            check(paintedRight < first.right + 1) { "Focus paints beyond measured width: $paintedRight >= ${first.right}" }
            check(next.left > first.right) { "Measured cards overlap" }
            check(next.left - paintedRight >= (PlasmaSpace.x3.value * targetContext.resources.displayMetrics.density).roundToInt()) { "Focus covers neighbouring poster" }
            return first to next
        } finally { bitmap.recycle() }
    }
}
