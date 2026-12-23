package app.plasmatv.proto.compose.screens

import android.net.Uri
import android.view.ViewGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.plasmatv.proto.compose.ProtoAppState
import app.plasmatv.proto.compose.ProtoColors
import app.plasmatv.proto.compose.ProtoLog
import app.plasmatv.proto.compose.ProtoMotion
import app.plasmatv.proto.compose.ProtoScrim
import app.plasmatv.proto.compose.ProtoSize
import app.plasmatv.proto.compose.ProtoSpace
import app.plasmatv.proto.compose.R
import app.plasmatv.proto.compose.resolveUrl
import kotlinx.coroutines.delay

/**
 * Player (CONTRACT §3.3): видео — нативный SurfaceView через Media3 PlayerView
 * (useController=false); оверлей рисует рантайм прототипа (Compose) поверх видео.
 * READY player — после первого кадра экрана плеера (CONTRACT §4, как в веб-
 * прототипе: маркер после отрисовки, без ожидания готовности потока).
 */
@Composable
fun PlayerScreen(state: ProtoAppState) {
    val context = LocalContext.current
    val player = remember { ExoPlayer.Builder(context).build() }

    // Ресурс плеера принадлежит экрану: при уходе — остановка и освобождение
    // (проверка утечек CONTRACT §5.7: 20 циклов).
    DisposableEffect(player) {
        player.setMediaItem(MediaItem.fromUri(Uri.parse(resolveUrl(state.baseUrl, "video.mp4"))))
        player.prepare()
        player.playWhenReady = state.playing
        state.player = player
        player.addListener(object : Player.Listener {
            override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) {
                // Дебаг-маркер: не содержит точных строк CONTRACT §4.
                ProtoLog.debug("playerState=$playbackState playWhenReady=$playWhenReady")
            }
        })
        onDispose {
            state.player = null
            player.release()
        }
    }

    LaunchedEffect(Unit) { withFrameNanos { ProtoLog.readyPlayer() } }

    // Прогресс и время для оверлея (CONTRACT §3.3).
    LaunchedEffect(player) {
        while (true) {
            state.positionMs = player.currentPosition
            val duration = player.duration
            state.durationMs = if (duration < 0) 0L else duration
            delay(ProtoMotion.OverlayPollMs)
        }
    }

    Box(Modifier.fillMaxSize().background(ProtoColors.Video)) {
        AndroidView(
            factory = {
                // PlayerView: видео-поверхность по умолчанию — SurfaceView
                // (CONTRACT §3.3), useController=false — оверлей свой.
                // PlayerView — самодостаточный фокусируемый View: не даёт ему
                // забирать Android-фокус у ComposeView (иначе реальный
                // Compose-фокус на TV-эмуляторе не приземляется).
                PlayerView(context).apply {
                    useController = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
            },
            update = { it.setPlayer(player) },
            modifier = Modifier.fillMaxSize(),
        )
        PlayerOverlay(state)
    }
}

