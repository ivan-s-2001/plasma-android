@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.plasmatv.design

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/*
 * Navigation model (docs/25-navigation.md). Focus lives in a tree of areas with declared
 * boundaries; screens do not move focus by hand except to set their initial target.
 *
 *  Shell  ─ Rail      : entered only when Left finds nothing more inside the content; Right
 *         │             returns to the remembered content item; nothing else enters or leaves it.
 *         └ Content   : never loses focus to "nothing" (anchor), never leaks into the rail.
 *  Row / block       : re-entering restores the remembered item; rows stop Right at the end.
 *                      Left follows the layout: to the area on the left, or to the menu when
 *                      the area is the leftmost one.
 *  Page              : vertical sections; the page (not the focused item) owns vertical scroll;
 *                      the first section shows the top of the page (hero).
 *  Modal layer       : focus cannot leave in any direction; Back closes it.
 */

/** Routes focus between the menu and the content of the current screen. */
@Stable
class FocusShell internal constructor(private val scope: kotlinx.coroutines.CoroutineScope) {
    internal val rail = FocusRequester()
    internal val content = FocusRequester()
    internal val anchor = FocusRequester()
    /** Area (row/block) the menu was entered from; it restores its own item on return. */
    private var returnTo: FocusRequester? = null
    /** Area the current Left arrow leaves; becomes [returnTo] if the arrow also leaves the content. */
    internal var leftFrom: FocusRequester? = null
    /**
     * The anchor is focusable only while it holds focus for the content. Otherwise arrows could
     * reach it: Up from the top row would move focus to an invisible point.
     */
    internal var anchorHeld = false
    private var pending = false
    /** The rail accepts focus only right after an explicit request to enter it. */
    internal var railAllowed by mutableStateOf(false)
    internal var railFocused by mutableStateOf(false)
    internal var railPresent = false
    /** Item of the current section: the menu always opens on it. */
    internal var railCurrent: FocusRequester? = null
    /** Open modal layers (panels, dialogs): focus held by them is not "lost". */
    internal var modals by mutableIntStateOf(0)
    /** Start of a root screen for Back: "go to the beginning first, then to the menu". */
    internal var start: RootStart? = null
    /** Programmatic focus moves (neighbour of a removed card) must not open the menu. */
    internal var railSuppressed = false

    /**
     * The menu holds focus or is about to receive it (an arrow into it has started). A screen that
     * focuses its first row after a late answer must not take the focus back while the user is in
     * the menu: focus is taken only while the content still holds it.
     */
    val menuFocused: Boolean get() = railFocused || railAllowed

    /** Moves focus into the menu (Left from the leftmost content item, Back on a root screen). */
    fun openRail(): Boolean {
        if (!railPresent) return false
        // requestFocus does not run group onExit, so the area's restorer would not remember the item.
        returnTo?.saveFocusedChild()
        railAllowed = true
        return (railCurrent?.requestFocus() == true || rail.requestFocus()).also { if (!it) railAllowed = false }
    }

    /** Back to the remembered content item. */
    fun openContent(): Boolean {
        val area = returnTo
        returnTo = null
        return area?.let { it.restoreFocusedChild() || it.requestFocus() } == true || content.requestFocus()
    }

    /**
     * From inside onExit: the arrow is cancelled there, and the menu is entered right after, as an
     * ordinary request. Redirecting inside the running transition skips the restorers' memory.
     */
    internal fun openRailAfterExit() {
        returnTo = leftFrom
        leftFrom = null
        if (pending) return
        pending = true
        scope.launch { pending = false; openRail() }
    }

    /** Keeps focus in content while a screen has nothing to focus yet (loading, navigation). */
    fun holdContent(): Boolean {
        anchorHeld = true
        return anchor.requestFocus().also { if (!it) anchorHeld = false }
    }
}

val LocalFocusShell = staticCompositionLocalOf<FocusShell?> { null }

class RootStart(val atStart: () -> Boolean, val toStart: () -> Unit)

/**
 * Root screen (Главная, Каталог): Back first returns to [toStart], then opens the menu.
 * Screens without it open the menu at once.
 */
@Composable
fun RegisterRootStart(atStart: () -> Boolean, toStart: () -> Unit) {
    val shell = LocalFocusShell.current ?: return
    val handle = remember(atStart, toStart) { RootStart(atStart, toStart) }
    DisposableEffect(shell, handle) {
        shell.start = handle
        onDispose { if (shell.start === handle) shell.start = null }
    }
}

