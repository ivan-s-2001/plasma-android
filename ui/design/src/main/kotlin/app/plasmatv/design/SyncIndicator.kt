package app.plasmatv.design

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.util.Locale

/** Phase of the sync indicator in the rail (18-design-system.md 7.8): drawn under the logo, no focus, no shift of menu items. */
enum class SyncIndicatorPhase { Hidden, Syncing, Updated, Offline }

/**
 * Строка в языке профиля ([LocalUiLanguage]), а не системной локали: те же ресурсы `values`/`values-en`,
 * конфигурационный контекст — как [ProfileText] в `app-tv` (ProfileLanguage не меняет конфигурацию).
 */
@Composable
private fun profileString(id: Int): String {
    val language = LocalUiLanguage.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(language) {
        context.createConfigurationContext(Configuration(configuration).apply { setLocale(Locale.forLanguageTag(language)) })
            .getString(id)
    }
}

/**
 * Индикатор синхронизации в rail (18-design-system.md 7.8, макеты `sync-indicator-*.html`): под логотипом,
 * не получает фокус, не сдвигает пункты меню — зона под логотипом зарезервирована, индикатор появляется и
 * уходит внутри неё (`motionMedium`; «Меньше анимаций» — мгновенно). «Обновлено» и «Нет связи с облаком»
 * показываются только после видимой «Синхронизации…» — фазы решает `SyncIndicatorController` (app-tv).
 * [animate] — дуга вращается только на лёгких экранах (6.1 п. 6): на главной, каталоге, карточке и раздачах — статичная.
 */
@Composable
fun SyncIndicator(phase: SyncIndicatorPhase, expanded: Boolean, animate: Boolean, modifier: Modifier = Modifier) {
    val reduced = LocalReducedMotion.current
    Box(modifier.height(PlasmaSize.SyncIndicatorZone)) {
        AnimatedVisibility(visible = phase != SyncIndicatorPhase.Hidden,
            enter = fadeIn(tween(if (reduced) 0 else PlasmaMotion.Medium)),
            exit = fadeOut(tween(if (reduced) 0 else PlasmaMotion.Medium))) {
            SyncIndicatorContent(phase, expanded, animate)
        }
    }
}

@Composable
private fun SyncIndicatorContent(phase: SyncIndicatorPhase, expanded: Boolean, animate: Boolean) {
    val text = when (phase) {
        SyncIndicatorPhase.Syncing -> profileString(R.string.sync_indicator_syncing)
        SyncIndicatorPhase.Updated -> profileString(R.string.sync_indicator_updated)
        SyncIndicatorPhase.Offline -> profileString(R.string.sync_indicator_offline)
        SyncIndicatorPhase.Hidden -> null
    } ?: return
    val icon = when (phase) {
        SyncIndicatorPhase.Updated -> PlasmaIcon.Check
        SyncIndicatorPhase.Offline -> PlasmaIcon.CloudOff
        else -> null
    }
    val tint = when (phase) {
        SyncIndicatorPhase.Updated -> PlasmaColors.Success
        SyncIndicatorPhase.Offline -> PlasmaColors.TextTertiary
        else -> PlasmaColors.Plasma
    }
    val textColor = if (phase == SyncIndicatorPhase.Updated) PlasmaColors.TextPrimary else PlasmaColors.TextSecondary
    if (expanded) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) PlasmaIconImage(icon, size = PlasmaSize.SyncIndicatorSpinnerSmall, tint = tint)
            else WaitingSpinner(spinning = animate, size = PlasmaSize.SyncIndicatorSpinnerSmall)
            Spacer(Modifier.width(PlasmaSpace.SmallGap))
            Text(text, style = MaterialTheme.typography.labelSmall, color = textColor,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (icon != null) PlasmaIconImage(icon, size = PlasmaSize.SyncIndicatorMark, tint = tint)
            else WaitingSpinner(spinning = animate, size = PlasmaSize.SyncIndicatorSpinner)
        }
    }
}

/**
 * Блок «Обновляем данные…» (18-design-system.md 7.8, `sync-indicator-home.html`): пока данные «догоняем»
 * (SyncFreshness.CatchingUp), секция, вычисляемая из истории, показывает блок фиксированной высоты вместо
 * контента — ряды ниже не прыгают; навигация вокруг работает.
 * [caption] — причина обновления («Учитываем просмотры с других устройств» / «Подбираем рекомендации по вашей истории»);
 * [animated] — дуга вращается, пока идёт обмен (исключение из 6.1 п. 6, решение владельца 2026-12-16); [height] — высота заменяемого контента;
 * [focusable] — блок принимает фокус как ряд (рамка фокуса, OK ничего не делает): в ленте, которая держит
 * фокусный ряд на месте, нефокусируемый блок проматывается и виден только краем (решение владельца 2026-12-16).
 */
@Composable
fun SyncAwareSection(
    catchingUp: Boolean,
    caption: String,
    modifier: Modifier = Modifier,
    animated: Boolean = false,
    height: Dp = PlasmaSize.SyncAwareBlock,
    focusable: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (catchingUp) {
        val shape = RoundedCornerShape(PlasmaShape.Md)
        Column(
            modifier.fillMaxWidth().height(height)
                .then(if (focusable) Modifier.plasmaFocus(shape, scale = 1f).focusable() else Modifier)
                .background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Md))
                .border(PlasmaSize.MenuBorder, PlasmaColors.Surface3, RoundedCornerShape(PlasmaShape.Md)),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WaitingSpinner(spinning = animated)
                Spacer(Modifier.width(PlasmaSpace.x2))
                Text(profileString(R.string.sync_section_updating),
                    style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextPrimary)
            }
            Spacer(Modifier.height(PlasmaSpace.SmallGap))
            Text(caption, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
        }
    } else content()
}