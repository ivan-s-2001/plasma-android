package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.tv.material3.*
import kotlinx.coroutines.launch

/**
 * Right floating panel (18-design-system 8.7/8.15, mockups settings-sync-*): 320 dp, 12 dp from the screen
 * edges, `surface1`, `radiusLg`, no shadow. Title `titleL` with an optional subtitle; the body scrolls.
 * Back always closes. An action button is optional and sits at the bottom, never above the content.
 * Initial focus goes to the first focusable item of the body; [focusClose] (dangerous actions) or a body
 * without focusable items puts it on the bottom button. [initialFocus] can restore a specific row.
 */
@Composable
fun OptionSheet(title: String, onDismiss: () -> Unit, subtitle: String? = null, closeLabel: String? = null,
                secure: Boolean = false, focusClose: Boolean = false,
                /** Right of the title, e.g. `Ghost` «Сбросить» of the filter panel (8.15). */
                headerAction: (@Composable () -> Unit)? = null,
                /** `caption` pinned under the body, e.g. «Применяется сразу · найдено …». */
                footer: String? = null,
                width: Dp = PlasmaSize.Sheet,
                bodySpacing: Dp = PlasmaSpace.x3,
                scrollWithArrows: Boolean = false,
                slideIn: Boolean = false,
                initialFocus: FocusRequester? = null,
                /** Buttons pinned under the body, side by side («Подключить» · «Проверить», 8.12). */
                actions: (@Composable RowScope.() -> Unit)? = null,
                /** For a body whose focused item can disappear: sends the focus back to the bottom button. */
                closeFocus: FocusRequester? = null,
                headerGap: Dp = PlasmaSpace.x3,
                /** A `surface3` bottom button where it only leaves the sheet (`settings-sync-server*.html`). */
                secondaryClose: Boolean = false,
                alignment: Alignment = Alignment.CenterEnd,
                compact: Boolean = false,
                content: @Composable ColumnScope.() -> Unit) {
    val body = remember { FocusRequester() }
    val ownClose = remember { FocusRequester() }
    val close = closeFocus ?: ownClose
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val arrowScroll = if (scrollWithArrows) Modifier.onPreviewKeyEvent { event ->
        val direction = when (event.key) {
            Key.DirectionUp -> -1
            Key.DirectionDown -> 1
            else -> 0
        }
        if (direction != 0 && event.type == KeyEventType.KeyDown) {
            scope.launch { scroll.scrollBy(direction * scroll.viewportSize * .2f) }
        }
        direction != 0
    }.focusable() else Modifier.focusGroup()
    OptionSheetFrame(
        title = title,
        onDismiss = onDismiss,
        subtitle = subtitle,
        closeLabel = closeLabel,
        secure = secure,
        headerAction = headerAction,
        footer = footer,
        width = width,
        bodySpacing = bodySpacing,
        slideIn = slideIn,
        actions = actions,
        close = close,
        headerGap = headerGap,
        secondaryClose = secondaryClose,
        alignment = alignment,
        compact = compact,
        bodyContent = {
            Column(
                Modifier.weight(1f, fill = !compact).fillMaxWidth().focusRequester(body).then(arrowScroll)
                    .verticalScroll(scroll).padding(if (compact) PlasmaSpace.Zero else PlasmaSpace.x1),
                verticalArrangement = Arrangement.spacedBy(bodySpacing),
                content = content,
            )
        },
        focusEffect = {
            LaunchedEffect(Unit) {
                withFrameNanos { }
                val entered = !focusClose && (
                    initialFocus?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true ||
                        body.requestFocus()
                    )
                if (!entered && closeLabel != null) close.requestFocus()
            }
        },
    )
}

/**
 * Lazy-list variant of [OptionSheet] for long lists (e.g. open-source licenses): composes only the
 * visible items, defers initial row focus until [focusReady] is `true`, and can scroll to
 * [initialScrollIndex] before requesting [initialFocus] when returning to an off-screen item.
 */