@Composable
private fun PlayerOverlay(state: ProtoAppState) {
    val overlayAlpha by animateFloatAsState(
        targetValue = if (state.overlayVisible) 1f else 0f,
        animationSpec = tween(200),
        label = "overlay-alpha",
    )
    Box(Modifier.fillMaxSize().alpha(overlayAlpha)) {
        // CONTRACT §3: верхний градиент с названием (макет player.html: 260px →
        // 130dp, #0A0A0FCC 0% → #0A0A0F00 100%).
        Box(
            Modifier.fillMaxWidth()
                .height(ProtoSize.PlayerTopShade)
                .background(
                    Brush.verticalGradient(
                        0f to ProtoScrim.PlayerTop,
                        1f to Color.Transparent,
                    ),
                ),
        )
        androidx.tv.material3.Text(
            state.detailsItem?.title ?: "",
            modifier = Modifier.align(Alignment.TopStart).padding(ProtoSpace.x6),
            color = ProtoColors.TextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        // CONTRACT §3: нижний градиент поверх видео (макет: 340px → 170dp,
        // 180deg #0A0A0F00 0% → #0A0A0FB3 60% → #0A0A0FE6 100%).
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(ProtoSize.PlayerBottomShade)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.6f to ProtoScrim.PlayerBottom60,
                        1f to ProtoScrim.PlayerBottomEnd,
                    ),
                ),
        )
        // CONTRACT §3.3: нижняя панель — прогресс, время, 4 кнопки (поверх нижнего градиента).
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(ProtoSpace.x6),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.tv.material3.Text(
                    formatMs(state.positionMs),
                    color = ProtoColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.size(ProtoSpace.x2))
                ProgressBox(state, Modifier.weight(1f))
                Spacer(Modifier.size(ProtoSpace.x2))
                androidx.tv.material3.Text(
                    formatMs(state.durationMs),
                    color = ProtoColors.TextSecondary,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(ProtoSpace.x2))
            Row(
                horizontalArrangement = Arrangement.spacedBy(ProtoSpace.x4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Порядок фокуса оверлея: прогресс (0), play/pause (1), −10 с (2),
                // +10 с (3), дорожки (4) — как в веб-прототипе.
                OverlayButton(state, 1, if (state.playing) R.drawable.ic_player_pause else R.drawable.ic_player_play, ProtoSize.PlayerPlayIcon, primary = true)
                OverlayButton(state, 2, R.drawable.ic_player_rewind10, ProtoSize.PlayerIcon)
                OverlayButton(state, 3, R.drawable.ic_player_forward10, ProtoSize.PlayerIcon)
                OverlayButton(state, 4, R.drawable.ic_player_tracks, ProtoSize.PlayerIcon)
            }
            if (state.tracksOpen) {
                // CONTRACT §3.3: панель дорожек — 2 фейковых дорожки.
                Spacer(Modifier.height(ProtoSpace.x2))
                androidx.tv.material3.Text("Дорожка 1 · Русская", color = ProtoColors.Plasma, fontSize = 13.sp)
                androidx.tv.material3.Text("Дорожка 2 · Английская", color = ProtoColors.TextSecondary, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ProgressBox(state: ProtoAppState, modifier: Modifier) {
    val fraction = if (state.durationMs > 0) {
        (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    Box(
        modifier
            .height(ProtoSize.Progress)
            .clip(RoundedCornerShape(ProtoSize.Progress))
            .background(ProtoColors.Surface4)
            // Кольцо фокуса — только при фокусе (border(0.dp) рисует волосяную линию).
            .then(
                if (state.playerFocus == 0) {
                    Modifier.border(2.dp, ProtoColors.Focus, RoundedCornerShape(ProtoSize.Progress))
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .background(ProtoColors.Plasma),
        )
    }
}

@Composable
private fun OverlayButton(
    state: ProtoAppState,
    index: Int,
    icon: Int,
    iconSize: androidx.compose.ui.unit.Dp,
    primary: Boolean = false,
) {
    val focused = state.playerFocus == index
    // CONTRACT §3: макет player.html — кнопка play всегда scale(1.08) + тень
    // 0 12px 32px rgba(0,0,0,.5) → elevation 8dp; фокус кнопок — scale(1.08).
    val emphasised = primary || focused
    Box(
        modifier = Modifier
            .size(ProtoSize.Button)
            .clip(CircleShape)
            .graphicsLayer {
                if (emphasised) {
                    scaleX = ProtoMotion.PlayerFocusScale
                    scaleY = ProtoMotion.PlayerFocusScale
                }
            }
            .then(
                if (emphasised) {
                    Modifier.shadow(
                        elevation = ProtoMotion.PlayerShadowElevation.dp,
                        shape = CircleShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.5f),
                        spotColor = Color.Black.copy(alpha = 0.5f),
                    )
                } else {
                    Modifier
                },
            )
            // Кольцо фокуса — только при фокусе (border(0.dp) рисует волосяную линию).
            .then(
                if (focused) {
                    Modifier.border(2.dp, ProtoColors.Focus, CircleShape)
                } else {
                    Modifier
                },
            )
            .background(if (emphasised) Color.White else Color.Transparent, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(iconSize),
            tint = if (emphasised) ProtoColors.Bg else ProtoColors.TextPrimary,
        )
    }
}

private fun formatMs(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}