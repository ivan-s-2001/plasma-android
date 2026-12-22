package app.plasmatv.core.model.media

import java.time.LocalDate

/**
 * Catalog premiere/first-air metadata, not streaming availability. A year equal to or older than
 * today does not establish a release date. Keep unknown titles rather than accusing them of being announcements.
 */
enum class ReleaseStatus { UPCOMING, DATED_RELEASED, UNKNOWN }

fun MediaSummary.releaseStatus(today: LocalDate): ReleaseStatus = releaseDate?.let {
    if (it > today) ReleaseStatus.UPCOMING else ReleaseStatus.DATED_RELEASED
} ?: if (year?.let { it > today.year } == true) ReleaseStatus.UPCOMING else ReleaseStatus.UNKNOWN
