package app.plasmatv.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.*

/** Icons of the player screens (docs/design/screens/player*.html). */
enum class PlayerIcon(internal val res: Int) {
    Pip(R.drawable.ic_player_pip), Back(R.drawable.ic_player_back), Previous(R.drawable.ic_player_previous), Eye(R.drawable.ic_player_eye),
    Close(R.drawable.ic_close), Frame(R.drawable.ic_set_display), Settings(R.drawable.ic_nav_settings),
    Audio(R.drawable.ic_player_audio), Subtitles(R.drawable.ic_player_subtitles),
    Replay(R.drawable.ic_player_replay), Forward(R.drawable.ic_player_forward),
    Play(R.drawable.ic_player_play), Pause(R.drawable.ic_player_pause), Next(R.drawable.ic_player_next),
    Episodes(R.drawable.ic_player_episodes), Check(R.drawable.ic_check), Error(R.drawable.ic_error),
    Retry(R.drawable.ic_retry), Sources(R.drawable.ic_sources), Tune(R.drawable.ic_player_tune),
    StatBuffer(R.drawable.ic_stat_buffer), StatDown(R.drawable.ic_stat_down), StatUp(R.drawable.ic_stat_up), StatPeers(R.drawable.ic_stat_peers),
}

@Composable
fun PlayerIconImage(icon: PlayerIcon, modifier: Modifier = Modifier, size: Dp = PlasmaSize.PlayerIcon, tint: Color = LocalContentColor.current) {
    Icon(painterResource(icon.res), contentDescription = null, modifier = modifier.size(size), tint = tint)
}

@Composable
private fun glass() = ButtonDefaults.colors(containerColor = PlasmaColors.Surface3.copy(alpha = PlasmaScrim.Glass),
    contentColor = PlasmaColors.TextPrimary, focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)

/** "Glass" pill on top of video: shows the current choice, e.g. "RU · Дубляж". */
@Composable
fun GlassPill(icon: PlayerIcon, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = onClick, modifier = modifier.height(PlasmaSize.PlayerControl).plasmaFocus(RoundedCornerShape(50), 1.04f),
        contentPadding = PaddingValues(start = PlasmaSpace.x3, end = PlasmaSpace.x4), colors = glass(),
        scale = ButtonDefaults.scale(focusedScale = 1f)) {
        PlayerIconImage(icon)
        Spacer(Modifier.width(PlasmaSpace.x2))
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Round glass button; [badge] is drawn inside the icon (the "10" of ±10 s). */
@Composable
fun GlassIconButton(icon: PlayerIcon, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                    size: Dp = PlasmaSize.PlayerControl, iconSize: Dp = PlasmaSize.PlayerIcon, badge: String? = null) {
    Button(onClick = onClick, modifier = modifier.size(size).plasmaFocus(CircleShape, PlasmaFocusMetrics.PosterScale),
        shape = ButtonDefaults.shape(CircleShape), contentPadding = PaddingValues(), colors = glass(),
        scale = ButtonDefaults.scale(focusedScale = 1f)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon.res), contentDescription = description, modifier = Modifier.size(iconSize))
            // Part of the glyph (the "10" inside the arrow), scaled with the icon as in the design.
            badge?.let {
                val glyph = with(LocalDensity.current) { (iconSize * BADGE_SCALE).toSp() }
                Text(it, fontSize = glyph, lineHeight = glyph, fontWeight = FontWeight.Bold,
                    modifier = Modifier.offset(y = iconSize * BADGE_DROP))
            }
        }
    }
}

/**
 * Position bar: track, buffer, watched part, thumb. [seekTargetMs] (arrow seeking) is shown above
 * the thumb and moves it before the player commits the seek.
 */
