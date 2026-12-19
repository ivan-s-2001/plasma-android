package app.plasmatv.proto.compose.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import app.plasmatv.proto.compose.ProtoColors
import app.plasmatv.proto.compose.ProtoSize

/**
 * Скелетон-шимер (CONTRACT §2): пульсирующий градиентный блик, пока картинка
 * не декодирована.
 */
@Composable
fun ShimmerBox(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val shift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing)),
        label = "shimmer-shift",
    )
    Box(
        modifier
            .clip(RoundedCornerShape(ProtoSize.CardRadius))
            .background(ProtoColors.Surface2),
    ) {
        Box(
            Modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    colorStops = arrayOf(
                        0.0f to ProtoColors.Surface2,
                        0.5f to ProtoColors.Surface4,
                        1.0f to ProtoColors.Surface2,
                    ),
                    start = androidx.compose.ui.geometry.Offset(shift * 2400f - 1200f, 0f),
                    end = androidx.compose.ui.geometry.Offset(shift * 2400f - 600f, 600f),
                ),
            ),
        )
    }
}