package app.plasmatv.tv.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import androidx.compose.ui.platform.LocalFocusManager
import app.plasmatv.design.ContextMenuItem
import app.plasmatv.design.DangerDialog
import app.plasmatv.design.LocalFocusShell
import app.plasmatv.design.moveToNeighbour
import kotlinx.coroutines.launch
import app.plasmatv.design.PlasmaIcon
import app.plasmatv.design.WatchState
import app.plasmatv.design.contextMenu
import app.plasmatv.tv.R
import app.plasmatv.tv.data.history.episodeKey
import app.plasmatv.tv.ui.profile.rememberProfileText

/** Actions of the title context menu (18-design-system.md 8.15), in display order. */
enum class TitleAction(@StringRes val labelRes: Int, val icon: PlasmaIcon, val danger: Boolean = false) {
    CONTINUE(R.string.title_menu_continue, PlasmaIcon.Play),
    MARK_WATCHED(R.string.title_menu_mark_watched, PlasmaIcon.Check),
    UNMARK_WATCHED(R.string.title_menu_unmark_watched, PlasmaIcon.Close),
    OPEN(R.string.title_menu_open, PlasmaIcon.Open),
    FAVORITE(R.string.title_menu_favorite, PlasmaIcon.Bookmark),
    UNFAVORITE(R.string.title_menu_unfavorite, PlasmaIcon.Bookmark),
    REMOVE_FROM_HISTORY(R.string.title_menu_remove_from_history, PlasmaIcon.Delete, danger = true),
    RESET_PROGRESS(R.string.title_menu_reset_progress, PlasmaIcon.Delete, danger = true),
    REMOVE_FROM_ROW(R.string.title_menu_remove_from_row, PlasmaIcon.Delete, danger = true),
    RESET_WATCH_STATUS(R.string.title_menu_reset_watch_status, PlasmaIcon.Delete, danger = true),
}

/** List a card stands in: decides the history removal and which actions make the card disappear. */
enum class TitleList { DEFAULT, HISTORY, FAVORITES, CONTINUE }

/**
 * What the menu can do for one card. [watchKey]: movie or episode key a mark applies to (null:
 * nothing to mark, e.g. a series without a known episode). [favorite]: null when bookmarks are
 * unavailable for this card.
 */
data class TitleMenuContext(
    val watch: WatchState,
    val watchKey: String?,
    val favorite: Boolean?,
    val list: TitleList,
    val hasUpNext: Boolean = false,
    val canResetSeries: Boolean = false,
)

/** Menu lines for [ctx]; empty means «do not open the menu». */
fun titleActions(ctx: TitleMenuContext): List<TitleAction> = buildList {
    if (ctx.watch is WatchState.InProgress) add(TitleAction.CONTINUE)
    // Marks only for something already in the history (a started or watched movie/episode).
    if (ctx.watchKey != null && ctx.watch != WatchState.None) {
        add(if (ctx.watch is WatchState.Watched) TitleAction.UNMARK_WATCHED else TitleAction.MARK_WATCHED)
    }
    add(TitleAction.OPEN)
    when (ctx.favorite) {
        true -> add(TitleAction.UNFAVORITE)
        false -> add(TitleAction.FAVORITE)
        null -> Unit
    }
    when {
        ctx.list == TitleList.HISTORY -> add(TitleAction.REMOVE_FROM_HISTORY)
        ctx.watch is WatchState.InProgress -> add(TitleAction.RESET_PROGRESS)
        ctx.list == TitleList.CONTINUE && ctx.hasUpNext -> add(TitleAction.REMOVE_FROM_ROW)
    }
    if (ctx.canResetSeries) add(TitleAction.RESET_WATCH_STATUS)
}

/** True when [action] takes the card out of [list]: focus moves to a neighbour before it goes. */
fun removesCard(action: TitleAction, list: TitleList, mediaType: MediaType = MediaType.MOVIE): Boolean = when (action) {
    TitleAction.REMOVE_FROM_HISTORY -> true
    TitleAction.UNFAVORITE -> list == TitleList.FAVORITES
    TitleAction.MARK_WATCHED -> list == TitleList.CONTINUE && mediaType == MediaType.MOVIE
    TitleAction.RESET_PROGRESS, TitleAction.REMOVE_FROM_ROW -> list == TitleList.CONTINUE
    else -> false
}