@Composable
fun PlayerProgress(positionMs: Long, bufferedMs: Long, durationMs: Long, modifier: Modifier = Modifier,
                   focused: Boolean = false, seekTargetMs: Long? = null, label: (Long) -> String = { "" }) {
    fun fraction(ms: Long) = if (durationMs > 0) (ms.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shown = seekTargetMs ?: positionMs
    Column(modifier) {
        Box(Modifier.fillMaxWidth().height(PlasmaSize.ProgressThumb * 2)) {
            if (seekTargetMs != null) BoxWithConstraints(Modifier.fillMaxSize()) {
                Text(label(seekTargetMs), style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.offset(x = (maxWidth * fraction(seekTargetMs) - PlasmaSpace.x6).coerceAtLeast(PlasmaSpace.Zero)))
            }
        }
        Canvas(Modifier.fillMaxWidth().height(PlasmaSize.PlayerThumbFocused)) {
            val track = PlasmaSize.PlayerTrack.toPx()
            val y = size.height / 2
            fun bar(to: Float, color: Color) = drawLine(color, Offset(0f, y), Offset(size.width * to, y), track, StrokeCap.Round)
            bar(1f, Color.White.copy(alpha = PlasmaScrim.Track))
            bar(fraction(bufferedMs.coerceAtLeast(shown)), Color.White.copy(alpha = PlasmaScrim.PlayerBuffer))
            bar(fraction(shown), if (focused) PlasmaColors.CinemaAccent else Color.White)
            val thumb = (if (focused) PlasmaSize.PlayerThumbFocused else PlasmaSize.PlayerThumb).toPx() / 2
            drawCircle(Color.White, thumb, Offset(size.width * fraction(shown), y))
        }
    }
}

enum class StepStatus { Done, Current, Pending }
data class PrepareStep(val title: String, val detail: String?, val status: StepStatus)

/** Real steps between choosing a file and the first frame; unknown values are simply absent. */
@Composable
fun PrepareSteps(steps: List<PrepareStep>, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
        steps.forEach { step ->
            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4), verticalAlignment = Alignment.CenterVertically) {
                StepMark(step.status)
                Column {
                    Text(step.title, style = MaterialTheme.typography.titleMedium,
                        color = if (step.status == StepStatus.Current) PlasmaColors.TextPrimary else PlasmaColors.TextSecondary)
                    step.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

@Composable
private fun StepMark(status: StepStatus) {
    val reduced = LocalReducedMotion.current
    val turn = if (status == StepStatus.Current && !reduced) {
        androidx.compose.animation.core.rememberInfiniteTransition(label = "step").animateFloat(0f, 360f,
            androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1_000,
                easing = androidx.compose.animation.core.LinearEasing)), label = "spin").value
    } else 0f
    Box(Modifier.size(PlasmaSize.StepIcon).then(if (status == StepStatus.Done)
        Modifier.background(PlasmaColors.Success.copy(alpha = PlasmaScrim.Track), CircleShape) else Modifier),
        contentAlignment = Alignment.Center) {
        when (status) {
            StepStatus.Done -> PlayerIconImage(PlayerIcon.Check, size = PlasmaSize.Icon * .7f, tint = PlasmaColors.Success)
            else -> Canvas(Modifier.fillMaxSize()) {
                val ring = PlasmaSize.StepRing.toPx()
                val inset = Offset(ring / 2, ring / 2)
                val arc = androidx.compose.ui.geometry.Size(size.width - ring, size.height - ring)
                drawArc(PlasmaColors.Surface4, 0f, 360f, false, inset, arc, style = Stroke(ring))
                if (status == StepStatus.Current) drawArc(PlasmaColors.Plasma, turn - 90f, 100f, false, inset, arc,
                    style = Stroke(ring, cap = StrokeCap.Round))
            }
        }
    }
}

/** Centered block over a dimmed frame: optional icon, headline, explanation, caption, actions. */
@Composable
fun StateBlock(title: String, modifier: Modifier = Modifier, body: String? = null, caption: String? = null,
               icon: PlayerIcon? = null, iconTint: Color = PlasmaColors.Danger, actions: @Composable RowScope.() -> Unit = {}) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
        icon?.let { PlayerIconImage(it, size = PlasmaSize.ErrorIcon, tint = iconTint) }
        // Text keeps a readable measure; the actions row may be wider than the text.
        Column(Modifier.widthIn(max = PlasmaSize.ErrorColumn), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            Text(title, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
            body?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary, textAlign = TextAlign.Center) }
            caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary) }
        }
        Row(Modifier.padding(top = PlasmaSpace.x3), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), content = actions)
    }
}

