package app.plasmatv.tv.ui.sources

import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.TitleAttributeParser
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.tv.ui.files.EpisodeTags
import app.plasmatv.tv.ui.files.sanitizeLabel
import app.plasmatv.design.ReleaseChip
import app.plasmatv.design.ReleaseTagKind
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText
import java.util.Locale

internal data class ReleasePresentation(
    val bitrate: String?,
    val audio: List<String>,
    val voiceFilters: Set<String>,
    val subtitles: List<String> = emptyList(),
)

/** Short label of a voice kind in the language of the profile (the enum itself holds the Russian one for the parser and the tests of `core:model`). */
internal fun VoiceKind.label(text: UiText): String = text(when (this) {
    VoiceKind.DUB -> R.string.rel_voice_dub
    VoiceKind.MVO -> R.string.rel_voice_mvo
    VoiceKind.DVO -> R.string.rel_voice_dvo
    VoiceKind.VO -> R.string.rel_voice_vo
    VoiceKind.AVO -> R.string.rel_voice_avo
    VoiceKind.AMATEUR -> R.string.rel_voice_amateur
    VoiceKind.ORIGINAL -> R.string.rel_voice_original
})

internal fun noSeedersLabel(text: UiText): String = text(R.string.rel_no_seeds)

internal fun releasePresentation(source: SourceCandidate, details: MediaDetails?, text: UiText): ReleasePresentation {
    val originalLanguage = TitleAttributeParser.normalizeAudioLanguage(details?.originalLanguage)
    val tags = linkedSetOf<String>()
    val probedKinds = mutableSetOf<VoiceKind>()
    val displayedLanguages = mutableSetOf<String>()
    val exposedVoices = source.voices.map { sanitizeLabel(it, 52) }.filter(String::isNotBlank)
    for (track in source.audioTracks) {
        val name = sanitizeLabel(track.title, 52)
        val kinds = TitleAttributeParser.voices(name) + listOfNotNull(VoiceKind.ORIGINAL.takeIf { track.original })
        probedKinds += kinds
        track.language?.let(displayedLanguages::add)
        val label = when {
            VoiceKind.ORIGINAL in kinds -> VoiceKind.ORIGINAL.label(text)
            name.isNotBlank() && (track.language == null || TitleAttributeParser.normalizeAudioLanguage(name) != track.language) -> name
            track.language != null && track.language == originalLanguage -> text(R.string.rel_original_language)
            else -> null
        }
        audioLabel(track.language, label)?.let(tags::add)
    }

    val declaredVoices = exposedVoices.associateWith(TitleAttributeParser::voices)
    val kind = declaredVoices.values.flatten().distinct().singleOrNull()?.takeUnless { it == VoiceKind.ORIGINAL }
    val studio = declaredVoices.entries.singleOrNull { it.value.isEmpty() }?.key
    val groupedVoice = source.audioTracks.isEmpty() && kind != null && studio != null
    if (groupedVoice) {
        val code = source.audioLanguages.singleOrNull()
        code?.let(displayedLanguages::add)
        audioLabel(code, "${checkNotNull(kind).label(text)} ($studio)")?.let(tags::add)
    }

    val voiceFilters = linkedSetOf<String>()
    for ((voice, kinds) in declaredVoices) {
        voiceFilters += voice
        voiceFilters += kinds.map { it.label(text) }
        if (groupedVoice || (kinds.isNotEmpty() && kinds.all { it in probedKinds })) continue
        if (VoiceKind.ORIGINAL in kinds) {
            val code = originalLanguage?.takeIf { it in source.audioLanguages } ?: source.audioLanguages.singleOrNull()
            code?.let(displayedLanguages::add)
            audioLabel(code, VoiceKind.ORIGINAL.label(text))?.let(tags::add)
        } else {
            tags.add(voice)
        }
    }
    voiceFilters += probedKinds.map { it.label(text) }

    for (language in source.audioLanguages) {
        if (language !in displayedLanguages) {
            audioLabel(language, text(R.string.rel_original_language).takeIf { language == originalLanguage })?.let(tags::add)
        }
        voiceFilters += TitleAttributeParser.compactAudioLanguage(language)
    }

    val bitrate = source.videoBitrateBps?.value?.takeIf { it > 0 }?.let { text(R.string.rel_bitrate_video, formatMbps(it.toDouble(), text)) }
        ?: estimatedReleaseBitrate(source, details)?.let { text(R.string.rel_bitrate_total, formatMbps(it, text)) }
    val subtitles = TitleAttributeParser.subtitleLanguages(source.title).map(TitleAttributeParser::compactAudioLanguage)
    return ReleasePresentation(bitrate, tags.distinctBy { it.lowercase(Locale.ROOT) }, voiceFilters, subtitles)
}