/** Back on a root section: beginning of the screen → menu. Nested screens handle Back themselves. */
@Composable
fun RootBackHandler(shell: FocusShell, enabled: Boolean) {
    BackHandler(enabled && !shell.railFocused) {
        val start = shell.start
        if (start != null && !start.atStart()) start.toStart() else shell.openRail()
    }
}

@Composable
fun rememberFocusShell(): FocusShell {
    val scope = rememberCoroutineScope()
    return remember(scope) { FocusShell(scope) }
}

/**
 * Content area of the shell. Focus that is lost (a focused item removed while a screen
 * changes or loads) goes to an invisible anchor inside the content, never to the menu; arrows
 * never reach the anchor. Leaving to the left (nothing more on the left inside the content)
 * opens the menu; no other direction leaves the content.
 */
@Composable
fun ContentZone(shell: FocusShell, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    var hasFocus by remember { mutableStateOf(false) }
    // Focus that disappears (focused item removed by navigation or loading) is caught in the next
    // frame, after the removal finished, and only while this zone is still composed.
    LaunchedEffect(shell) {
        snapshotFlow { hasFocus || shell.railFocused || shell.railAllowed || shell.modals > 0 }.collect { held ->
            if (!held) { withFrameNanos { }; if (isActive && !hasFocus && !shell.railFocused && shell.modals == 0) shell.holdContent() }
        }
    }
    CompositionLocalProvider(LocalFocusShell provides shell) {
        Box(modifier.focusRequester(shell.content)
            // Each key press starts a new focus move: forget the area noted by the previous one.
            .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) shell.leftFrom = null; false }
            .focusProperties {
                onExit = {
                    if (requestedFocusDirection.isArrow) {
                        cancelFocusChange()
                        if (requestedFocusDirection == FocusDirection.Left && !shell.railSuppressed) shell.openRailAfterExit()
                    }
                }
            }
            .onFocusChanged { hasFocus = it.hasFocus }
            // Boundary and memory are separate groups: both set onEnter/onExit and would overwrite
            // each other on one node, silently dropping the remembered child.
            .focusGroup()
            .focusGroup()) {
            // Top-left of the content, invisible, never drawn as focused.
            Box(Modifier.padding(start = PlasmaSpace.ContentStart, top = PlasmaSpace.SafeTop).size(PlasmaSpace.x1)
                .focusProperties { canFocus = shell.anchorHeld }
                .focusRequester(shell.anchor)
                .onFocusChanged { if (!it.isFocused) shell.anchorHeld = false }
                .focusable())
            content()
        }
    }
}

/** Menu boundary of the shell (see [FocusShell]); put the menu's own focusRestorer after it. */
fun Modifier.railZone(shell: FocusShell): Modifier = this
    .focusProperties {
        onEnter = { if (!shell.railAllowed) cancelFocusChange() }
        onExit = {
            if (requestedFocusDirection.isArrow) {
                cancelFocusChange()
                if (requestedFocusDirection == FocusDirection.Right) shell.openContent()
            }
        }
    }
    .focusGroup()
    .onFocusChanged { state ->
        shell.railFocused = state.hasFocus
        if (!state.hasFocus) shell.railAllowed = false
    }

/**
 * Horizontal row: Right stops at the end; coming back restores the remembered item. Left from
 * the first item goes where the layout leads: the menu when nothing else is on the left.
 * Up/Down leave to the neighbouring section. Set [restoreOnEnter] to false when another control
 * directs focus to a particular button in this row. Menu return still remembers its origin.
 */
fun Modifier.focusRow(fallback: FocusRequester = FocusRequester.Default, restoreOnEnter: Boolean = true): Modifier =
    focusArea(fallback, stopRight = true, restoreOnEnter = restoreOnEnter)

/**
 * Vertical block (list, grid, column of settings): coming back restores the remembered item,
 * including after a visit to the menu. All directions follow the layout: Left goes to the block
 * on the left (search results → keyboard, settings details → section list) or, from the
 * leftmost block, to the menu.
 */
fun Modifier.focusBlock(fallback: FocusRequester = FocusRequester.Default): Modifier = focusArea(fallback, stopRight = false)

private fun Modifier.focusArea(fallback: FocusRequester, stopRight: Boolean, restoreOnEnter: Boolean = true): Modifier = composed {
    val shell = LocalFocusShell.current
    val self = remember { FocusRequester() }
    focusProperties {
        onExit = {
            when (requestedFocusDirection) {
                // Not decided here: if the arrow also leaves the content, the menu opens and this
                // area restores its item on return; otherwise focus simply moves left.
                FocusDirection.Left -> shell?.let { if (it.leftFrom == null) it.leftFrom = self }
                FocusDirection.Right -> if (stopRight) cancelFocusChange()
                else -> Unit // Up/Down: the page moves to the neighbouring section.
            }
        }
    // Boundary and memory are separate groups (onEnter/onExit of one node would overwrite each other).
    }.focusGroup()
        .then(if (restoreOnEnter) Modifier.focusRestorer(fallback) else Modifier)
        .focusRequester(self).focusGroup()
}