/** Text-only action without a container, e.g. "Подробности", "К раздачам" (`Ghost`). */
@Composable
fun GhostButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Button(onClick = onClick, modifier = modifier.heightIn(min = PlasmaSize.Button).plasmaFocus(RoundedCornerShape(50), 1.04f),
        contentPadding = PaddingValues(horizontal = PlasmaSpace.x5), scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = Color.Transparent, contentColor = PlasmaColors.TextSecondary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus), content = content)
}

/**
 * Right panel over a playing frame (tracks). Unlike [OptionSheet] it has no "Готово": a choice is
 * applied at once and the panel stays until Back. The frame stays visible under a light dim.
 * A [ModalLayer]: focus cannot leave the panel.
 */
@Composable
fun PlayerSheet(onDismiss: () -> Unit, initial: FocusRequester, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    ModalLayer(onDismiss, initial, modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.SheetDim)),
        contentAlignment = Alignment.CenterEnd) {
        Column(Modifier.width(PlasmaSize.PlayerSheet).fillMaxHeight().background(PlasmaColors.Surface1)
            .verticalScroll(rememberScrollState()).padding(PlasmaSpace.x6), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1),
            content = content)
    }
}

@Composable
fun SheetSection(title: String) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = PlasmaColors.TextTertiary,
        modifier = Modifier.padding(top = PlasmaSpace.x4, bottom = PlasmaSpace.x2))
}

/** One choice of a [PlayerSheet]; an unavailable option stays visible with its reason. */
@Composable
fun OptionRow(title: String, detail: String?, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
              enabled: Boolean = true, compact: Boolean = false, radio: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    val shape = RoundedCornerShape(PlasmaShape.Sm)
    val focus = if (compact) Modifier else Modifier.plasmaFocus(shape, 1f)
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth()
        .heightIn(min = if (compact) PlasmaSize.PanelRow else PlasmaSize.Button).then(focus),
        shape = ButtonDefaults.shape(shape),
        contentPadding = PaddingValues(horizontal = PlasmaSpace.x3, vertical = if (compact) PlasmaSpace.x1 else PlasmaSpace.x2),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = Color.Transparent, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus,
            disabledContainerColor = Color.Transparent, disabledContentColor = PlasmaColors.TextTertiary)) {
        Box(Modifier.size(PlasmaSize.PlayerIcon)) {
            if (radio) {
                val ink = if (selected) PlasmaColors.CinemaAccent else LocalContentColor.current
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(ink, size.minDimension * .43f, style = Stroke(size.minDimension * .09f))
                    if (selected) drawCircle(ink, size.minDimension * .24f)
                }
            } else if (selected) PlayerIconImage(PlayerIcon.Check, tint = PlasmaColors.Plasma)
        }
        Spacer(Modifier.width(PlasmaSpace.x3))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alpha(.8f)) }
        }
        if (trailing != null) {
            Spacer(Modifier.width(PlasmaSpace.x2))
            trailing()
        }
    }
}

/** Soft top and bottom shades of the player overlay (8.7, 2026-11-20): `bg` 80% → 0 and 0 → `bg` 90%. */
fun Modifier.playerTopShade(): Modifier = background(Brush.verticalGradient(
    listOf(PlasmaColors.Bg.copy(alpha = PlasmaScrim.TopShade), PlasmaColors.Bg.copy(alpha = 0f))))
fun Modifier.playerBottomShade(): Modifier = background(Brush.verticalGradient(
    0f to PlasmaColors.Bg.copy(alpha = 0f), .6f to PlasmaColors.Bg.copy(alpha = .7f), 1f to PlasmaColors.Bg.copy(alpha = PlasmaScrim.Shade)))

