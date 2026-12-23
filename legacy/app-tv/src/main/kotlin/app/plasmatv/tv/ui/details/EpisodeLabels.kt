package app.plasmatv.tv.ui.details

import app.plasmatv.tv.ui.components.formatRuntime
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun english(language: String) = language.startsWith("en", ignoreCase = true)

/** «15 янв. 2023» / «15 Jan 2023» (details-series.html). */
internal fun formatDay(date: LocalDate, language: String = "ru-RU"): String =
    DateTimeFormatter.ofPattern("d MMM yyyy", Locale.forLanguageTag(if (english(language)) "en" else "ru")).format(date)

/** «17 апреля 2011» / «April 17, 2011». */
internal fun premiereDate(date: LocalDate, language: String = "ru-RU"): String =
    if (english(language)) DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.forLanguageTag("en")).format(date)
    else DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("ru")).format(date)

/** The line under an episode title: «1 ч 21 мин · 15 янв. 2023», whatever of the two is known. */
internal fun episodeCaption(runtimeMinutes: Int?, airDate: LocalDate?, language: String = "ru-RU"): String =
    listOfNotNull(runtimeMinutes?.let { formatRuntime(it, language) }, airDate?.let { formatDay(it, language) }).joinToString(" · ")

/** Title of an episode card: the name alone; the number is drawn as a badge on the picture (8.2). */
@Suppress("UNUSED_PARAMETER")
internal fun episodeCardTitle(number: Int, name: String): String = name.trim()

/** The picture of an episode card (8.2): the TMDB still, or the series artwork dimmed when the episode has none. */
internal data class EpisodeFrame(val url: String?, val dimmed: Boolean)

/** «кадр TMDB (нет — artwork сериала приглушённый)»: the dim stands only on the stand-in artwork. */
internal fun episodeFrame(stillUrl: String?, seriesArtworkUrl: String?): EpisodeFrame =
    EpisodeFrame(stillUrl ?: seriesArtworkUrl, stillUrl == null)