/** Visible-edge relocation for content that owns its own axis (rows inside a managed page). */
@Composable
internal fun rememberVisibleFocusSpec(): BringIntoViewSpec {
    val margin = with(LocalDensity.current) { PlasmaSpace.x3.toPx() }
    return remember(margin) { object : BringIntoViewSpec {
        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
            size > containerSize -> offset
            offset < margin -> offset - margin
            offset + size > containerSize - margin -> offset + size - containerSize + margin
            else -> 0f
        }
    } }
}

/** A plain [LazyRow] with the [focusRow] rules and its own horizontal relocation. */
@Composable
fun FocusRow(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(PlasmaSpace.Zero),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(PlasmaSpace.x3),
    fallback: FocusRequester = FocusRequester.Default,
    content: LazyListScope.() -> Unit,
) {
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberVisibleFocusSpec()) {
        LazyRow(modifier.focusRow(fallback), state = state, contentPadding = contentPadding,
            horizontalArrangement = horizontalArrangement, content = content)
    }
}

/**
 * A vertically scrolled page of sections. Focus entering a section scrolls the page so that the
 * section starts at the top margin; the first section scrolls to 0 so the hero is visible again.
 * Focused items never scroll the page themselves.
 */
@Stable
class FocusPageState(val scroll: ScrollState) {
    internal val tops = mutableMapOf<Int, Int>()
    internal var reduced = false
    internal var topMarginPx = 0
    suspend fun reveal(section: Int) {
        val first = tops.keys.minOrNull() ?: return
        val target = if (section == first) 0 else ((tops[section] ?: return) - topMarginPx).coerceIn(0, scroll.maxValue)
        if (reduced) scroll.scrollTo(target) else scroll.animateScrollTo(target)
    }
}

@Composable
fun rememberFocusPageState(scroll: ScrollState): FocusPageState = remember(scroll) { FocusPageState(scroll) }

/** Wraps the page content: disables item relocation for the page axis (rows keep their own). */
@Composable
fun FocusPage(state: FocusPageState, content: @Composable () -> Unit) {
    state.reduced = LocalReducedMotion.current
    state.topMarginPx = with(LocalDensity.current) { PlasmaSpace.x16.roundToPx() }
    FocusManagedViewport(content)
}

/** One section of a [FocusPage]; must be a direct child of the scrolled column. */
fun Modifier.focusSection(page: FocusPageState, index: Int): Modifier = composed {
    val scope = rememberCoroutineScope()
    onPlaced { page.tops[index] = it.positionInParent().y.toInt() }
        .onFocusChanged { if (it.hasFocus) scope.launch { page.reveal(index) } }
        .focusGroup()
}

/**
 * Modal layer: focus cannot leave it in any direction and Back closes it. The menu is out of
 * reach while it is open. [initial] receives focus when the layer appears.
 */
@Composable
fun ModalLayer(onDismiss: (() -> Unit)?, initial: FocusRequester, modifier: Modifier = Modifier,
               contentAlignment: Alignment = Alignment.TopStart, content: @Composable BoxScope.() -> Unit) {
    if (onDismiss != null) BackHandler(onBack = onDismiss)
    RegisterModal()
    CompositionLocalProvider(LocalFocusShell provides null) {
        Box(modifier.focusProperties { onExit = { if (requestedFocusDirection.isArrow) cancelFocusChange() } }.focusGroup(),
            contentAlignment = contentAlignment, content = content)
    }
    RequestFocusOnShow(initial)
}

/**
 * Only remote arrows are boundary-checked. Explicit requests (Enter direction: initial focus,
 * restoring, redirects made by these rules) pass, so redirects never recurse into a boundary.
 */
internal val FocusDirection.isArrow: Boolean get() = this == FocusDirection.Left || this == FocusDirection.Right ||
    this == FocusDirection.Up || this == FocusDirection.Down || this == FocusDirection.Next || this == FocusDirection.Previous

/** Marks an open modal layer or dialog, so the content does not take focus back from it. */
@Composable
fun RegisterModal() {
    val shell = LocalFocusShell.current ?: return
    DisposableEffect(shell) { shell.modals++; onDispose { shell.modals-- } }
}
