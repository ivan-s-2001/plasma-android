package app.plasmatv.tv.ui.navigation

import app.plasmatv.core.model.media.MediaId

/**
 * Links into the app (18-design-system.md, section 14; docs/25-navigation.md «Вход по ссылке»).
 * Pure Kotlin, so every case is unit-tested without Android.
 *
 * The only accepted form is `plasma://title/<MediaId.key>` with a registered TMDB or Kinopoisk key:
 * `plasma://title/tmdb:movie:157336`, `plasma://title/tmdb:tv:1399`. Any app may send such a link,
 * so it can only open a title card: no other action, no playback, no settings.
 */
object DeepLink {
    const val SCHEME = "plasma"
    const val TITLE_HOST = "title"

    /** Outcome of a link; [Invalid] never says why in a way that echoes the link back. */
    sealed interface Result {
        data class Title(val id: MediaId) : Result
        data object Invalid : Result
    }

    /** `plasma://title/tmdb:movie:1` for [id]; used by tests and by Watch Next later. */
    fun title(id: MediaId): String = "$SCHEME://$TITLE_HOST/${id.key}"

    fun parse(uri: String?): Result {
        val raw = uri?.trim().orEmpty()
        // Query and fragment are ignored: launchers may append tracking parameters, and nothing in them is used.
        val withoutExtras = raw.substringBefore('#').substringBefore('?')
        val schemeEnd = withoutExtras.indexOf("://")
        if (schemeEnd <= 0 || !withoutExtras.substring(0, schemeEnd).equals(SCHEME, ignoreCase = true)) return Result.Invalid
        val rest = withoutExtras.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        if (slash < 0 || !rest.substring(0, slash).equals(TITLE_HOST, ignoreCase = true)) return Result.Invalid
        // Exactly one path segment; a trailing slash is tolerated, more segments are not.
        val segment = rest.substring(slash + 1).removeSuffix("/").replace("%3A", ":").replace("%3a", ":")
        if (segment.isEmpty() || '/' in segment) return Result.Invalid
        val id = MediaId.parse(segment) ?: return Result.Invalid
        if (id.namespace !in setOf(MediaId.TMDB, MediaId.KINOPOISK)) return Result.Invalid
        val number = id.value.toLongOrNull() ?: return Result.Invalid
        if (number <= 0 || id.value != number.toString()) return Result.Invalid
        return Result.Title(id)
    }
}