/**
 * Key a «watched» mark applies to: the movie itself, or the episode of the series viewing
 * ([episode] from the history, else the episode of an in-progress state). Null for a series without one.
 */
fun watchKeyOf(id: MediaId, watch: WatchState, episode: EpisodeRef? = null): String? = when {
    id.type == MediaType.MOVIE -> id.key
    episode != null -> episodeKey(episode)
    watch is WatchState.InProgress && watch.episode != null ->
        runCatching { episodeKey(EpisodeRef(id, watch.episode!!.season, watch.episode!!.episode)) }.getOrNull()
    else -> null
}

/** App actions behind the menu, provided once by the shell. */
class TitleMenuActions(
    val open: (MediaId) -> Unit,
    val resume: (MediaId) -> Unit,
    val toggleFavorite: (MediaSummary) -> Unit,
    val setWatched: (key: String, watched: Boolean) -> Unit,
    val favorites: Set<String>,
    val removeProgress: (MediaId) -> Unit,
    val resetSeries: (MediaId) -> Unit,
    val seriesWithViewing: Set<MediaId>,
)

val LocalTitleMenu = staticCompositionLocalOf<TitleMenuActions?> { null }

/**
 * Long OK menu of a title card — the one way every screen attaches it. [watch] defaults to the
 * card status from the history; [episode] is the history's episode (История); [onRemove] performs
 * the history removal on the History screen.
 */
fun Modifier.titleMenu(item: MediaSummary, list: TitleList = TitleList.DEFAULT, episode: EpisodeRef? = null,
                       watch: WatchState? = null, onRemove: (() -> Unit)? = null,
                       hasUpNext: Boolean = false): Modifier = composed {
    val actions = LocalTitleMenu.current ?: return@composed this
    val text = rememberProfileText()
    val state = watch ?: LocalWatchStates.current[item.id.key] ?: WatchState.None
    val ctx = TitleMenuContext(state, watchKeyOf(item.id, state, episode), item.id.key in actions.favorites,
        if (onRemove != null || list != TitleList.HISTORY) list else TitleList.DEFAULT,
        hasUpNext = hasUpNext, canResetSeries = item.id in actions.seriesWithViewing)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val shell = LocalFocusShell.current
    var confirming by remember(item.id) { mutableStateOf(false) }
    if (confirming) {
        DangerDialog(
            title = text(R.string.title_menu_reset_watch_title, item.title),
            body = text(R.string.title_menu_reset_watch_body),
            confirm = text(R.string.title_menu_reset_watch_status),
            cancel = text(R.string.history_clear_cancel),
            onCancel = { confirming = false },
            onConfirm = {
                confirming = false
                scope.launch {
                    if (ctx.list == TitleList.CONTINUE || ctx.list == TitleList.HISTORY) {
                        withFrameNanos { }
                        shell.moveToNeighbour(focus)
                    }
                    actions.resetSeries(item.id)
                }
            },
        )
    }
    contextMenu(item.title) {
        titleActions(ctx).map { action ->
            ContextMenuItem(text(action.labelRes), action.icon, action.danger, removesCard(action, ctx.list, item.id.type)) {
                when (action) {
                    TitleAction.CONTINUE -> actions.resume(item.id)
                    TitleAction.OPEN -> actions.open(item.id)
                    TitleAction.FAVORITE, TitleAction.UNFAVORITE -> actions.toggleFavorite(item)
                    TitleAction.MARK_WATCHED -> ctx.watchKey?.let { actions.setWatched(it, true) }
                    TitleAction.UNMARK_WATCHED -> ctx.watchKey?.let { actions.setWatched(it, false) }
                    TitleAction.REMOVE_FROM_HISTORY -> onRemove?.invoke()
                    TitleAction.RESET_PROGRESS, TitleAction.REMOVE_FROM_ROW -> actions.removeProgress(item.id)
                    TitleAction.RESET_WATCH_STATUS -> confirming = true
                }
            }
        }
    }
}