@Composable
fun LazyOptionSheet(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    closeLabel: String? = null,
    secure: Boolean = false,
    focusClose: Boolean = false,
    headerAction: (@Composable () -> Unit)? = null,
    footer: String? = null,
    width: Dp = PlasmaSize.Sheet,
    bodySpacing: Dp = PlasmaSpace.x3,
    slideIn: Boolean = false,
    listState: LazyListState = rememberLazyListState(),
    initialFocus: FocusRequester? = null,
    focusReady: Boolean = true,
    focusKey: Any? = Unit,
    initialScrollIndex: Int? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    closeFocus: FocusRequester? = null,
    headerGap: Dp = PlasmaSpace.x3,
    secondaryClose: Boolean = false,
    alignment: Alignment = Alignment.CenterEnd,
    content: LazyListScope.() -> Unit,
) {
    val body = remember { FocusRequester() }
    val ownClose = remember { FocusRequester() }
    val close = closeFocus ?: ownClose
    OptionSheetFrame(
        title = title,
        onDismiss = onDismiss,
        subtitle = subtitle,
        closeLabel = closeLabel,
        secure = secure,
        headerAction = headerAction,
        footer = footer,
        width = width,
        bodySpacing = bodySpacing,
        slideIn = slideIn,
        actions = actions,
        close = close,
        headerGap = headerGap,
        secondaryClose = secondaryClose,
        alignment = alignment,
        bodyContent = {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().focusRequester(body).focusGroup(),
                contentPadding = PaddingValues(PlasmaSpace.x1),
                verticalArrangement = Arrangement.spacedBy(bodySpacing),
                content = content,
            )
        },
        focusEffect = {
            LaunchedEffect(focusReady, focusKey) {
                withFrameNanos { }
                if (!focusReady) {
                    if (closeLabel != null) close.requestFocus()
                    return@LaunchedEffect
                }
                if (!focusClose && initialScrollIndex != null && initialScrollIndex >= 0 &&
                    listState.layoutInfo.visibleItemsInfo.none { it.index == initialScrollIndex }
                ) {
                    listState.scrollToItem(initialScrollIndex)
                    withFrameNanos { }
                }
                val entered = !focusClose && (
                    initialFocus?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true ||
                        body.requestFocus()
                    )
                if (!entered && closeLabel != null) close.requestFocus()
            }
        },
    )
}

@Composable
private fun OptionSheetFrame(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String?,
    closeLabel: String?,
    secure: Boolean,
    headerAction: (@Composable () -> Unit)?,
    footer: String?,
    width: Dp,
    bodySpacing: Dp,
    slideIn: Boolean,
    actions: (@Composable RowScope.() -> Unit)?,
    close: FocusRequester,
    headerGap: Dp,
    secondaryClose: Boolean,
    alignment: Alignment = Alignment.CenterEnd,
    compact: Boolean = false,
    bodyContent: @Composable ColumnScope.() -> Unit,
    focusEffect: @Composable () -> Unit,
) {
    RegisterModal()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)) {
        val slide = slideIn && !LocalReducedMotion.current
        val offset = remember { Animatable(if (slide) 1f else 0f) }
        LaunchedEffect(slide) {
            if (slide) offset.animateTo(0f, tween(PlasmaMotion.Medium, easing = PlasmaMotion.Easing))
        }
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        if (compact) SideEffect {
            window?.setWindowAnimations(0)
            window?.setDimAmount(0f)
        }
        val scrim = if (compact) Modifier.background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.DialogDim)) else Modifier
        val shape = RoundedCornerShape(PlasmaShape.Lg)
        val inset = if (compact) PlasmaSpace.Zero else PlasmaSpace.x1
        Box(Modifier.fillMaxSize().then(scrim).padding(PlasmaSpace.x3), contentAlignment = alignment) {
            Column(Modifier.width(width).then(if (compact) Modifier else Modifier.fillMaxHeight())
                .then(if (slide) Modifier.graphicsLayer {
                    translationX = (size.width + PlasmaSpace.x3.toPx()) * offset.value
                    alpha = 1f - offset.value
                } else Modifier)
                .background(PlasmaColors.Surface1, shape)
                .then(if (compact) Modifier.border(PlasmaSize.FocusWidth / 2, PlasmaColors.Surface3, shape) else Modifier)
                .padding(horizontal = if (compact) PlasmaSpace.x5 else PlasmaSpace.x4,
                    vertical = if (compact) PlasmaSpace.x5 else PlasmaSpace.x6)) {
                // Title and body share the inner 4 dp inset that keeps the focus ring of the first row unclipped.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(horizontal = inset))
                    headerAction?.invoke()
                }
                subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary,
                        modifier = Modifier.padding(start = PlasmaSpace.x1, end = PlasmaSpace.x1, top = PlasmaSpace.x1))
                }
                Spacer(Modifier.height(headerGap))
                // The rows of a panel keep their own height whatever page opened it (a settings page sets 52 dp for its rows).
                CompositionLocalProvider(LocalSettingRowHeight provides PlasmaSize.SettingRow) {
                    bodyContent()
                }
                footer?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary,
                        modifier = Modifier.padding(start = PlasmaSpace.x1, end = PlasmaSpace.x1, top = PlasmaSpace.x3))
                }
                actions?.let {
                    Row(Modifier.fillMaxWidth().focusGroup().padding(start = inset, top = bodySpacing),
                        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), content = it)
                }
                closeLabel?.let { label ->
                    Box(Modifier.fillMaxWidth().padding(top = PlasmaSpace.x4), contentAlignment = Alignment.Center) {
                        if (secondaryClose) OutlinedButton(onClick = onDismiss, modifier = Modifier.focusRequester(close)) { Text(label) }
                        else Button(onClick = onDismiss, modifier = Modifier.focusRequester(close)) { Text(label) }
                    }
                }
            }
        }
        focusEffect()
    }
}
