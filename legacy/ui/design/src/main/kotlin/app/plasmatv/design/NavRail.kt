package app.plasmatv.design

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.res.painterResource
import androidx.tv.material3.*

/** Per-profile language used by the shell and feature screens. */
val LocalUiLanguage = staticCompositionLocalOf { "ru-RU" }

/** Overlay: expanding the menu never shifts the screen's content. */
@Composable
fun NavRail(shell: FocusShell, current: String, onHome: () -> Unit, onCatalog: () -> Unit, onSearch: () -> Unit,
            onSettings: () -> Unit, onFavorites: () -> Unit, onHistory: () -> Unit, onBack: (() -> Unit)?,
            profileName: String? = null, onProfile: () -> Unit = {},
            profileAvatar: (@Composable (Boolean) -> Unit)? = null,
            syncPhase: SyncIndicatorPhase = SyncIndicatorPhase.Hidden, syncAnimate: Boolean = true) {
    val english = LocalUiLanguage.current == "en-US"
    fun label(ru: String, en: String) = if (english) en else ru
    var expanded by remember { mutableStateOf(false) }
    val reduced = LocalReducedMotion.current
    val width by animateDpAsState(if (expanded) PlasmaSpace.RailExpanded else PlasmaSpace.RailCollapsed,
        tween(if (reduced) 0 else PlasmaMotion.Medium, easing = PlasmaMotion.Easing), label = "rail")
    val animatedWidth = Modifier.layout { measurable, constraints ->
        val px = constraints.constrainWidth(width.roundToPx())
        val child = measurable.measure(constraints.copy(minWidth = px, maxWidth = px))
        layout(child.width, child.height) { child.placeRelative(0, 0) }
    }
    val currentFocus = remember { FocusRequester() }
    // Back in the menu: another section → Главная; on Главная the system closes the app.
    BackHandler(expanded && onBack != null) { onBack?.invoke() }
    DisposableEffect(shell) {
        shell.railPresent = true; shell.railCurrent = currentFocus
        onDispose { shell.railPresent = false; shell.railCurrent = null }
    }
    Box(Modifier.fillMaxSize()) {
        // Static while the menu is open: cache the full-screen gradient instead of shading every pixel each frame.
        if (expanded) Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.background(Brush.horizontalGradient(
            0f to PlasmaColors.Bg, .21f to PlasmaColors.Bg.copy(alpha = .95f),
            .34f to PlasmaColors.Bg.copy(alpha = .7f), 1f to PlasmaColors.Bg.copy(alpha = .4f))))
    Box(Modifier.fillMaxHeight().width(if (expanded) PlasmaSpace.RailExpanded else PlasmaSpace.RailCollapsed)
        .onFocusChanged { expanded = it.hasFocus }
        .focusRequester(shell.rail).railZone(shell)
        .focusRestorer(currentFocus).focusGroup()
        .onPreviewKeyEvent {
            // Right always returns to the remembered content item, even where nothing lies to the right.
            if (expanded && it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight) { shell.openContent(); true } else false
        }) {
        Box(Modifier.fillMaxHeight().then(animatedWidth).background(Brush.horizontalGradient(listOf(
            PlasmaColors.Bg.copy(alpha = if (expanded) .98f else .85f), PlasmaColors.Bg.copy(alpha = .55f), Color.Transparent))))
        Box(animatedWidth.fillMaxHeight().padding(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.SafeTop)) {
            Row(Modifier.align(Alignment.TopStart).height(PlasmaSize.Brand), verticalAlignment = Alignment.CenterVertically) {
                if (expanded) Image(painterResource(R.drawable.plasma_logo_horizontal), "Plasma", Modifier.height(PlasmaSize.Brand).width(PlasmaSize.StepperLabel))
                else Image(painterResource(R.drawable.ic_plasma_mark), "Plasma", Modifier.padding(start = PlasmaSpace.x2).size(PlasmaSize.Icon))
            }
            // Индикатор синхронизации (ДС 7.8): под логотипом, не фокусируется, не сдвигает пункты — зона зарезервирована.
            SyncIndicator(syncPhase, expanded, syncAnimate,
                Modifier.align(Alignment.TopStart).offset(y = if (expanded) PlasmaSize.Brand + PlasmaSpace.x2 else PlasmaSize.Icon + PlasmaSpace.x2))
            @Composable
            fun item(id: String, label: String, icon: Int, trailingGap: Boolean = true, action: () -> Unit) {
                androidx.tv.material3.Button(onClick = action,
                    modifier = Modifier.height(PlasmaSize.RailItem).width(if (expanded) PlasmaSize.RailItemWidth else PlasmaSize.RailItem)
                        .then(if (id == current) Modifier.focusRequester(currentFocus) else Modifier),
                    contentPadding = PaddingValues(PlasmaSpace.x2), scale = ButtonDefaults.scale(focusedScale = 1f),
                    colors = ButtonDefaults.colors(containerColor = Color.Transparent,
                        contentColor = if (id == current) PlasmaColors.Plasma else PlasmaColors.TextSecondary,
                        focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.Bg)) {
                    Icon(painterResource(icon), label, Modifier.size(PlasmaSize.RailIcon))
                    if (expanded) { Spacer(Modifier.width(PlasmaSpace.x3)); Text(label, style = MaterialTheme.typography.labelLarge) }
                }
                if (trailingGap) Spacer(Modifier.height(PlasmaSize.RailStep - PlasmaSize.RailItem))
            }
            // Centered as in home.html (logo 26 dp vs bottom settings 40 dp -> -7 dp from screen center), independent of profile avatar.
            Column(Modifier.align(Alignment.CenterStart).offset(y = -(PlasmaSize.RailItem - PlasmaSize.Brand) / 2)) {
                item("home", label("Главная", "Home"), if (current == "home") R.drawable.ic_nav_home_active else R.drawable.ic_nav_home, action = onHome)
                item("catalog", label("Каталог", "Catalog"), if (current == "catalog") R.drawable.ic_nav_catalog_active else R.drawable.ic_nav_catalog, action = onCatalog)
                item("search", label("Поиск", "Search"), if (current == "search") R.drawable.ic_nav_search_active else R.drawable.ic_nav_search, action = onSearch)
                item("favorites", label("Избранное", "Favorites"), if (current == "favorites") R.drawable.ic_nav_bookmark_active else R.drawable.ic_nav_bookmark, action = onFavorites)
                item("history", label("История", "History"), if (current == "history") R.drawable.ic_nav_history_active else R.drawable.ic_nav_history, trailingGap = false, action = onHistory)
            }
            Column(Modifier.align(Alignment.BottomStart)) {
                if (profileName != null && profileAvatar != null) {
                    androidx.tv.material3.Button(onClick = onProfile,
                        modifier = Modifier.defaultMinSize(minHeight = PlasmaSize.RailItem)
                            .width(if (expanded) PlasmaSize.RailItemWidth else PlasmaSize.RailItem),
                        contentPadding = PaddingValues(horizontal = PlasmaSpace.x2, vertical = if (expanded) PlasmaSpace.x1 else PlasmaSpace.x2),
                        scale = ButtonDefaults.scale(focusedScale = 1f),
                        colors = ButtonDefaults.colors(containerColor = Color.Transparent,
                            contentColor = PlasmaColors.TextSecondary, focusedContainerColor = PlasmaColors.Focus,
                            focusedContentColor = PlasmaColors.Bg)) {
                        profileAvatar(expanded)
                        if (expanded) {
                            Spacer(Modifier.width(PlasmaSpace.x3))
                            Column {
                                Text(profileName, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text(label("Сменить профиль", "Switch profile"), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Spacer(Modifier.height(PlasmaSpace.x2))
                }
                item("settings", label("Настройки", "Settings"), if (current == "settings") R.drawable.ic_nav_settings_active else R.drawable.ic_nav_settings, trailingGap = false, action = onSettings)
            }
        }
    }
}
}