/** Focus for the first element of a freshly shown layer. */
@Composable
fun RequestFocusOnShow(requester: FocusRequester, key: Any? = Unit) {
    LaunchedEffect(key) { withFrameNanos { }; runCatching { requester.requestFocus() } }
}


private const val BADGE_SCALE = 6.6f / 24f
private const val BADGE_DROP = 1.2f / 24f


/** One value of the torrent statistics line: optional icon, text and its colour. */
data class StatItem(val text: String, val icon: PlayerIcon? = null, val color: Color = PlasmaColors.TextSecondary)

/**
 * «Буфер 21 с · ↓ 6,4 МБ/с · ↑ 38 сидов · 112 пиров · TorrServer · 1080p HEVC» (8.7). Unknown values
 * are simply not in [items]; nothing is drawn for an empty list.
 */
@Composable
fun TorrentStatLine(items: List<StatItem>, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodySmall) {
    if (items.isEmpty()) return
    val medium = style.copy(fontWeight = FontWeight.Medium)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        items.forEachIndexed { i, item ->
            if (i > 0) Text("·", style = medium, color = Color.White.copy(alpha = PlasmaScrim.WatchTrack))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
                item.icon?.let { PlayerIconImage(it, size = PlasmaSize.StatIcon, tint = item.color) }
                Text(item.text, style = medium, color = item.color, maxLines = 1)
            }
        }
    }
}

/**
 * Player control without a container (8.7): a line icon in a round zone; focus is a white circle,
 * scale 1.08 and a caption above the icon. [primary] is Play/Pause (bigger zone, filled glyph).
 */
@Composable
fun PlayerIconButton(icon: PlayerIcon, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                     primary: Boolean = false, badge: String? = null, enabled: Boolean = true, caption: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    val zone = if (primary) PlasmaSize.PlayerPlayZone else PlasmaSize.PlayerIconZone
    val glyph = if (primary) PlasmaSpace.x8 else PlasmaSpace.x6
    Box(modifier.size(zone), contentAlignment = Alignment.Center) {
        Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxSize().onFocusChanged { focused = it.isFocused },
            shape = ButtonDefaults.shape(CircleShape), contentPadding = PaddingValues(),
            scale = ButtonDefaults.scale(focusedScale = PlasmaFocusMetrics.PlayerIconScale),
            colors = ButtonDefaults.colors(containerColor = Color.Transparent, contentColor = PlasmaColors.TextPrimary,
                disabledContainerColor = Color.Transparent, disabledContentColor = Color.White.copy(alpha = .35f),
                focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon.res), contentDescription = label, modifier = Modifier.size(glyph))
                badge?.let {
                    val size = with(LocalDensity.current) { (glyph * BADGE_SCALE).toSp() }
                    Text(it, fontSize = size, lineHeight = size, fontWeight = FontWeight.Bold, modifier = Modifier.offset(y = glyph * BADGE_DROP))
                }
            }
        }
        // The caption floats above the icon and never moves the row.
        if (focused && caption) Text(label, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = PlasmaColors.TextPrimary,
            maxLines = 1, modifier = Modifier.align(Alignment.TopCenter).wrapContentWidth(unbounded = true)
                .offset(y = -(PlasmaSpace.x6)).background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.Badge), RoundedCornerShape(PlasmaShape.Xs))
                .padding(horizontal = PlasmaSpace.x2, vertical = PlasmaSpace.x1 / 2))
    }
}

