package app.plasmatv.proto.compose

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.media3.exoplayer.ExoPlayer

enum class Screen { HOME, DETAILS, PLAYER }

enum class ProtoKey { LEFT, RIGHT, UP, DOWN, ENTER, BACK }

/**
 * Состояние прототипа и маршрутизация клавиш D-pad (CONTRACT §3).
 * Все клавиши обрабатываются вручную (MainActivity.dispatchKeyEvent),
 * фокус карточек — реальный Compose-фокус через focusRequester.
 */
class ProtoAppState(val baseUrl: String) {
    companion object {
        const val ROW_COUNT = 8
        const val COL_COUNT = 40
        const val MENU_COUNT = 6
        const val DETAILS_BUTTON_COUNT = 3
        const val PLAYER_FOCUS_COUNT = 5
    }

    var rows: List<FixtureRow>? by mutableStateOf(null)
    var loadError: String? by mutableStateOf(null)
    var screen: Screen by mutableStateOf(Screen.HOME)
    var detailsItem: FixtureItem? by mutableStateOf(null)
    var detailsFocus: Int by mutableStateOf(0)
    var playerFocus: Int by mutableStateOf(0)
    var playing: Boolean by mutableStateOf(true)
    var tracksOpen: Boolean by mutableStateOf(false)
    var overlayVisible: Boolean by mutableStateOf(false)
    var player: ExoPlayer? by mutableStateOf(null)
    var positionMs: Long by mutableStateOf(0L)
    var durationMs: Long by mutableStateOf(0L)

    // Навигация дома: фокус (строка, колонка), меню рельса, запоминание колонки на строку.
    var focusRow: Int by mutableStateOf(0)
    var focusCol: Int by mutableStateOf(0)
    var menuOpen: Boolean by mutableStateOf(false)
    var menuIndex: Int by mutableStateOf(0)
    var focusedItemId: String? by mutableStateOf(null)
    val rememberedColumns = IntArray(ROW_COUNT)

    fun currentItem(): FixtureItem? =
        rows?.getOrNull(focusRow)?.items?.getOrNull(focusCol)

    fun openDetails(item: FixtureItem) {
        detailsItem = item
        detailsFocus = 0
        screen = Screen.DETAILS
    }

    /**
     * tsx-флейвор (8.2 п.2): фокус живёт в Compose-зоне, OK приходит с ID
     * реально сфокусированной карточки (реестр TsxFocusRegistry).
     */
    fun openById(id: String) {
        rows?.forEach { row -> row.items.firstOrNull { it.id == id }?.let(::openDetails) }
    }

    fun openPlayer() {
        playing = true
        tracksOpen = false
        playerFocus = 0
        overlayVisible = true
        screen = Screen.PLAYER
    }

    fun handleKey(key: ProtoKey): Boolean {
        when (screen) {
            Screen.HOME -> homeKey(key)
            Screen.DETAILS -> detailsKey(key)
            Screen.PLAYER -> playerKey(key)
        }
        return true
    }

    private fun homeKey(key: ProtoKey) {
        when (key) {
            ProtoKey.LEFT -> if (menuOpen) {
                // В меню горизонтальные клавиши ничего не делают (как в веб-прототипе).
            } else if (focusCol == 0) {
                // CONTRACT §3.1: Left с колонки 0 входит в меню.
                menuOpen = true
                menuIndex = 0
            } else {
                focusCol -= 1
                rememberedColumns[focusRow] = focusCol
            }
            ProtoKey.RIGHT -> if (!menuOpen && focusCol < COL_COUNT - 1) {
                focusCol += 1
                rememberedColumns[focusRow] = focusCol
            }
            ProtoKey.UP -> if (menuOpen) {
                menuIndex = (menuIndex - 1).coerceIn(0, MENU_COUNT - 1)
            } else {
                moveVertical(-1)
            }
            ProtoKey.DOWN -> if (menuOpen) {
                menuIndex = (menuIndex + 1).coerceIn(0, MENU_COUNT - 1)
            } else {
                moveVertical(1)
            }
            ProtoKey.ENTER -> if (menuOpen) {
                menuOpen = false
            } else {
                currentItem()?.let(::openDetails)
            }
            ProtoKey.BACK -> if (menuOpen) {
                menuOpen = false
            } else {
                // Как в веб-прототипе: на главной без меню — выход из приложения.
                exit()
            }
        }
    }

    private fun moveVertical(dir: Int) {
        rememberedColumns[focusRow] = focusCol
        focusRow = (focusRow + dir).coerceIn(0, ROW_COUNT - 1)
        // CONTRACT §3.1: каждая строка запоминает свою последнюю колонку.
        focusCol = rememberedColumns[focusRow]
    }

    private fun detailsKey(key: ProtoKey) {
        val item = detailsItem ?: return
        when (key) {
            ProtoKey.LEFT -> detailsFocus = (detailsFocus - 1).coerceIn(0, DETAILS_BUTTON_COUNT - 1)
            ProtoKey.RIGHT -> detailsFocus = (detailsFocus + 1).coerceIn(0, DETAILS_BUTTON_COUNT - 1)
            ProtoKey.ENTER -> if (detailsFocus == 0) openPlayer()
            ProtoKey.BACK -> {
                ProtoLog.backHome(item.id)
                screen = Screen.HOME
            }
            else -> Unit
        }
    }

    private fun playerKey(key: ProtoKey) {
        // CONTRACT §3.3: любая клавиша показывает оверлей; скрытие — через 4 с простоя.
        showOverlay()
        when (key) {
            ProtoKey.ENTER -> if (playerFocus == 4) {
                tracksOpen = !tracksOpen
            } else {
                playing = !playing
                player?.playWhenReady = playing
            }
            ProtoKey.LEFT -> if (playerFocus == 0) {
                seekBy(-ProtoMotion.SeekStepMs)
            } else {
                playerFocus = (playerFocus - 1).coerceIn(0, PLAYER_FOCUS_COUNT - 1)
            }
            ProtoKey.RIGHT -> if (playerFocus == 0) {
                seekBy(ProtoMotion.SeekStepMs)
            } else {
                playerFocus = (playerFocus + 1).coerceIn(0, PLAYER_FOCUS_COUNT - 1)
            }
            ProtoKey.UP -> playerFocus = (playerFocus - 1).coerceIn(0, PLAYER_FOCUS_COUNT - 1)
            ProtoKey.DOWN -> playerFocus = (playerFocus + 1).coerceIn(0, PLAYER_FOCUS_COUNT - 1)
            ProtoKey.BACK -> {
                // CONTRACT §3.3: Back закрывает плеер, фокус на «Смотреть».
                detailsFocus = 0
                screen = Screen.DETAILS
            }
        }
    }

    fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val duration = p.duration
        if (duration < 0) return
        val target = (p.currentPosition + deltaMs).coerceIn(0L, duration)
        p.seekTo(target)
    }

    /** Колбэк установки таймера скрытия оверлея (владелец — MainActivity). */
    var onOverlayShown: (() -> Unit)? = null

    private fun showOverlay() {
        overlayVisible = true
        onOverlayShown?.invoke()
    }

    /** Exit-колбэк (владелец — MainActivity). */
    var onExit: (() -> Unit)? = null

    private fun exit() = onExit?.invoke()
}