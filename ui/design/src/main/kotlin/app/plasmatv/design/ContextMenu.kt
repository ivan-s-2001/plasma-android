package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.tv.material3.*

/** One line of a [contextMenu] (8.15): 40 dp, icon + label; [danger] actions are `danger`. */
data class ContextMenuItem(
    val label: String,
    val icon: PlasmaIcon,
    val danger: Boolean = false,
    /** The action removes the card from the list it is in: focus moves to a neighbour first. */
    val removesCard: Boolean = false,
    val onClick: () -> Unit,
)

/** [anchor]: bounds of the card in the root, followed while the menu is open (a row card collapses from 16:9 when focus leaves it). */
internal class OpenMenu(val title: String, val items: List<ContextMenuItem>, val anchor: State<Rect>, val card: FocusRequester)

/** Owner of the open context menu and of the long-press key guard; see [ContextMenuHost]. */
@Stable
class ContextMenuState internal constructor(internal val shell: FocusShell?) {
    internal val swallow = KeySwallow()
    internal var open by mutableStateOf<OpenMenu?>(null)
    val isOpen: Boolean get() = open != null
}

val LocalContextMenu = staticCompositionLocalOf<ContextMenuState?> { null }

private fun androidx.compose.ui.input.key.KeyEvent.isOk(): Boolean {
    val code = nativeKeyEvent.keyCode
    return code == android.view.KeyEvent.KEYCODE_DPAD_CENTER || code == android.view.KeyEvent.KEYCODE_ENTER ||
        code == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
}

/**
 * Long OK on an element (the first key repeat, as tv-material does). [onLongPress] returns false
 * when it has nothing to do: the press then stays an ordinary click. When it acts, the rest of the
 * press (repeats and the KeyUp) is swallowed here and by [ContextMenuHost], so no element — neither
 * this one nor the one that receives focus — gets a click from it. Short OK is untouched.
 */
fun Modifier.longPressOk(onLongPress: (keyCode: Int) -> Boolean): Modifier = composed {
    val host = LocalContextMenu.current
    val action by rememberUpdatedState(onLongPress)
    // [0]: KeyDown of this press was seen here; [1]: the long press already acted.
    val press = remember { BooleanArray(2) }
    onPreviewKeyEvent { event ->
        if (!event.isOk()) return@onPreviewKeyEvent false
        val native = event.nativeKeyEvent
        val down = event.type == KeyEventType.KeyDown
        when {
            down && native.repeatCount == 0 -> { press[0] = true; press[1] = false; false }
            down && press[1] -> true
            down && press[0] && action(native.keyCode) -> { press[1] = true; host?.swallow?.arm(native.keyCode); true }
            !down && press[1] -> { press[0] = false; press[1] = false; true }
            !down -> { press[0] = false; false }
            else -> false
        }
    }.onFocusChanged { if (!it.hasFocus) press[0] = false }
}

/**
 * Context menu of a card (8.15): long OK opens [items] next to the card under [title]. One way to
 * attach it everywhere; an empty list keeps the long press an ordinary click (nothing to show).
 * Needs a [ContextMenuHost] above; without one the modifier does nothing.
 */
fun Modifier.contextMenu(title: String, items: () -> List<ContextMenuItem>): Modifier = composed {
    val host = LocalContextMenu.current ?: return@composed this
    val card = remember { FocusRequester() }
    // Plain field while closed (cards move on every scroll frame); observable only while this card's menu is open.
    val latest = remember { arrayOf(Rect.Zero) }
    val anchor = remember { mutableStateOf(Rect.Zero) }
    val currentTitle by rememberUpdatedState(title)
    val currentItems by rememberUpdatedState(items)
    this.onGloballyPositioned {
            latest[0] = it.boundsInRoot()
            if (host.open?.card === card) anchor.value = latest[0]
        }
        .longPressOk {
            val list = currentItems()
            if (list.isEmpty()) false
            else { anchor.value = latest[0]; host.open = OpenMenu(currentTitle, list, anchor, card); true }
        }
        .focusRequester(card)
}

/**
 * Hosts context menus for everything inside [content] (the whole shell, menu rail included).
 * Finishes long presses above all elements (see [KeySwallow]) and draws the open menu on top: a
 * modal layer (`ModalLayer`), arrows stay inside, Back closes it and focus returns to the card.
 */
@Composable
fun ContextMenuHost(shell: FocusShell?, content: @Composable () -> Unit) {
    val state = remember(shell) { ContextMenuState(shell) }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        state.swallow.filter(event.type == KeyEventType.KeyDown, native.keyCode, native.repeatCount)
    }) {
        CompositionLocalProvider(LocalContextMenu provides state, content = content)
        state.open?.let { menu -> CompositionLocalProvider(LocalFocusShell provides shell) { MenuLayer(state, menu) } }
    }
}