/** Full-screen selection lists and a smaller, centered settings dialog. */
@Composable
fun PlayerPanel(
    onDismiss: () -> Unit,
    initial: FocusRequester,
    title: String,
    closeLabel: String,
    compact: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalLayer(onDismiss, initial, Modifier.fillMaxSize().background(Color.Black.copy(alpha = .35f)),
        contentAlignment = Alignment.Center) {
        val surface = if (compact) Modifier.width(PlasmaSize.CinemaSettings).heightIn(max = PlasmaSize.CinemaSettings)
            .background(PlasmaColors.CinemaPanel, RoundedCornerShape(PlasmaShape.Lg))
        else Modifier.fillMaxSize().background(PlasmaColors.CinemaPanel)
        Column(surface.padding(horizontal = if (compact) PlasmaSpace.x4 else PlasmaSpace.x8, vertical = PlasmaSpace.x3)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!compact) Spacer(Modifier.width(PlasmaSize.PlayerIconZone))
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    textAlign = if (compact) TextAlign.Start else TextAlign.Center,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                PlayerIconButton(PlayerIcon.Close, closeLabel, onDismiss, caption = false)
            }
            Spacer(Modifier.fillMaxWidth().padding(vertical = PlasmaSpace.x2).height(PlasmaSize.MenuBorder).background(PlasmaColors.Stroke))
            if (compact) Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1), content = content)
            else content()
        }
    }
}

@Composable
fun CinemaAction(icon: PlayerIcon, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.height(PlasmaSize.PlayerControl),
        shape = ButtonDefaults.shape(RoundedCornerShape(PlasmaShape.Sm)),
        contentPadding = PaddingValues(horizontal = PlasmaSpace.x3),
        colors = ButtonDefaults.colors(containerColor = Color.Transparent, contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = PlasmaColors.OnFocus,
            disabledContainerColor = Color.Transparent, disabledContentColor = PlasmaColors.TextTertiary)) {
        PlayerIconImage(icon)
        Spacer(Modifier.width(PlasmaSpace.x2))
        Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

@Composable
fun CinemaTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.width(IntrinsicSize.Max)) {
        Button(onClick = onClick, shape = ButtonDefaults.shape(RoundedCornerShape(PlasmaShape.Sm)),
            colors = ButtonDefaults.colors(containerColor = Color.Transparent,
                contentColor = if (selected) Color.White else PlasmaColors.TextSecondary,
                focusedContainerColor = Color.White, focusedContentColor = PlasmaColors.OnFocus)) {
            Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
        Spacer(Modifier.fillMaxWidth().height(PlasmaSize.PlayerTrack)
            .background(if (selected) PlasmaColors.CinemaAccent else Color.Transparent))
    }
}

/**
 * Ring of «догрузка» (8.7): how much of the buffer needed to resume is there, white arc on a 20% track.
 * Determinate and updated with the position (once a second) instead of spinning: an endless animation
 * would redraw the whole screen every frame on the reference TV (6.1, rule 6).
 */
@Composable
fun BufferingRing(fraction: Float, modifier: Modifier = Modifier) {
    Canvas(modifier.size(PlasmaSize.BufferRing)) {
        val stroke = size.minDimension * .08f
        val inset = Offset(stroke / 2, stroke / 2)
        val arc = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
        drawArc(Color.White.copy(alpha = PlasmaScrim.Track), 0f, 360f, false, inset, arc, style = Stroke(stroke))
        val sweep = 360f * fraction.coerceIn(0f, 1f)
        if (sweep > 0f) drawArc(Color.White, -90f, sweep, false, inset, arc, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

/** Thin fill bar: buffer of «догрузка», preparation progress. Null [fraction] = unknown (track only). */
@Composable
fun ThinBar(fraction: Float?, width: Dp, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.width(width).height(PlasmaSize.ExpandedProgress / 2).background(Color.White.copy(alpha = PlasmaScrim.Track), RoundedCornerShape(50))) {
        if (fraction != null) Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color, RoundedCornerShape(50)))
    }
}

/** Title of the preparation splash when there is no TMDB logo: 48 sp bold capitals, +14% tracking (8.7). */
@Composable
fun splashTitleStyle(): androidx.compose.ui.text.TextStyle = MaterialTheme.typography.displayLarge.copy(
    fontSize = androidx.compose.ui.unit.TextUnit(48f, androidx.compose.ui.unit.TextUnitType.Sp),
    lineHeight = androidx.compose.ui.unit.TextUnit(52f, androidx.compose.ui.unit.TextUnitType.Sp),
    fontWeight = FontWeight.Bold, letterSpacing = androidx.compose.ui.unit.TextUnit(.14f, androidx.compose.ui.unit.TextUnitType.Em))
