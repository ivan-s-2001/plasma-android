package app.plasmatv.tv.ui.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.plasmatv.core.model.source.*
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.design.*
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.SourcesViewModel
import app.plasmatv.tv.ui.UserMessage

@Composable
internal fun SearchSourceSheet(
    servers: List<SearchServer>,
    runtime: SearchRuntimeState,
    selectedId: String,
    onDismiss: () -> Unit,
    includeAuto: Boolean = true,
    allowRemember: Boolean = true,
    width: Dp = PlasmaSize.SourceSheet,
    onSelect: (String, Boolean) -> Unit,
) {
    OptionSheet(rememberProfileText()(R.string.rel_source_title), onDismiss, width = width, bodySpacing = PlasmaSpace.x1) {
        SearchSourceOptions(servers, runtime, selectedId, includeAuto, allowRemember, onSelect)
    }
}

@Composable
internal fun SearchSourceOptions(
    servers: List<SearchServer>,
    runtime: SearchRuntimeState,
    selectedId: String,
    includeAuto: Boolean = true,
    allowRemember: Boolean = true,
    onSelect: (String, Boolean) -> Unit,
) {
    val text = rememberProfileText()
    var rememberAll by remember { mutableStateOf(false) }
    val selectionFocus = remember { FocusRequester() }
    val auto = SourcesViewModel.AUTO_SOURCE
    if (includeAuto) {
        val last = servers.firstOrNull { it.id == runtime.lastSuccessful }?.name
        OptionRow(text(R.string.rel_auto), last?.let { text(R.string.rel_source_auto_now, it) }, selectedId == auto,
            { onSelect(auto, rememberAll) }, if (selectedId == auto) Modifier.focusRequester(selectionFocus) else Modifier,
            compact = true)
    }
    servers.filter { it.enabled }.forEach { server ->
        val selected = selectedId == server.id.value
        OptionRow(server.name, null,
            selected, { onSelect(server.id.value, rememberAll) },
            if (selected) Modifier.focusRequester(selectionFocus) else Modifier, compact = true,
            trailing = { ServerStatusLine(runtime.servers[server.id]?.status ?: ServerStatus.Unknown) })
    }
    if (allowRemember) {
        SwitchRow(text(R.string.rel_remember), null, rememberAll, { rememberAll = it })
    }
    if ((includeAuto && selectedId == auto) || servers.any { it.enabled && it.id.value == selectedId }) {
        LaunchedEffect(selectedId) { withFrameNanos { }; selectionFocus.requestFocus() }
    }
}

internal fun ServerStatus.label(text: UiText): String = when (this) {
    ServerStatus.Unknown -> text(R.string.rel_st_unknown)
    is ServerStatus.Ok -> text(R.string.rel_st_ok, ms.toInt())
    is ServerStatus.Slow -> text(R.string.rel_st_slow, ms.toInt())
    ServerStatus.Down -> text(R.string.rel_st_down)
    ServerStatus.WrongKey -> text(R.string.rel_st_wrong_key)
    is ServerStatus.RateLimited -> {
        val remaining = (untilMs - System.currentTimeMillis()).coerceAtLeast(0L)
        text(R.string.rel_st_rate, ((remaining + 59_999) / 60_000).toInt())
    }
    ServerStatus.Off -> text(R.string.rel_st_off)
    ServerStatus.Checking -> text(R.string.rel_st_checking)
}

internal fun SearchState.Trying.searchProgress(text: UiText): String {
    val failed = failedBefore.lastOrNull()?.server?.name
    return if (failed == null) text(R.string.rel_progress_first, server.name, index, total)
    else text(R.string.rel_progress_next, failed, server.name, index, total)
}

@Composable
internal fun ServerStatusLine(status: ServerStatus, modifier: Modifier = Modifier) {
    val (icon, color) = when (status) {
        ServerStatus.Unknown -> PlasmaIcon.SearchUnknown to PlasmaColors.TextTertiary
        is ServerStatus.Ok -> PlasmaIcon.Check to PlasmaColors.Success
        is ServerStatus.Slow -> PlasmaIcon.SearchSlow to PlasmaColors.Warning
        ServerStatus.Down -> PlasmaIcon.Close to PlasmaColors.Danger
        ServerStatus.WrongKey -> PlasmaIcon.SearchKey to PlasmaColors.Danger
        is ServerStatus.RateLimited -> PlasmaIcon.SearchLimit to PlasmaColors.Warning
        ServerStatus.Off -> PlasmaIcon.SearchOff to PlasmaColors.TextTertiary
        ServerStatus.Checking -> PlasmaIcon.Sync to PlasmaColors.PlasmaText
    }
    val focused = LocalContentColor.current == PlasmaColors.OnFocus
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1), verticalAlignment = Alignment.CenterVertically) {
        PlasmaIconImage(icon, size = PlasmaSize.WatchRing, tint = if (focused) PlasmaColors.OnFocus else color)
        Text(status.label(rememberProfileText()), style = MaterialTheme.typography.bodySmall,
            color = when {
                focused -> PlasmaColors.OnFocus
                status is ServerStatus.Ok -> PlasmaColors.TextSecondary
                else -> color
            })
    }
}

