package app.plasmatv.tv.ui.components

import androidx.compose.foundation.layout.*
import app.plasmatv.design.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage

val ScreenBackground = PlasmaColors.Bg

@Composable
fun Backdrop(url: String?, modifier: Modifier = Modifier, imageAlpha: Float = 1f) {
    BackdropFrame(modifier) {
        // Recreate the painter on selection: old artwork cannot accompany new metadata.
        // A dimmed backdrop (releases) dims the image inside the cached layer: a separate alpha layer on top
        // would be composited every frame (6.1).
        key(url) { AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = imageAlpha) }
    }
}

@Composable
internal fun BackdropFrame(modifier: Modifier, artwork: @Composable () -> Unit) {
    // Both scrims are fully transparent outside their bands (clamped gradient ends), so each one is painted
    // only inside its band. The offscreen layer caches image + scrims as one texture: they change only with
    // the url, while the rows animate every frame. On the owner's Mali-G52 the gradients cost ~4.5 ms of GPU
    // per frame when re-shaded; cached, home GPU time drops from ~16 to ~11.5 ms (docs/19).
    Box(modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        val fadeEndX = (PlasmaSize.HeroTextWidth + PlasmaSpace.x16 + PlasmaSpace.x8).toPx()
        val fadeStartY = (PlasmaSize.ArtworkHeight / 2).toPx()
        val side = Brush.horizontalGradient(0f to ScreenBackground, .48f to ScreenBackground.copy(alpha = .88f), 1f to Color.Transparent, endX = fadeEndX)
        val bottom = Brush.verticalGradient(0f to Color.Transparent, 1f to ScreenBackground, startY = fadeStartY, endY = PlasmaSize.ArtworkHeight.toPx())
        val sideSize = Size(minOf(fadeEndX, size.width), size.height)
        val bottomTop = Offset(0f, minOf(fadeStartY, size.height))
        val bottomSize = Size(size.width, size.height - bottomTop.y)
        onDrawWithContent {
            drawContent()
            drawRect(side, size = sideSize)
            drawRect(bottom, topLeft = bottomTop, size = bottomSize)
        }
    }) {
        artwork()
    }
}

/**
 * Home banner artwork with the [BackdropFrame] scrims painted in once: centre-cropped [source] at
 * [width]×[height], side scrim up to [fadeEndX], bottom scrim over the lower half. Runs off the main
 * thread; the result is moved to a hardware bitmap so the texture upload does not land in a UI frame.
 * Keep the stops in sync with [BackdropFrame].
 */
internal fun bakeBackdrop(source: android.graphics.Bitmap, width: Int, height: Int, fadeEndX: Float): androidx.compose.ui.graphics.ImageBitmap {
    val out = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(out)
    val scale = maxOf(width.toFloat() / source.width, height.toFloat() / source.height)
    val w = source.width * scale; val h = source.height * scale
    val left = (width - w) / 2; val top = (height - h) / 2
    canvas.drawBitmap(source, null, android.graphics.RectF(left, top, left + w, top + h),
        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    val bg = ScreenBackground.toArgb()
    val bg88 = ScreenBackground.copy(alpha = .88f).toArgb()
    val clear = Color.Transparent.toArgb()
    val side = android.graphics.Paint().apply {
        shader = android.graphics.LinearGradient(0f, 0f, fadeEndX, 0f, intArrayOf(bg, bg88, clear), floatArrayOf(0f, .48f, 1f),
            android.graphics.Shader.TileMode.CLAMP)
    }
    canvas.drawRect(0f, 0f, minOf(fadeEndX, width.toFloat()), height.toFloat(), side)
    val fadeStartY = height / 2f
    val bottom = android.graphics.Paint().apply {
        shader = android.graphics.LinearGradient(0f, fadeStartY, 0f, height.toFloat(), clear, bg, android.graphics.Shader.TileMode.CLAMP)
    }
    canvas.drawRect(0f, fadeStartY, width.toFloat(), height.toFloat(), bottom)
    val hardware = out.copy(android.graphics.Bitmap.Config.HARDWARE, false)
    if (hardware != null) out.recycle()
    return (hardware ?: out).asImageBitmap()
}