@Composable
private fun MenuLayer(state: ContextMenuState, menu: OpenMenu) {
    val focus = LocalFocusManager.current
    val first = remember(menu) { FocusRequester() }
    fun close(item: ContextMenuItem?) {
        // Focus goes back to the card while the menu is still there, so it is never "lost" in between.
        val restored = runCatching { menu.card.requestFocus() }.getOrDefault(false)
        if (restored && item?.removesCard == true) state.shell.moveToNeighbour(focus)
        state.open = null
        item?.onClick?.invoke()
    }
    Box(Modifier.fillMaxSize()) {
        // Static dim in its own layer: focus moves inside the menu do not redraw it (6.1).
        Box(Modifier.fillMaxSize().graphicsLayer().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.MenuDim)))
        ModalLayer({ close(null) }, first, Modifier.fillMaxSize()) {
            MenuPlacement(menu.anchor) {
                Column(Modifier.width(PlasmaSize.ContextMenu)
                    .background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Md))
                    .border(PlasmaSize.MenuBorder, PlasmaColors.Surface3, RoundedCornerShape(PlasmaShape.Md))
                    .padding(PlasmaSpace.x2), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1 / 2)) {
                    Text(menu.title, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = PlasmaSpace.x3, end = PlasmaSpace.x3, top = PlasmaSpace.x1, bottom = PlasmaSpace.x1))
                    menu.items.forEachIndexed { index, item ->
                        key(item.label) {
                            MenuRow(item, if (index == 0) Modifier.focusRequester(first) else Modifier) { close(item) }
                        }
                    }
                }
            }
        }
    }
}

/** Removing the focused card: focus goes to a neighbour (right, left, down, up), never to the rail. */
fun FocusShell?.moveToNeighbour(focus: androidx.compose.ui.focus.FocusManager) {
    val shell = this
    shell?.railSuppressed = true
    try {
        listOf(FocusDirection.Right, FocusDirection.Left, FocusDirection.Down, FocusDirection.Up).firstOrNull { focus.moveFocus(it) }
    } finally { shell?.railSuppressed = false }
}

@Composable
private fun MenuRow(item: ContextMenuItem, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(PlasmaShape.Sm)
    var focused by remember { mutableStateOf(false) }
    androidx.tv.material3.Button(onClick = onClick,
        modifier = modifier.fillMaxWidth().height(PlasmaSize.PanelRow).onFocusChanged { focused = it.isFocused }.plasmaFocus(shape, 1f),
        shape = ButtonDefaults.shape(shape), contentPadding = PaddingValues(horizontal = PlasmaSpace.x3),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = PlasmaColors.Surface1,
            contentColor = if (item.danger) PlasmaColors.Danger else PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        PlasmaIconImage(item.icon, tint = if (item.danger) PlasmaColors.Danger else LocalContentColor.current)
        Spacer(Modifier.width(PlasmaSpace.x2))
        Text(item.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (item.danger && !focused) PlasmaColors.Danger else LocalContentColor.current)
    }
}

/** Puts the menu right of the card, or left when there is no room; vertically at the card's top, kept on screen. */
@Composable
private fun MenuPlacement(anchor: State<Rect>, content: @Composable () -> Unit) {
    Layout(content, Modifier.fillMaxSize()) { measurables, constraints ->
        val menu = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val gap = PlasmaSpace.x3.roundToPx()
        val start = PlasmaSpace.ContentStart.roundToPx()
        val end = constraints.maxWidth - PlasmaSpace.SafeEnd.roundToPx()
        val top = PlasmaSpace.SafeTop.roundToPx()
        val bottom = constraints.maxHeight - PlasmaSpace.SafeTop.roundToPx()
        val position = contextMenuPosition(anchor.value, menu.width, menu.height, gap, start, end, top, bottom)
        layout(constraints.maxWidth, constraints.maxHeight) { menu.place(position) }
    }
}

/** Pure placement (px): right of [anchor] if it fits before [end], else left of it; clamped into the safe area. */
fun contextMenuPosition(anchor: Rect, width: Int, height: Int, gap: Int, start: Int, end: Int, top: Int, bottom: Int): IntOffset {
    val right = anchor.right.toInt() + gap
    val x = if (right + width <= end) right else (anchor.left.toInt() - gap - width).coerceAtLeast(start)
    val y = anchor.top.toInt().coerceAtMost(bottom - height).coerceAtLeast(top)
    return IntOffset(x.coerceAtMost((end - width).coerceAtLeast(start)), y)
}
