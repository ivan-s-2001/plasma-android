package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.TransformOrigin
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.*
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay


@Composable
fun MediaArtworkCard(title: String, posterUrl: String?, backdropUrl: String?, year: Int?, rating: String?, onClick: () -> Unit, modifier: Modifier = Modifier, progress: Float? = null, expandOnFocus: Boolean = true, gridWidth: Dp = PlasmaSize.GridWidth, gridHeight: Dp = PlasmaSize.GridHeight, caption: String? = null, badge: String? = null, watch: WatchState = WatchState.None,
                     /** Wide «Продолжить» card without a progress bar (next / new episode, 8.19). */
                     wide: Boolean = false, pill: String? = null, captionColor: Color = Color.Unspecified,
                     /** Offline (state-home-offline.html): the caption of the «Продолжить» card goes below the cover. */
                     captionBelow: Boolean = false,
                     /** Rating badges (7.5) of the open 16:9 card; composed only while it is open. */
                     ratings: (@Composable () -> Unit)? = null) {
    val language = LocalUiLanguage.current
    val bring = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    var dwellElapsed by remember { mutableStateOf(false) }
    var backdropWanted by remember { mutableStateOf(false) }
    val reduced = LocalReducedMotion.current
    val continuing = progress != null || wide
    val scrolling = LocalMediaRowScrolling.current
    val expandable = expandOnFocus && !continuing && !reduced
    // Decode at the final size. Layout animation must not issue a new image request each frame.
    val density = LocalDensity.current
    val context = LocalPlatformContext.current
    // The request starts after a short stable focus instead of in the key frame; expansion waits for it anyway.
    LaunchedEffect(focused, expandable) {
        if (focused && expandable) {
            delay(PlasmaMotion.BackdropRequest)
            backdropWanted = true
        } else backdropWanted = false
    }
    val backdropPainter = if (expandable && (backdropWanted || dwellElapsed) && backdropUrl != null) {
        val request = remember(context, backdropUrl, density) {
            ImageRequest.Builder(context).data(backdropUrl)
                .size(with(density) { PlasmaSize.ExpandedPoster.roundToPx() }, with(density) { PlasmaSize.PosterHeight.roundToPx() })
                .build()
        }
        rememberAsyncImagePainter(request)
    } else null
    val backdropState = backdropPainter?.state?.collectAsState()?.value
    // Focused but not requested yet counts as not ready: the dwell must not start before the request exists.
    val backdropPending = expandable && focused && backdropUrl != null && !backdropWanted
    val backdropReady = !backdropPending && (backdropPainter == null || backdropState is AsyncImagePainter.State.Success || backdropState is AsyncImagePainter.State.Error)
    val currentBackdropReady by rememberUpdatedState(backdropReady)
    LaunchedEffect(focused, expandable, posterUrl, backdropUrl) {
        if (!expandable) {
            dwellElapsed = false
        } else if (focused) {
            snapshotFlow { !scrolling.value && currentBackdropReady }.collectLatest { settled ->
                if (settled && !dwellElapsed) {
                    // The request delay is part of the dwell: total time from focus stays PosterDwell + loading.
                    delay(if (backdropUrl != null) PlasmaMotion.PosterDwell - PlasmaMotion.BackdropRequest else PlasmaMotion.PosterDwell)
                    dwellElapsed = true
                }
                // Once open, relocation caused by expansion must not collapse this card.
                // Only losing focus (or disabling expansion) clears the latched state.
            }
        } else if (dwellElapsed) {
            // Let native focus relocation finish against stable widths. Collapsing
            // the old item at the same time would move the destination under the scroller.
            withFrameNanos { }
            snapshotFlow { scrolling.value }.first { !it }
            dwellElapsed = false
        }
    }
    val expanded = expandable && dwellElapsed
    val targetWidth = when { continuing -> PlasmaSize.ContinueWidth; expanded -> PlasmaSize.ExpandedPoster
        !expandOnFocus -> gridWidth; else -> PlasmaSize.PosterWidth }
    val width = remember { Animatable(targetWidth, Dp.VectorConverter) }
    val edge = LocalMediaRowEdge.current
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val stillFocused by rememberUpdatedState(focused)
    LaunchedEffect(targetWidth, reduced) {
        if (width.value == targetWidth) return@LaunchedEffect
        if (reduced) { width.snapTo(targetWidth); return@LaunchedEffect }
        val growing = targetWidth > width.value
        width.animateTo(targetWidth, tween(PlasmaMotion.Medium, easing = PlasmaMotion.Easing)) {
            // Runs in the animation frame, before layout: the row moves together with the width.
            val card = placed[0]
            if (growing && stillFocused && edge != null && card != null) {
                edge.keepVisible(card, with(density) { value.roundToPx() + PlasmaSize.FocusOutset.toPx() })
            }
        }
    }
    val shape = RoundedCornerShape(PlasmaShape.Md)
    val currentOnClick by rememberUpdatedState(onClick)
    val okPressed = remember { BooleanArray(1) }
    val artworkUrl = if (continuing) backdropUrl ?: posterUrl else posterUrl
    // Loading → skeleton; Success → artwork only; Error / no artwork → the title instead of an image.
    var posterState by remember(artworkUrl) { mutableStateOf(if (artworkUrl == null) ArtworkState.Missing else ArtworkState.Loading) }
    // Outside MediaRow nothing pins the edge during growth: reveal the final bounds once.
    LaunchedEffect(expanded, focused) {
        if (expanded && focused && edge == null) {
            snapshotFlow { width.value }.first { it == PlasmaSize.ExpandedPoster }
            withFrameNanos { }
            bring.bringIntoView()
        }
    }
    val rowPoster = expandOnFocus
    val rowFocus = if (rowPoster) Modifier.plasmaFocus(shape, scale = 1f,
        transformOrigin = TransformOrigin(0f, 0f), reserveWidth = true) else Modifier
    Column(modifier.onPlaced { placed[0] = it }.then(rowFocus).layout { measurable, constraints ->
        // Read the animation in measurement, not composition: image and focus nodes stay stable.
        val pixels = constraints.constrainWidth(width.value.roundToPx())
        val child = measurable.measure(constraints.copy(minWidth = pixels, maxWidth = pixels))
        layout(child.width, child.height) { child.placeRelative(0, 0) }
    }.clearAndSetSemantics {
        val cardFocused = focused
        // One node per card instead of the inner Card/Image/Text nodes: with an accessibility service on
        // (TV launchers often keep one), Compose rebuilds this tree on every focus move.
        contentDescription = listOfNotNull(title, pill, caption, badge, watchStatusText(watch, wide = true, WatchWords.of(language)), year?.toString(), rating).joinToString(", ")
        role = Role.Button
        this.focused = cardFocused
        onClick { onClick(); true }
    }.bringIntoViewRequester(bring).onFocusChanged {
        focused = it.hasFocus
        if (it.hasFocus && !expandOnFocus) scope.launch { bring.bringIntoView() }
    }) {
        // A plain focusable box instead of tv-material Card: all Card focus visuals were disabled (plasmaFocus draws
        // them), yet its Surface still recomposed and ran colour/scale animations on every focus move in the key frame.
        // No container fill either: the placeholder below paints surface2 until the poster is loaded.
        Box(Modifier.fillMaxWidth().height(when { continuing -> PlasmaSize.ContinueHeight; !expandOnFocus -> gridHeight; else -> PlasmaSize.PosterHeight })
            .then(if (rowPoster) Modifier else Modifier.plasmaFocus(shape))
            .onKeyEvent { event ->
                // OK / Enter as in tv-material Card: click on key up after a key down on this card.
                if (event.key != Key.DirectionCenter && event.key != Key.Enter && event.key != Key.NumPadEnter) return@onKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> { okPressed[0] = true; true }
                    KeyEventType.KeyUp -> { if (okPressed[0]) { okPressed[0] = false; currentOnClick() }; true }
                    else -> false
                }
            }
            .onFocusChanged { if (!it.isFocused) okPressed[0] = false }
            .focusable()
            .clip(shape)) {
            Box(Modifier.fillMaxSize()) {
                // Placeholders are removed under a loaded poster: drawing them anyway costs RenderThread time in every card.
                when (posterState) {
                    ArtworkState.Loading -> Box(Modifier.fillMaxSize().skeletonShape(rememberSkeletonAlpha(), PlasmaShape.Md))
                    ArtworkState.Missing -> Box(Modifier.fillMaxSize().background(PlasmaColors.Surface2).padding(PlasmaSpace.x3), contentAlignment = Alignment.Center) {
                        Text(remember(title) { keepShortWordsWhole(title) }, style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextTertiary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    ArtworkState.Shown -> Unit
                }
                // The poster stays mounted underneath: no empty frame when the backdrop becomes visible.
                AsyncImage(model = artworkUrl,
                    contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    onState = { posterState = when (it) {
                        is AsyncImagePainter.State.Success -> ArtworkState.Shown
                        is AsyncImagePainter.State.Error -> ArtworkState.Missing
                        else -> if (artworkUrl == null) ArtworkState.Missing else ArtworkState.Loading
                    } })
                if (expanded && backdropState is AsyncImagePainter.State.Success && backdropPainter != null) {
                    Image(painter = backdropPainter, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (expanded || continuing) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, PlasmaColors.Bg))), contentAlignment = Alignment.BottomStart) {
                    Column(Modifier.padding(PlasmaSpace.x3)) {
                        // «Новая серия» (8.19): `plasma` pill with `bg` text above the title.
                        pill?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = PlasmaColors.Bg,
                            modifier = Modifier.padding(bottom = PlasmaSpace.x1).background(PlasmaColors.Plasma, RoundedCornerShape(PlasmaShape.Xs)).padding(horizontal = PlasmaSpace.x1)) }
                        Text(remember(title) { keepShortWordsWhole(title) }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!captionBelow) caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = captionColor) }
                        if (expanded && !continuing && ratings != null) Box(Modifier.padding(top = PlasmaSpace.x1)) { ratings() }
                        // The open card is the main place of the status on the home screen (8.1).
                        if (expanded && !continuing) WatchStatusLine(watch)
                    }
                }
                // 7.3a: a small card at rest shows badge + bar; the open card the bar only (thicker);
                // «Продолжить» has its own bar and caption, so no badge there.
                if (!continuing) {
                    if (!expanded) WatchBadge(watch, Modifier.align(Alignment.TopEnd))
                    if (watch is WatchState.InProgress) WatchProgressBar(watch.fraction, Modifier.align(Alignment.BottomStart),
                        if (expanded) PlasmaSize.ExpandedProgress else PlasmaSize.ContinueProgress)
                }
                // Small label on the artwork, e.g. «Вы здесь» in a collection.
                badge?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = PlasmaColors.Bg,
                        modifier = Modifier.align(Alignment.TopStart).padding(PlasmaSpace.x2)
                            .background(PlasmaColors.TextPrimary, RoundedCornerShape(PlasmaShape.Xs)).padding(horizontal = PlasmaSpace.x1))
                }
                progress?.let { fraction -> WatchProgressBar(fraction, Modifier.align(Alignment.BottomStart)) }
            }
        }
        // Offline (state-home-offline.html): the caption of the «Продолжить» card stands below the cover.
        if (continuing && captionBelow) caption?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = captionColor,
                modifier = Modifier.padding(top = PlasmaSpace.x2))
        }
        if (!expandOnFocus) {
            Spacer(Modifier.height(PlasmaSpace.x2))
            Text(remember(title) { keepShortWordsWhole(title) }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.height(PlasmaSize.TitleReserve))
            // In focus the status replaces the metadata line (7.3a, narrow card: only what is left).
            if (focused && watch != WatchState.None) WatchStatusLine(watch, wide = false)
            else Text(listOfNotNull(year?.toString(), rating).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary, maxLines = 1)
        }
    }
}

private enum class ArtworkState { Loading, Shown, Missing }
