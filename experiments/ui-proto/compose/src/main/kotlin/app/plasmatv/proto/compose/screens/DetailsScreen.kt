package app.plasmatv.proto.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.plasmatv.proto.compose.ProtoAppState
import app.plasmatv.proto.compose.ProtoColors
import app.plasmatv.proto.compose.ProtoLog
import app.plasmatv.proto.compose.ProtoMotion
import app.plasmatv.proto.compose.ProtoScrim
import app.plasmatv.proto.compose.ProtoSize
import app.plasmatv.proto.compose.ProtoSpace
import app.plasmatv.proto.compose.resolveUrl
import coil3.compose.AsyncImage

/**
 * Details (CONTRACT §3.2): полноэкранный фон со скримом, название, год, рейтинг,
 * полное описание; кнопки «Смотреть», «Трейлер», «В избранное», фокус стартует
 * на «Смотреть»; READY details <itemId> после отрисовки экрана (CONTRACT §4).
 *
 * CONTRACT §3 «Visual effects are mandatory» (макет details-movie.html):
 * backdrop прижат к правому краю (1360×1080px → 680dp × весь экран), левый
 * горизонтальный скрим (как на главной), вертикальный скрим (00 до 280dp → bg
 * к 540dp), виньетка рельса, тень и масштаб 1.04 фокусной кнопки.
 */
@Composable
fun DetailsScreen(state: ProtoAppState) {
    val item = state.detailsItem ?: return
    val requesters = remember {
        Array(ProtoAppState.DETAILS_BUTTON_COUNT) { androidx.compose.ui.focus.FocusRequester() }
    }

    // CONTRACT §3.2: фокус стартует на «Смотреть»; защита от незакомментированных
    // контролов (исполнитель §7: requestFocus в runCatching с повторами).
    LaunchedEffect(item.id) {
        var attempts = 0
        while (attempts < 30) {
            if (runCatching { requesters[0].requestFocus() }.getOrDefault(false)) break
            withFrameNanos { }
            attempts++
        }
    }
    // READY details <itemId> (CONTRACT §4) — после отрисовки экрана.
    LaunchedEffect(item.id) { withFrameNanos { ProtoLog.readyDetails(item.id) } }

    Box(Modifier.fillMaxSize()) {
        // CONTRACT §3: backdrop FULL-BLEED — прижат к правому краю, 680dp × весь
        // экран (макет: left 560px, width 1360px, height 1080px).
        AsyncImage(
            model = resolveUrl(state.baseUrl, item.backdrop),
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .width(ProtoSize.DetailsBackdropWidth)
                .fillMaxHeight(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        // Левый горизонтальный скрим — макет details-movie.html: тот же градиент,
        // что и на главной (90deg #0A0A0F 0px, EB 760px, 99 1180px, 00 1600px).
        Box(
            Modifier
                .align(Alignment.TopStart)
                .width(ProtoSize.ScrimHWidth)
                .fillMaxHeight()
                .background(
                    Brush.horizontalGradient(
                        0f to ProtoScrim.H0,
                        0.475f to ProtoScrim.H760,
                        0.7375f to ProtoScrim.H1180,
                        1f to ProtoScrim.H1600,
                    ),
                ),
        )
        // Вертикальный скрим: макет 180deg #0A0A0F00 560px → #0A0A0F 1080px
        // → в dp прозрачный до 280, bg к 540 (весь экран).
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0.5185f to Color.Transparent,
                    1f to ProtoColors.Bg,
                ),
            ),
        )
        // Виньетка рельса — макет details-movie.html (z4, над контентом).
        Box(
            Modifier
                .align(Alignment.TopStart)
                .width(ProtoSize.RailScrimWidth)
                .fillMaxHeight()
                .background(
                    Brush.horizontalGradient(
                        0f to ProtoScrim.Rail0,
                        0.4231f to ProtoScrim.Rail110,
                        1f to ProtoScrim.Rail260,
                    ),
                ),
        )
        Column(
            Modifier.fillMaxSize().padding(
                start = ProtoSpace.ContentStart,
                top = ProtoSpace.SafeTop,
                end = ProtoSpace.SafeEnd,
            ),
        ) {
            Text(
                item.title,
                color = ProtoColors.TextPrimary,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
            )
            Spacer(Modifier.height(ProtoSpace.x2))
            Text(
                "${item.year} · рейтинг ${item.rating}",
                color = ProtoColors.TextSecondary,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(ProtoSpace.x4))
            // CONTRACT §3.2: полное описание.
            Text(
                item.overview,
                color = ProtoColors.TextTertiary,
                fontSize = 14.sp,
                maxLines = 6,
            )
            Spacer(Modifier.height(ProtoSpace.x6))
            Row(horizontalArrangement = Arrangement.spacedBy(ProtoSpace.x4)) {
                DetailsButton(
                    label = "Смотреть",
                    index = 0,
                    state = state,
                    requester = requesters[0],
                    primary = true,
                    onClick = { state.openPlayer() },
                )
                DetailsButton(
                    label = "Трейлер",
                    index = 1,
                    state = state,
                    requester = requesters[1],
                    primary = false,
                    onClick = { state.detailsFocus = 1 },
                )
                DetailsButton(
                    label = "В избранное",
                    index = 2,
                    state = state,
                    requester = requesters[2],
                    primary = false,
                    onClick = { state.detailsFocus = 2 },
                )
            }
        }
    }
}

@Composable
private fun DetailsButton(
    label: String,
    index: Int,
    state: ProtoAppState,
    requester: androidx.compose.ui.focus.FocusRequester,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val focused = state.detailsFocus == index
    Box(
        modifier = Modifier
            .height(ProtoSize.Button)
            .clip(RoundedCornerShape(ProtoSize.CardRadius))
            // onFocusChanged до фокус-цели в цепочке (см. HomeScreen).
            .onFocusChanged { fs -> if (fs.isFocused) state.detailsFocus = index }
            .focusRequester(requester)
            .focusable()
            .clickable {
                state.detailsFocus = index
                onClick()
            }
            // CONTRACT §3: фокус кнопки — макет details-movie.html:
            // scale(1.04) + box-shadow 0 16px 48px rgba(0,0,0,.6).
            // Кольцо/тень — только на фокусе (border(0.dp) рисует волосяную линию).
            .graphicsLayer {
                if (focused) {
                    scaleX = ProtoMotion.DetailsFocusScale
                    scaleY = ProtoMotion.DetailsFocusScale
                }
            }
            .then(
                if (focused) {
                    Modifier
                        .shadow(
                            elevation = ProtoMotion.CardShadowElevation.dp,
                            shape = RoundedCornerShape(ProtoSize.CardRadius),
                            clip = false,
                            ambientColor = Color.Black.copy(alpha = 0.6f),
                            spotColor = Color.Black.copy(alpha = 0.6f),
                        )
                } else {
                    Modifier
                },
            )
            .background(
                if (primary) ProtoColors.Plasma
                else if (focused) ProtoColors.Surface3
                else ProtoColors.Surface2,
            )
            .then(
                if (focused) {
                    Modifier.border(ProtoSize.FocusRingWidth, ProtoColors.Focus, RoundedCornerShape(ProtoSize.CardRadius))
                } else {
                    Modifier
                },
            )
            .padding(horizontal = ProtoSpace.x5),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (primary) ProtoColors.Bg else ProtoColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = if (primary) FontWeight.Bold else FontWeight.Normal,
        )
    }
}