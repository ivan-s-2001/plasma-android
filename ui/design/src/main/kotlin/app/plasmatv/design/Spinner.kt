package app.plasmatv.design

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke

/**
 * Спиннер ожидания (18-design-system.md 6, строка «Спиннер ожидания»): одна дуга 90° поверх кольца
 * `surface4`, дуга — `plasma`, размер и обводка — как у онбординга (`PlasmaOnboarding.Spinner`).
 * Показывается, только пока ожидание реально идёт; при известном сроке рядом — таймер текстом 1 Гц.
 * Эталон вида — кольцо поиска шага 4 онбординга; «Меньше анимаций» оставляет дугу статичной
 * (27-ui-performance). При `spinning = false` дуга статична без бесконечной анимации — для мест,
 * где постоянная анимация не оправдана своей ценой (вход по коду, сопряжение пульта).
 */
@Composable
fun WaitingSpinner(spinning: Boolean = true, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = PlasmaOnboarding.Spinner) {
    val turn = if (spinning && !LocalReducedMotion.current) rememberInfiniteTransition(label = "waiting-spinner")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(SPIN_MS, easing = LinearEasing), RepeatMode.Restart),
            label = "waiting-turn")
    else null
    Canvas(modifier.size(size)) {
        val stroke = Stroke(PlasmaOnboarding.SpinnerStroke.toPx(), cap = StrokeCap.Round)
        drawCircle(PlasmaColors.Surface4, radius = (size.toPx() - stroke.width) / 2, style = stroke)
        drawArc(PlasmaColors.Plasma, (turn?.value ?: 0f) - 90f, 90f, useCenter = false, style = stroke)
    }
}

private const val SPIN_MS = 900