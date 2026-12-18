package app.plasmatv.tv.ui.navigation

import kotlinx.serialization.Serializable

/** Stable launch destination; internal episode/release switches never replace it. */
@Serializable
sealed interface PlayerOrigin {
    @Serializable data class Screen(val route: Route) : PlayerOrigin
    @Serializable data object Releases : PlayerOrigin
    @Serializable data object Files : PlayerOrigin
}