private fun audioLabel(language: String?, label: String?): String? {
    val compactLanguage = language?.let(TitleAttributeParser::compactAudioLanguage)
    return listOfNotNull(compactLanguage, label).joinToString(" · ").ifEmpty { null }
}

private fun formatMbps(bps: Double, text: UiText): String = text(R.string.rel_mbps, bps / 1_000_000)

internal fun estimatedReleaseBitrate(source: SourceCandidate, details: MediaDetails?): Double? {
    val size = source.sizeBytes?.takeIf { it > 0 } ?: return null
    val media = details ?: return null
    val runtime = media.runtimeMinutes?.takeIf { it > 0 }
        ?: media.lastAiredEpisode?.runtimeMinutes?.takeIf { it > 0 }
        ?: return null
    val episodeCount = if (media.id.type == MediaType.MOVIE) 1 else includedEpisodes(source.title, media) ?: return null
    return size * 8.0 / (runtime.toDouble() * episodeCount * 60)
}

private val seasonSpans = listOf(
    Regex("""(?iu)(?<![\p{L}\d])(?:[sс]|season|сезон)[ ._:]*(\d{1,3})[ ._]*[-–—][ ._]*(?:[sс]|season|сезон)?[ ._:]*(\d{1,3})(?![\p{L}\d])"""),
    Regex("""(?iu)(?<![\p{L}\d])(\d{1,3})[ ._]*[-–—][ ._]*(\d{1,3})[ ._]+(?:сезон\p{L}*|seasons?)(?!\p{L})"""),
)
private val episodeSpans = listOf(
    Regex("""(?iu)(?<![\p{L}\d])\d{1,2}[xх](\d{1,3})[ ._]*[-–—][ ._]*(\d{1,3})(?![\p{L}\d])"""),
    Regex("""(?iu)(?<![\p{L}\d])(?:episodes?|серии|серия|эпизоды)[ ._:]*(\d{1,3})[ ._]*[-–—][ ._]*(\d{1,3})(?![\p{L}\d])"""),
    Regex("""(?iu)(?<![\p{L}\d])(\d{1,3})[ ._]*[-–—][ ._]*(\d{1,3})[ ._]*(?:серии|серия|серий|эпизоды|episodes?|из|of)(?!\p{L})"""),
)
private val explicitEpisode = Regex("""(?iu)(?<![\p{L}\d])(?:[sс]\d{1,3}[ ._-]*[eе]|[eе]p?|episodes?[ ._-]+|серия[ ._-]+)\d{1,3}""")
private val wholeSeries = Regex("""(?iu)(?<![\p{L}\d])(?:complete series|all seasons|все сезоны)(?![\p{L}\d])""")

internal fun releaseTitleSeasons(title: String): Set<Int> {
    val seasonMatch = seasonSpans.firstNotNullOfOrNull { it.find(title) }
    val episodeMatch = episodeSpans.firstNotNullOfOrNull { it.find(title) }
    if (seasonMatch != null && (episodeMatch == null || !seasonMatch.overlaps(episodeMatch))) {
        return seasonMatch.numberRange()?.takeIf { it.last - it.first <= 100 }?.toSet().orEmpty()
    }
    val fileName = title.replace('/', ' ').replace('\\', ' ') + ".mkv"
    val season = EpisodeTags.combined(fileName)?.season ?: EpisodeTags.parse(fileName)?.season ?: EpisodeTags.season(title)
    return setOfNotNull(season)
}

private fun MatchResult.overlaps(other: MatchResult): Boolean =
    range.first <= other.range.last && other.range.first <= range.last

