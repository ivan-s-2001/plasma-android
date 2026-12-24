package app.plasmatv.tv.ui.home

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import app.plasmatv.core.model.media.*
import app.plasmatv.design.*
import app.plasmatv.tv.ui.CONTINUE_SECTION_ID
import app.plasmatv.tv.ui.FOR_YOU_SECTION_ID
import app.plasmatv.tv.ui.HomeRow
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.PlasmaTheme
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class HomeFocusProbe : Instrumentation() {
    private lateinit var scenario: String
    private val rows = mutableStateOf(emptyList<HomeRow>())
    private val catchingUp = mutableStateOf(false)
    private val recommendationsReady = mutableStateOf(false)
    private var focusedRow: String? = null
    private var placeholderFocused = false
    private val focus = AtomicReference<String?>()
    private val positions = ConcurrentHashMap<String, Rect>()
    private val dispatches = ConcurrentLinkedQueue<String>()
    private val focusHistory = ConcurrentLinkedQueue<String>()
    private val hold = HomeRowHold(
        shown = { id -> rows.value.firstOrNull { it.section.id == id } },
        publish = { id, row -> rows.value = rows.value.mapNotNull { if (it.section.id == id) row else it } },
        focused = { focusedRow },
        place = { id -> rows.value.indexOfFirst { it.section.id == id } },
    )

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        scenario = checkNotNull(arguments?.getString("scenario"))
        start()
    }

    override fun onStart() {
        try {
            uiAutomation.serviceInfo
            val recommendations = row(FOR_YOU_SECTION_ID, 100)
            val first = row(CONTINUE_SECTION_ID, 200)
            val middle = row("middle", 300)
            val last = row("last", 400)
            val activity = startActivitySync(Intent(targetContext, ComponentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            await("activity window focus") {
                var hasFocus = false
                runOnMainSync { hasFocus = activity.hasWindowFocus() }
                Unit.takeIf { hasFocus }
            }
            runOnMainSync {
                rows.value = when (scenario) {
                    "sync", "down", "plate-down" -> listOf(first, recommendations, middle, last)
                    "up" -> listOf(first.copy(state = LoadState.Loading, waiting = true), middle, last)
                    "plate-up" -> listOf(first.copy(state = LoadState.Loading, waiting = true), recommendations.copy(state = LoadState.Loading, waiting = true), middle, last)
                    else -> error("Unknown scenario")
                }
                catchingUp.value = scenario == "sync" || scenario.startsWith("plate-")
                activity.setContent {
                    PlasmaTheme {
                        CompositionLocalProvider(LocalUiLanguage provides "ru") {
                            Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                                ContentZone(rememberFocusShell()) {
                                    HomeContent(rows.value, catchingUp.value, {}, {}, {}, {},
                                        approach = {
                                            focusedRow = it
                                            hold.approach(it)
                                        },
                                        reload = {}, loadMore = {}, retryMore = {},
                                        onRecommendationPlaceholderFocus = { placeholderFocused = it },
                                        recommendationsReady = recommendationsReady.value,
                                        cardModifier = { observeFocus(label(it.value.toInt())) },
                                        placeholderModifier = observeFocus(PLATE))
                                }
                            }
                        }
                    }
                }
            }
            awaitFocus(label(if (scenario.endsWith("up")) 300 else 200))
            when (scenario) {
                "sync" -> verifySync()
                "down" -> verifyDown()
                "up" -> verifyUp()
                "plate-down" -> verifyPlate(KeyEvent.KEYCODE_DPAD_DOWN, first, recommendations, middle, last)
                "plate-up" -> verifyPlate(KeyEvent.KEYCODE_DPAD_UP, first, recommendations, middle, last)
            }
            finish(Activity.RESULT_OK, Bundle().apply { putString("result", "PASS: $scenario") })
        } catch (failure: Throwable) {
            runCatching { shot("$scenario-failure") }
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("result", "FAIL: ${failure.message}") })
        }
    }

    private fun verifySync() {
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        awaitFocus(PLATE)
        awaitShelfTop(PLATE)
        val plate = awaitFocus(PLATE)
        shot("sync-placeholder")
        focusHistory.clear()
        runOnMainSync { catchingUp.value = false }
        awaitLayout()
        awaitFocus(PLATE)
        runOnMainSync {
            hold.submit(FOR_YOU_SECTION_ID, row(FOR_YOU_SECTION_ID, 500), replacingPlaceholder = placeholderFocused)
            recommendationsReady.value = true
        }
        val card = awaitFocus(label(500))
        check(focusHistory.toList() == listOf(label(500))) { "Focus left the recommendation shelf: $focusHistory" }
        check(kotlin.math.abs(plate.top - card.top) <= 4 * targetContext.resources.displayMetrics.density) {
            "Recommendation shelf moved: $plate -> $card"
        }
        shot("sync-ready")
        awaitExpanded(label(500))
        shot("sync-long-title")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        awaitFocus(label(300))
        awaitShelfTop(label(300))
        shot("sync-down")
        runOnMainSync {
            hold.submit(FOR_YOU_SECTION_ID, row(FOR_YOU_SECTION_ID, 600))
        }
        awaitLayout()
        awaitFocus(label(300))
        key(KeyEvent.KEYCODE_DPAD_UP)
        awaitShelfTop(label(600))
        shot("sync-return")
    }

    private fun verifyDown() {
        expandLast(200, "down-expanded")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        shotAfterFocusChange(203, "down-first")
        awaitFocus(label(100))
        awaitShelfTop(label(100))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        awaitFocus(label(101))
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        awaitShelfTop(label(300))
        shot("down-catalog")
        key(KeyEvent.KEYCODE_DPAD_UP)
        awaitShelfTop(label(101))
        shot("down-remembered")
    }

    private fun verifyUp() {
        // The empty shelf above is skipped while the first focus lands on the catalog.
        // After the shelf becomes focusable, Up enters it without a remembered card.
        expandLast(300, "up-expanded")
        runOnMainSync { rows.value = listOf(row(CONTINUE_SECTION_ID, 200), row("middle", 300), row("last", 400)) }
        awaitLayout()
        key(KeyEvent.KEYCODE_DPAD_UP)
        shotAfterFocusChange(303, "up-first")
        awaitFocus(label(200))
    }

    private fun verifyPlate(direction: Int, first: HomeRow, recommendations: HomeRow, middle: HomeRow, last: HomeRow) {
        val down = direction == KeyEvent.KEYCODE_DPAD_DOWN
        val reverse = if (down) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
        key(direction)
        awaitFocus(PLATE)
        if (!down) runOnMainSync { rows.value = listOf(first, recommendations, middle, last) }
        awaitShelfTop(PLATE)
        shot("$scenario-placeholder")
        val base = if (down) 300 else 200
        key(direction)
        val next = await("focus leaves placeholder") { focus.get()?.takeUnless { it == PLATE } }
        awaitShelfTop(next)
        shot("$scenario-first")
        awaitFocus(label(base))
        awaitShelfTop(label(base))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        awaitFocus(label(base + 1))
        key(reverse)
        awaitFocus(PLATE)
        key(direction)
        awaitShelfTop(label(base + 1))
        shot("$scenario-remembered")
    }

    private fun expandLast(base: Int, image: String) {
        repeat(3) { index ->
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            awaitFocus(label(base + index + 1))
        }
        awaitExpanded(label(base + 3))
        shot(image)
    }

    private fun awaitExpanded(label: String) {
        val minWidth = PlasmaSize.ExpandedPoster.value * targetContext.resources.displayMetrics.density
        await("expanded $label") { positions[label]?.takeIf { focus.get() == label && it.width >= minWidth - 2 } }
    }

    private fun shotAfterFocusChange(oldId: Int, image: String) {
        val next = await("focus leaves ${label(oldId)}") { focus.get()?.takeUnless { it == label(oldId) } }
        awaitShelfTop(next)
        shot(image)
    }

    private fun key(code: Int) {
        awaitLayout()
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            check(uiAutomation.injectInputEvent(
                KeyEvent(now, SystemClock.uptimeMillis(), action, code, 0, 0,
                    KeyEvent.KEYCODE_UNKNOWN, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_DPAD), true,
            )) { "D-pad injection failed for $code/$action" }
        }
    }

    private fun observeFocus(label: String) = Modifier
        .onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown) dispatches.add("$label/${it.key}")
            false
        }
        .onGloballyPositioned { positions[label] = it.boundsInRoot() }
        .onFocusChanged {
            if (it.isFocused) {
                if (focus.getAndSet(label) != label) focusHistory.add(label)
            } else {
                focus.updateAndGet { current -> current.takeUnless { it == label } }
            }
        }

    private fun awaitFocus(label: String): Rect =
        await("focus on $label") { positions[label]?.takeIf { focus.get() == label } }

    private fun awaitShelfTop(label: String) {
        val density = targetContext.resources.displayMetrics.density
        val minTop = PlasmaSize.HeroHeight.value * density
        var lastTop = Float.NaN
        var stableSince = 0L
        await("visible shelf for $label") {
            val top = positions[label]?.top
            if (top != lastTop) {
                lastTop = top ?: Float.NaN
                stableSince = SystemClock.uptimeMillis()
            }
            positions[label]?.takeIf { focus.get() == label && it.top >= minTop &&
                it.height >= PlasmaSize.PosterHeight.value * density - 2 &&
                SystemClock.uptimeMillis() - stableSince >= 120 }
        }
    }

    private fun awaitLayout() {
        val rendered = CountDownLatch(1)
        runOnMainSync {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { rendered.countDown() }
            }
        }
        check(rendered.await(3, TimeUnit.SECONDS)) { "Updated fixture was not laid out" }
    }

    private fun <T : Any> await(description: String, sample: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            sample()?.let { return it }
            SystemClock.sleep(40)
        }
        val actual = focus.get()
        error("Waiting for $description, focus: $actual, ${actual?.let(positions::get)}, events: $dispatches")
    }

    private fun shot(name: String) {
        awaitLayout()
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        val small = Bitmap.createScaledBitmap(bitmap, 960, 540, true)
        File(targetContext.cacheDir, "$name.png").outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (small !== bitmap) small.recycle()
        bitmap.recycle()
    }

    private fun row(section: String, base: Int) = HomeRow(CatalogSection(section, section, null),
        LoadState.Content(List(4) { index ->
            val id = base + index
            MediaSummary(MediaId.tmdb(MediaType.MOVIE, id.toLong()), label(id), null, null, null,
                emptyList(), null, Artwork(null, null))
        }))

    private fun label(id: Int) = when (id) {
        500 -> "Первому игроку приготовиться"
        else -> "Карточка $id"
    }
}

private const val PLATE = "sync placeholder"
