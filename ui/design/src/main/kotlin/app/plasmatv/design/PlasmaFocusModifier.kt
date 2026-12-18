package app.plasmatv.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.ceil

/**
 * Focus frame of every focusable element (18-design-system.md 6): white outer frame, focus scale, shadow.
 *
 * Two Modifier.Node elements instead of a `composed` block: a focus change neither recomposes the card nor
 * rebuilds its modifier chain. Only the layer (scale, shadow), the frame drawing and — with [reserveWidth] —
 * measurement are invalidated, and an element whose [scale] is 1 starts no animation at all.
 *
 * The layer node comes first, so the frame node draws inside the layer and is scaled with the content,
 * exactly as the former `graphicsLayer { … }.drawWithContent { … }` pair did.
 */
fun Modifier.plasmaFocus(shape: Shape = RoundedCornerShape(PlasmaShape.Md), scale: Float = PlasmaFocusMetrics.PosterScale,
                         transformOrigin: TransformOrigin = TransformOrigin.Center, reserveWidth: Boolean = false): Modifier =
    this then PlasmaFocusLayerElement(shape, scale, transformOrigin, reserveWidth) then PlasmaFocusFrameElement(shape, reserveWidth)

/** In a horizontal row (`reserveWidth`) the card's focusable is a child, so the frame follows `hasFocus`. */
private fun FocusState.framed(reserveWidth: Boolean) = if (reserveWidth) hasFocus else isFocused

private data class PlasmaFocusLayerElement(val shape: Shape, val scale: Float, val transformOrigin: TransformOrigin,
                                           val reserveWidth: Boolean) : ModifierNodeElement<PlasmaFocusLayerNode>() {
    override fun create() = PlasmaFocusLayerNode(shape, scale, transformOrigin, reserveWidth)
    override fun update(node: PlasmaFocusLayerNode) = node.update(shape, scale, transformOrigin, reserveWidth)
}

private class PlasmaFocusLayerNode(var frameShape: Shape, var focusScale: Float, var origin: TransformOrigin, var reserveWidth: Boolean) :
    Modifier.Node(), LayoutModifierNode, FocusEventModifierNode, CompositionLocalConsumerModifierNode {

    /** Snapshot state: the layer block reads it and is re-run by the owner when it changes. */
    private var focused by mutableStateOf(false)
    private var zoom = Animatable(1f)
    private var animation: Job? = null

    // Reads zoom and focused in the placement layer, not in composition or draw of the card.
    private val layerBlock: GraphicsLayerScope.() -> Unit = {
        val z = zoom.value
        scaleX = z
        scaleY = z
        shape = frameShape
        transformOrigin = origin
        shadowElevation = if (focused) PlasmaSize.FocusShadow.toPx() else 0f
    }

    fun update(shape: Shape, scale: Float, transformOrigin: TransformOrigin, reserve: Boolean) {
        frameShape = shape
        origin = transformOrigin
        reserveWidth = reserve
        if (focusScale != scale) {
            focusScale = scale
            if (isAttached) animateZoom()
        }
    }

    override fun onFocusEvent(focusState: FocusState) {
        val now = focusState.framed(reserveWidth)
        if (now == focused) return
        focused = now
        animateZoom()
    }

    private fun animateZoom() {
        val reduced = currentValueOf(LocalReducedMotion)
        val target = if (focused && !reduced) focusScale else 1f
        // Row posters use scale 1: nothing to animate, no coroutine in the key frame.
        if (zoom.value == target && !zoom.isRunning) return
        animation?.cancel()
        animation = coroutineScope.launch {
            if (reduced) zoom.snapTo(target) else zoom.animateTo(target, tween(PlasmaMotion.Fast, easing = PlasmaMotion.Easing))
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        // In a horizontal row, reserve the width the focus layer paints: the scaled artwork plus its outer frame.
        // This node must precede the card's width modifier, so LazyRow measures the frame too.
        val width = if (reserveWidth) {
            val z = zoom.value
            ceil(placeable.width * z + PlasmaSize.FocusOutset.toPx() * z).toInt()
        } else placeable.width
        return layout(width, placeable.height) { placeable.placeRelativeWithLayer(0, 0, layerBlock = layerBlock) }
    }

    // Lazy lists reuse nodes for other items: start from the unfocused state, like a fresh `remember`.
    override fun onReset() {
        animation?.cancel()
        animation = null
        focused = false
        zoom = Animatable(1f)
    }
}

private data class PlasmaFocusFrameElement(val shape: Shape, val reserveWidth: Boolean) : ModifierNodeElement<PlasmaFocusFrameNode>() {
    override fun create() = PlasmaFocusFrameNode(shape, reserveWidth)
    override fun update(node: PlasmaFocusFrameNode) {
        if (node.frameShape != shape) node.outline = null
        node.frameShape = shape
        node.reserveWidth = reserveWidth
    }
}

private class PlasmaFocusFrameNode(var frameShape: Shape, var reserveWidth: Boolean) :
    Modifier.Node(), DrawModifierNode, FocusEventModifierNode {

    private var focused = false
    var outline: Outline? = null
    private var outlineSize = Size.Unspecified
    private var outlineDirection = LayoutDirection.Ltr

    override fun onFocusEvent(focusState: FocusState) {
        val now = focusState.framed(reserveWidth)
        if (now == focused) return
        focused = now
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused) return
        // The frame sits outside the artwork: FocusInset away from its edge, radius grows with the inset.
        val inset = PlasmaSize.FocusInset.toPx()
        val frameSize = Size(size.width + inset * 2, size.height + inset * 2)
        val frame = outline?.takeIf { outlineSize == frameSize && outlineDirection == layoutDirection }
            ?: frameShape.createOutline(frameSize, layoutDirection, this).also {
                outline = it
                outlineSize = frameSize
                outlineDirection = layoutDirection
            }
        translate(-inset, -inset) {
            drawOutline(frame, PlasmaColors.Focus, style = Stroke(PlasmaSize.FocusWidth.toPx()))
        }
    }

    override fun onReset() {
        focused = false
    }
}