private fun includedEpisodes(title: String, media: MediaDetails): Int? {
    val seasonMatch = seasonSpans.firstNotNullOfOrNull { it.find(title) }
    val episodeMatch = episodeSpans.firstNotNullOfOrNull { it.find(title) }
    val episodeRange = episodeMatch?.numberRange()
    if (episodeRange != null) {
        // In «1 сезон: 1–13 серии» both patterns see the same numbers. When ranges
        // are independent, the title does not say how the episodes are split across seasons.
        if (seasonMatch != null && !seasonMatch.overlaps(episodeMatch)) return null
        return episodeRange.count()
    }
    val seasonRange = seasonMatch?.numberRange()
    val fileName = title.replace('/', ' ').replace('\\', ' ') + ".mkv"
    EpisodeTags.combined(fileName)?.let { return it.episodes.count() }
    if (EpisodeTags.parse(fileName)?.let { explicitEpisode.containsMatchIn(fileName) || it.season != null } == true) return 1
    if (EpisodeTags.isAmbiguous(fileName)) return null

    val counts = media.seasons.associate { it.number to it.episodeCount }
    val seasons = when {
        seasonRange != null -> seasonRange.toList()
        wholeSeries.containsMatchIn(title) -> counts.keys.filter { it > 0 }
        else -> listOfNotNull(EpisodeTags.season(title))
    }
    if (seasons.isEmpty()) return null
    return seasons.map { season -> counts[season]?.takeIf { it in 1..100_000 } ?: return null }
        .sum().takeIf { it in 1..100_000 }
}

private fun MatchResult.numberRange(): IntRange? {
    val first = groupValues[1].toInt()
    val last = groupValues[2].toInt()
    return (first..last).takeUnless { first < 1 || it.isEmpty() }
}


internal fun releaseTags(source: SourceCandidate, presentation: ReleasePresentation?, compact: Boolean = false, text: UiText): List<String> =
    releaseChips(source, presentation, compact, text).map { it.label }

internal fun releaseChips(source: SourceCandidate, presentation: ReleasePresentation?, compact: Boolean = false, text: UiText): List<ReleaseChip> = buildList {
    source.resolution?.value?.let {
        if (!compact) add(ReleaseChip(when (it) {
            VideoResolution.UHD_4K -> "4K"
            VideoResolution.FULL_HD -> "FHD"
            VideoResolution.HD -> "HD"
            VideoResolution.SD -> "SD"
        }, ReleaseTagKind.Quality))
        add(ReleaseChip(if (compact && it == VideoResolution.UHD_4K) "4K" else "${it.lines}p"))
    }
    source.dynamicRange.forEach {
        add(ReleaseChip(when (it) {
            DynamicRange.DOLBY_VISION -> "DV"
            DynamicRange.HDR10_PLUS -> "HDR10+"
            else -> it.name
        }, ReleaseTagKind.Special))
    }
    if (compact) releaseFormat(source)?.let { add(ReleaseChip(it)) }
    source.videoCodec?.value?.let { add(ReleaseChip(it.name)) }
    if (!compact) {
        val bitrate = presentation?.bitrate
        add(ReleaseChip(bitrate ?: text(R.string.rel_bitrate_unknown), if (bitrate == null) ReleaseTagKind.Muted else ReleaseTagKind.Plain))
    }
    val audio = presentation?.audio.orEmpty()
    audio.take(if (compact) 1 else 3).forEach { add(ReleaseChip(it, ReleaseTagKind.Audio)) }
    if (!compact && audio.isEmpty()) add(ReleaseChip(text(R.string.rel_voice_unknown), ReleaseTagKind.Muted))
    if (!compact && audio.size > 3) add(ReleaseChip("+${audio.size - 3}"))
    if (!compact) presentation?.subtitles.orEmpty().take(2).forEach { add(ReleaseChip(it, ReleaseTagKind.Subtitles)) }
}

internal fun releaseFormat(source: SourceCandidate): String? =
    RELEASE_FORMAT.find(source.title)?.value?.uppercase(Locale.ROOT)

private val RELEASE_FORMAT = Regex("WEB[- .]?DL(?:RIP)?|WEB[- .]?RIP|BLURAY|BDRIP|HDTV|DVDRIP", RegexOption.IGNORE_CASE)
