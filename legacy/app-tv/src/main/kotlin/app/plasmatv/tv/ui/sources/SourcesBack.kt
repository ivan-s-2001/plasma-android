package app.plasmatv.tv.ui.sources

import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.AutoRun
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.files.stepsBackToFiles
import app.plasmatv.tv.ui.navigation.Catalog
import app.plasmatv.tv.ui.navigation.Details
import app.plasmatv.tv.ui.navigation.Favorites
import app.plasmatv.tv.ui.navigation.History
import app.plasmatv.tv.ui.navigation.Home
import app.plasmatv.tv.ui.navigation.PlayerOrigin
import app.plasmatv.tv.ui.navigation.Search

/** How the stream on the releases screen was launched: by the route, then by the user's last choice here. */
data class PlayerLaunch(
    val requested: PlayerOrigin = PlayerOrigin.Releases,
    val fromFiles: Boolean = false,
    val pickedRelease: Boolean = false,
) {
    val origin: PlayerOrigin get() = when {
        fromFiles -> PlayerOrigin.Files
        pickedRelease -> PlayerOrigin.Releases
        else -> requested
    }
}

/** Where «Назад», «К раздачам» or a lost stream lead from the releases screen (docs/25-navigation.md). */
sealed interface SourcesBack {
    /** Leave the releases screen: the navigator pops it. */
    data object CloseScreen : SourcesBack
    /** One step back inside the screen, see [TorrentSelection.back]. */
    data object StepBack : SourcesBack
    /** The full release list of this screen. */
    data object ReleaseList : SourcesBack
    /** Release the stream and return to [origin]. */
    data class LeavePlayer(val origin: PlayerOrigin) : SourcesBack
}

/** «Назад» for the current state. [externalPlayer]: the stream is meant for another app, which keeps its own steps. */
fun sourcesBack(selection: TorrentSelectionState, auto: AutoRun?, externalPlayer: Boolean, launch: PlayerLaunch): SourcesBack =
    when {
        selection == TorrentSelectionState.Idle -> SourcesBack.CloseScreen
        // The «Смотреть» flow has no release list under its files: Back returns where it was started.
        selection is TorrentSelectionState.Files ->
            if (auto == null) SourcesBack.StepBack else SourcesBack.LeavePlayer(launch.requested)
        externalPlayer -> SourcesBack.StepBack
        else -> SourcesBack.LeavePlayer(launch.origin)
    }

/**
 * The «Смотреть» stream is gone without «Назад» (recreated activity, profile switch). The screen has
 * nothing to draw for it, so it must lead somewhere. A file list cannot be restored without a session.
 */
fun lostStream(externalPlayer: Boolean, launch: PlayerLaunch): SourcesBack = when {
    externalPlayer -> SourcesBack.CloseScreen
    launch.origin is PlayerOrigin.Screen -> SourcesBack.LeavePlayer(launch.origin)
    else -> SourcesBack.ReleaseList
}

/**
 * [files]: the list to keep on screen when the launch was made from it. [showAllSources]: leaves the
 * «Смотреть» flow; null outside it.
 */
internal fun SourcesBack.perform(
    selection: TorrentSelection,
    files: TorrentSelectionState.Files?,
    showAllSources: (() -> Unit)?,
    closeScreen: () -> Unit,
    leavePlayer: (PlayerOrigin) -> Unit,
) {
    when (this) {
        SourcesBack.CloseScreen -> closeScreen()
        SourcesBack.StepBack -> selection.back()
        SourcesBack.ReleaseList -> showAllSources?.invoke() ?: selection.clear()
        is SourcesBack.LeavePlayer -> {
            selection.exitPlayback(files.takeIf { origin == PlayerOrigin.Files })
            leavePlayer(origin)
        }
    }
}

/**
 * Whether exiting with [this] [PlayerOrigin] leaves the releases screen for another route, so the
 * releases list must stay hidden while the exit transition finishes.
 */
internal fun PlayerOrigin.leavesSourcesScreen(): Boolean = this is PlayerOrigin.Screen

/** Hint of the preparation splash: names the place «Назад» really leads to. */
internal fun cancelHint(selection: TorrentSelectionState, auto: AutoRun?, externalPlayer: Boolean, launch: PlayerLaunch, text: UiText): String {
    val target = when (val back = sourcesBack(selection, auto, externalPlayer, launch)) {
        is SourcesBack.LeavePlayer -> back.origin
        SourcesBack.CloseScreen -> launch.requested
        SourcesBack.ReleaseList -> PlayerOrigin.Releases
        SourcesBack.StepBack -> when {
            selection.stepsBackToFiles -> PlayerOrigin.Files
            // Without a release the «Смотреть» flow closes the screen.
            auto != null -> launch.requested
            else -> PlayerOrigin.Releases
        }
    }
    val place = when (target) {
        PlayerOrigin.Files -> text(R.string.rel_back_files)
        PlayerOrigin.Releases -> text(R.string.rel_back_releases)
        is PlayerOrigin.Screen -> when (target.route) {
            Home -> text(R.string.rel_back_home)
            is Details -> text(R.string.rel_back_card)
            Catalog -> text(R.string.rel_back_catalog)
            Search -> text(R.string.rel_back_search)
            Favorites -> text(R.string.rel_back_favorites)
            History -> text(R.string.rel_back_history)
            else -> text(R.string.rel_back_back)
        }
    }
    return text(R.string.rel_cancel_hint, place)
}
