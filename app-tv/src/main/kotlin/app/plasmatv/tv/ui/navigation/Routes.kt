package app.plasmatv.tv.ui.navigation

import androidx.navigation3.runtime.NavKey
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import kotlinx.serialization.Serializable

/**
 * Every screen is addressed by a typed route, like a link (docs/25-navigation.md). The back stack
 * is a plain list of these values; it survives process death because each route is serializable.
 * Routes carry only stable IDs, never loaded data.
 */
@Serializable
sealed interface Route : NavKey

/** Sections of the menu. Their order is the menu order; [Home] is always the bottom of the stack. */
@Serializable
sealed interface Section : Route { val id: String }

@Serializable data object Home : Section { override val id = "home" }
@Serializable data object Catalog : Section { override val id = "catalog" }
@Serializable data object Search : Section { override val id = "search" }
@Serializable data object Favorites : Section { override val id = "favorites" }
@Serializable data object History : Section { override val id = "history" }
@Serializable data object Settings : Section { override val id = "settings" }

/**
 * Film or series card. [mediaKey] is [MediaId.key]. [fromLauncher]: a link that started the app
 * opened it, so no app screen is below and Back leaves the app (see [Navigator.openFromLink]).
 */
@Serializable
data class Details(val mediaKey: String, val fromLauncher: Boolean = false) : Route {
    constructor(id: MediaId) : this(id.key)
}

/**
 * Releases for a title. [resume]: continue the remembered file/position. [season]/[episode]:
 * preferred episode chosen on the card; both are -1 when none. [auto]: «Смотреть» — play the
 * release picked by the card's preferences (18-design-system.md 8.10), the list only on request.
 * [fromStart] bypasses a saved position for «Смотреть снова».
 * [next]: the next/new episode from «Продолжить просмотр»: the release of the previous episode is tried first.
 */
@Serializable
data class Sources(val mediaKey: String, val resume: Boolean = false, val season: Int = -1, val episode: Int = -1,
                   val auto: Boolean = false, val next: Boolean = false, val fromStart: Boolean = false,
                   val playerOrigin: PlayerOrigin = PlayerOrigin.Releases,
                   val releaseId: String? = null, val sourceId: String? = null, val infoHash: String? = null,
                   val fileId: String? = null, val remoteOperationId: String? = null) : Route {
    constructor(id: MediaId, resume: Boolean = false) : this(id.key, resume)
    constructor(ref: EpisodeRef) : this(ref.series.key, false, ref.season, ref.episode)

    companion object {
        /** The next/new episode of «Продолжить просмотр» on Главная. */
        fun upNext(ref: EpisodeRef) = Sources(ref.series.key, false, ref.season, ref.episode, auto = true, next = true,
            playerOrigin = PlayerOrigin.Screen(Home))

        /** «Продолжить» on [from]: the «Продолжить просмотр» row, a card, a title menu or a history row. */
        fun resume(id: MediaId, from: Route) = Sources(id.key, resume = true, playerOrigin = PlayerOrigin.Screen(from))

        /** «Смотреть» on [card]: the auto pick returns to the card, a manual choice stays on the releases. */
        fun watch(card: Details, episode: EpisodeRef?, fromStart: Boolean = false, auto: Boolean = true) =
            Sources(card.mediaKey, false, episode?.season ?: -1, episode?.episode ?: -1, auto = auto, fromStart = fromStart,
                playerOrigin = if (auto) PlayerOrigin.Screen(card) else PlayerOrigin.Releases)
    }
}

/** Settings opened on one section, e.g. «Изменить предпочтения» → Воспроизведение. [section] is its name. */
@Serializable
data class SettingsAt(val section: String) : Route
