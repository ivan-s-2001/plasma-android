package app.plasmatv.tv.ui.components

import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.design.WatchWords
import java.util.Locale

/** "Фильм · Приключения, Драма · 2014" — only known parts, nothing invented. */
fun MediaSummary.metaLine(runtimeMinutes: Int? = null, movieLabel: String, seriesLabel: String, language: String): String = buildList {
    add(if (id.type == MediaType.MOVIE) movieLabel else seriesLabel)
    if (genres.isNotEmpty()) add(genres.take(2).joinToString(", "))
    runtimeMinutes?.let { add(formatRuntime(it, language)) }
    year?.let { add(it.toString()) }
}.joinToString(" · ")

/** «1 ч 21 мин» / «1 h 21 min». */
fun formatRuntime(minutes: Int, language: String = "ru-RU"): String = WatchWords.of(language).duration(minutes.toLong())

fun MediaSummary.ratingText(): String? = rating?.let { "${it.source} ${String.format(Locale.US, "%.1f", it.value)}" }

internal fun formatSize(bytes: Long?, text: app.plasmatv.tv.ui.profile.UiText): String {
    if (bytes == null || bytes <= 0) return text(app.plasmatv.tv.R.string.rel_size_unknown)
    val gb = bytes / 1_073_741_824.0
    return if (gb >= 1) text(app.plasmatv.tv.R.string.rel_size_gb, gb) else text(app.plasmatv.tv.R.string.rel_size_mb, bytes / 1_048_576.0)
}