/** Where the banner of the search goes (A59-P1 L2): never in the results flow, so the rows never move when it comes or goes. */
internal enum class NoticePlacement { None, Overlay }

/**
 * A search being asked (the first server or a fallback one) sits above the skeleton list during loading: there are no rows yet.
 * The answer of a fallback server is carried by the header (see [releaseHeaderLine]), not by a band above the list.
 * [results] already showing rows means nothing to show. [fallbackShown] is kept for the callers' symmetry only.
 */
@Suppress("UNUSED_PARAMETER")
internal fun searchNoticePlacement(search: SearchState?, results: LoadState<*>, fallbackShown: Boolean): NoticePlacement =
    if (search is SearchState.Trying && results == LoadState.Loading) NoticePlacement.Overlay else NoticePlacement.None

/** The words of [releaseHeaderLine] in the language of the screen. */
internal class ReleaseHeaderText(
    val found: (count: Int, server: String, elapsedMs: Long) -> String,
    val cached: (count: Int) -> String,
    val failed: (server: String) -> String,
)

/** Longest server name the header of «Раздачи» spells out; a user server may be named by any length (A59-P1-FIX-2). */
internal const val SERVER_NAME_MAX = 24

/** [name] for the header and its chips: a long name ends with «…», so it cannot take the room of the lines next to it. */
internal fun clipServerName(name: String, max: Int = SERVER_NAME_MAX): String =
    if (name.length <= max) name else name.take(max - 1).trimEnd() + "…"

/** The second line of the header of «Раздачи»: the answer, with the server that did not answer; `null` until there is one. */
internal fun releaseHeaderLine(results: SearchState.Results?, cached: Int?, text: ReleaseHeaderText): String? = when {
    // The server that did not answer goes first: next to the chips the line has room for its start only, and the change of
    // the server is what the owner of the list must read (A59-P1-FIX-2).
    results != null -> results.replaced?.let { text.failed(clipServerName(it.server.name)) + " · " }.orEmpty() +
        text.found(results.items.size, clipServerName(results.server.name), results.elapsedMs)
    cached != null -> text.cached(cached)
    else -> null
}

@Composable
internal fun SearchNotice(
    title: String,
    detail: String?,
    count: String?,
    icon: PlasmaIcon,
    action: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    actionModifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(PlasmaShape.Md)
    Row(modifier.fillMaxWidth().heightIn(min = PlasmaSize.NoticeRow).background(PlasmaColors.Surface1, shape)
        .border(PlasmaSize.MenuBorder, PlasmaColors.Surface3, shape)
        .padding(start = PlasmaSpace.x3, end = PlasmaSpace.SmallGap),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), verticalAlignment = Alignment.CenterVertically) {
        PlasmaIconImage(icon, size = PlasmaSize.RailIcon, tint = PlasmaColors.Warning)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = PlasmaColors.TextSecondary)
        }
        if (count != null) Text(count, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary, maxLines = 1)
        OutlinedButton(onAction, modifier = actionModifier, height = PlasmaSize.NoticeButton) {
            Text(action, style = MaterialTheme.typography.labelLarge)
        }
    }
}

// The state icon of a search failure is the magnifier (state-releases-error.html, 8.14).
internal fun SearchState?.failureMessage(text: UiText): UserMessage? = when (this) {
    is SearchState.PinnedFailed -> UserMessage(
        if (failure.reason == SearchFailureReason.WrongKey) text(R.string.rel_fail_key) else text(R.string.rel_fail_pinned),
        true, text(R.string.rel_fail_title_server, server.name),
        if (!server.isBuiltin && failure.reason == SearchFailureReason.WrongKey) StateTone.Own else StateTone.External,
        text(R.string.rel_search_settings), icon = PlasmaIcon.Find,
    )
    is SearchState.AllFailed -> {
        val summary = failures.groupingBy { it.reason }.eachCount().map { (reason, count) ->
            when (reason) {
                SearchFailureReason.Disabled -> text(R.string.rel_fail_disabled, count)
                SearchFailureReason.Paused, is SearchFailureReason.RateLimited -> text(R.string.rel_fail_wait, count)
                SearchFailureReason.WrongKey -> text(R.string.rel_fail_wrong_key, failures.filter { it.reason == reason }.joinToString { "«${it.server.name}»" })
                else -> text(R.string.rel_fail_noanswer, count)
            }
        }
        UserMessage(text(R.string.rel_fail_none) + if (summary.isEmpty()) "" else " " + summary.joinToString(", ") + ".",
            true, text(R.string.rel_fail_title_all), StateTone.External, text(R.string.rel_search_settings), icon = PlasmaIcon.Find)
    }
    is SearchState.Offline -> UserMessage(
        ownTried?.let { text(R.string.rel_fail_own, it.server.name) } ?: text(R.string.rel_fail_check),
        true, text(R.string.rel_fail_offline), StateTone.External, text(R.string.rel_search_settings), offline = true,
        icon = PlasmaIcon.Find,
    )
    else -> null
}
