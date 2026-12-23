package app.plasmatv.tv.ui.sources

import androidx.annotation.StringRes
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.core.model.source.ReleaseKind
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.VideoCodec
import app.plasmatv.tv.ui.sources.ReleaseFilterField.*

internal enum class ReleaseFilterField(@StringRes val label: Int, val text: Boolean = false) {
    TYPE(R.string.rel_f_type),
    TRACKER(R.string.rel_f_tracker),
    VOICE(R.string.rel_f_voice),
    VIDEO(R.string.rel_f_video),
    YEAR(R.string.rel_f_year),
    QUALITY(R.string.rel_f_quality),
    SEASON(R.string.rel_f_season),
    SIZE(R.string.rel_f_size),
    INCLUDE(R.string.rel_f_include, text = true),
    EXCLUDE(R.string.rel_f_exclude, text = true);

    fun display(value: String, text: UiText): String = when (this) {
        QUALITY -> if (value == "2160") "4K" else if (value == "480") "SD" else value + "p"
        SEASON -> if (value == "0") text(R.string.rel_f_specials) else text(R.string.rel_f_season_n, value)
        SIZE -> text(R.string.rel_f_size_up, value)
        else -> value
    }
}

internal data class ReleaseFilters(val values: Map<ReleaseFilterField, String> = emptyMap()) {
    operator fun get(field: ReleaseFilterField): String? = values[field]

    fun with(field: ReleaseFilterField, value: String?): ReleaseFilters {
        val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
        return ReleaseFilters(if (cleaned == null) values - field else values + (field to cleaned))
    }

    fun matches(source: SourceCandidate, facets: Map<ReleaseFilterField, Set<String>>): Boolean =
        values.all { (field, value) ->
            when (field) {
                ReleaseFilterField.INCLUDE -> source.title.contains(value, ignoreCase = true)
                ReleaseFilterField.EXCLUDE -> !source.title.contains(value, ignoreCase = true)
                ReleaseFilterField.SIZE -> value.toLongOrNull()?.let { limit ->
                    source.sizeBytes?.let { it <= limit * 1_073_741_824 }
                } == true
                else -> value in facets[field].orEmpty()
            }
        }
}

internal data class ReleaseFilterResult(
    val presentation: ReleasePresentation,
    val facets: Map<ReleaseFilterField, Set<String>>,
)

private val releaseYearTag = Regex("""(?:\[|\(|[|/]\s*)(18[7-9]\d|19\d{2}|20\d{2}|21\d{2})\s*(?=[])/|])""")

internal fun releaseFacets(source: SourceCandidate, presentation: ReleasePresentation, text: UiText): Map<ReleaseFilterField, Set<String>> =
    mapOf(
        TYPE to source.kinds.mapTo(linkedSetOf()) { releaseKindLabel(it, text) },
        TRACKER to source.trackers.toSet(),
        VOICE to presentation.voiceFilters,
        VIDEO to buildSet {
            source.videoCodec?.value?.let { add(if (it == VideoCodec.H264) "H.264" else it.name) }
            if (source.dynamicRange.isEmpty() && source.dynamicRangeSource != null) add("SDR")
            source.dynamicRange.forEach {
                add(when (it) {
                    DynamicRange.DOLBY_VISION -> "Dolby Vision"
                    DynamicRange.HDR10_PLUS -> "HDR10+"
                    else -> it.name
                })
            }
        },
        YEAR to setOfNotNull(source.releaseYear?.toString() ?: releaseYearTag.find(source.title)?.groupValues?.get(1)),
        QUALITY to setOfNotNull(source.resolution?.value?.lines?.toString()),
        SEASON to releaseTitleSeasons(source.title).ifEmpty { source.seasons }.mapTo(linkedSetOf(), Int::toString),
    )

internal fun releaseFilterChoices(rows: Collection<ReleaseFilterResult>): Map<ReleaseFilterField, List<String>> =
    ReleaseFilterField.entries.filterNot { it.text }.associateWith { field ->
        val distinct = rows.flatMap { it.facets[field].orEmpty() }.distinct()
        when (field) {
            ReleaseFilterField.SIZE -> listOf("5", "15", "30", "60")
            ReleaseFilterField.SEASON -> distinct.sortedBy { it.toInt() }
            ReleaseFilterField.YEAR, ReleaseFilterField.QUALITY -> distinct.sortedByDescending { it.toInt() }
            else -> distinct.sortedWith(String.CASE_INSENSITIVE_ORDER)
        }
    }

private fun releaseKindLabel(kind: ReleaseKind, text: UiText): String = text(when (kind) {
    ReleaseKind.MOVIE -> R.string.rel_kind_movie
    ReleaseKind.SERIES -> R.string.rel_kind_series
    ReleaseKind.ANIME -> R.string.rel_kind_anime
    ReleaseKind.DOCUMENTARY_MOVIE, ReleaseKind.DOCUMENTARY_SERIES -> R.string.rel_kind_doc
    ReleaseKind.ANIMATED_MOVIE, ReleaseKind.ANIMATED_SERIES -> R.string.rel_kind_animated
    ReleaseKind.TV_SHOW -> R.string.rel_kind_tvshow
})
