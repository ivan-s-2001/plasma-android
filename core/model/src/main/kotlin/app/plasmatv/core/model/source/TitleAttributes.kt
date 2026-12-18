package app.plasmatv.core.model.source

import java.util.Locale


/** Episode range declared in a release title (e.g. `S01E01-E09`, `02x01-06`, `1-10 серии`, `[02x01 из 10]`). */
data class EpisodeRange(
    val season: Int?,
    val episodes: IntRange,
) {
    init {
        require(episodes.first >= 1 && episodes.last >= episodes.first) {
            "Invalid episode range: $episodes"
        }
    }

    val count: Int get() = episodes.last - episodes.first + 1
}

/** Attributes declared in a release title. Heuristic: absence means "not stated", not "absent". */
data class TitleAttributes(
    val resolution: VideoResolution?,
    val dynamicRange: Set<DynamicRange>,
    /** Title explicitly says SDR. */
    val explicitSdr: Boolean,
    val codec: VideoCodec?,
    /** Translation kinds named in the title; empty when none is stated (not "no translation"). */
    val voices: Set<VoiceKind> = emptySet(),
    val studios: List<String> = emptyList(),
    val audioLanguages: List<String> = emptyList(),
    val videoBitrateBps: Long? = null,
    val episodeRange: EpisodeRange? = null,
    val upscale: Boolean = false,
)

/**
 * Kind of translation (18-design-system.md 8.6, 8.10). Order is the default priority: full dub,
 * then professional voice-overs by number of voices, the translator's own voice, amateur work of any
 * size, the original track. [label] is the short form for tags, [title] the full one for settings.
 */
enum class VoiceKind(val label: String, val title: String) {
    DUB("Дубляж", "Дубляж"),
    /** Professional multi-voice voice-over (ПМ, MVO, tracker code P). */
    MVO("ПМ", "Многоголосый (ПМ)"),
    /** Professional two-voice voice-over (ПД, DVO, code P2). */
    DVO("ПД", "Двухголосый (ПД)"),
    /** Professional single-voice voice-over (VO, code P1). */
    VO("Одноголосый", "Одноголосый"),
    /** The translator's own voice (АП, AVO, code A). */
    AVO("АП", "Авторский (АП)"),
    /** Amateur voice-over, any number of voices (codes L, L1, L2). */
    AMATEUR("Любительский", "Любительский"),
    ORIGINAL("Оригинал", "Оригинал + субтитры"),
}

object TitleAttributeParser {
    // Explicit scan height wins over marketing tokens: "UHD BDRip-HEVC 1080p" is a 1080p file.
    private val explicitLines = Regex("""(?i)(?<![0-9a-z])(2160|1440|1080|720|576|480)[pi](?![a-z0-9])""")
    private val uhdToken = Regex("""(?i)(?<![a-z0-9])(4k|uhd)(?![a-z0-9])""")

    private val dolbyVision = Regex("""(?i)dolby[\s.]*vision|(?<![a-z0-9])(dv|dovi)(?![a-z0-9])|(?<![a-z0-9])dv[\s.]?p[0-9]""")
    private val hdr10Plus = Regex("""(?i)hdr10(\+|[\s.]?plus)""")
    private val hdr10 = Regex("""(?i)hdr10(?![0-9+]|[\s.]?plus)""")

    // "HDRip" is an SD rip naming convention, not high dynamic range.
    private val hdrGeneric = Regex("""(?i)(?<![a-z0-9])hdr(?![a-z0-9+])""")
    private val sdr = Regex("""(?i)(?<![a-z0-9])sdr(?![a-z0-9])""")

    private val upscale = Regex(
        """(?iu)(?<![\p{L}\d])(?:up[ -]?scaled?|апскейл\p{L}*|hand[ ._-]*made[ ._-]+ai|topaz|нейросет\p{L}*)(?![\p{L}\d])""",
    )
    private val uhdDisc = Regex("""(?iu)(?<![\p{L}\d])(?:uhd|blu[ .-]?ray|bd[ .-]?remux)(?![\p{L}\d])""")

    fun isUpscale(title: String): Boolean = upscale.containsMatchIn(title)

    internal fun hasUhdDisc(title: String): Boolean = uhdDisc.containsMatchIn(title)

    internal fun hasHdr(title: String): Boolean = listOf(dolbyVision, hdr10Plus, hdr10, hdrGeneric)
        .any { it.containsMatchIn(title) }

    private val hevc = Regex("""(?i)(?<![a-z0-9])(hevc|[hx][\s.]?265)(?![0-9])""")
    private val av1 = Regex("""(?i)(?<![a-z0-9])av1(?![0-9])""")
    private val h264 = Regex("""(?i)(?<![a-z0-9])(avc|[hx][\s.]?264)(?![0-9])""")

    // Words, standard abbreviations and the tracker codes between «|» ("| D, P2 | Sub"). Cyrillic
    // abbreviations are case-sensitive: «ПМ» is a voice kind, «по»/«пд» inside words are not. Studio
    // names are never mapped to a kind: a guess would give a release a bonus it may not deserve.
    private const val NOT_AMATEUR = """(?<!любительск\p{L}{0,4}[\s(]{1,3})"""
    private val voicePatterns = listOf(
        VoiceKind.DUB to Regex("""(?iu)дубляж|дублирован|(?<![\p{L}\d])(dub|dubbed)(?![\p{L}\d])|(?-i:(?<![\p{L}\d])ДБ(?![\p{L}\d]))"""),
        VoiceKind.MVO to Regex("""(?iu)${NOT_AMATEUR}многоголос|(?<![\p{L}\d])mvo(?![\p{L}\d])|(?-i:(?<![\p{L}\d])ПМ(?![\p{L}\d]))"""),
        VoiceKind.DVO to Regex("""(?iu)${NOT_AMATEUR}двухголос|(?<![\p{L}\d])dvo(?![\p{L}\d])|(?-i:(?<![\p{L}\d])ПД(?![\p{L}\d]))"""),
        // Plain «одноголосый» is often amateur or author's: professional only when it says so.
        VoiceKind.VO to Regex("""(?iu)профессиональн\p{L}*[\s(]{1,3}одноголос|(?-i:(?<![\p{L}\d])VO(?![\p{L}\d]))"""),
        VoiceKind.AVO to Regex("""(?iu)авторск|(?<![\p{L}\d])avo(?![\p{L}\d])|(?-i:(?<![\p{L}\d])АП(?![\p{L}\d]))"""),
        VoiceKind.AMATEUR to Regex("""(?iu)любительск"""),
        VoiceKind.ORIGINAL to Regex("""(?iu)(?<![\p{L}\d])(?:оригинал(?![\p{L}\d])|оригинальн\p{L}*\s+(?:звук|аудио|дорожк\p{L}*)|original\s+(?:audio|track)|original\s*\([^)]*\)|(?<=[(\[])original(?=[)\]])|^original$|(?<=[|+,/ ])original(?=\s*(?:[|+,/]|$)))(?!\s+(?:soundtrack|название))"""),
    )
    private val trackerCodes = mapOf(
        "D" to VoiceKind.DUB, "P" to VoiceKind.MVO, "P2" to VoiceKind.DVO, "P1" to VoiceKind.VO,
        "A" to VoiceKind.AVO, "L" to VoiceKind.AMATEUR, "L1" to VoiceKind.AMATEUR, "L2" to VoiceKind.AMATEUR,
    )

    private val studioNames = listOf(
        "LostFilm" to """lost[ ._-]*film|лостфилм|лостфильм""",
        "HDRezka Studio" to """hdrezka(?:[ ._-]+studio)?""",
        "Пифагор" to """пифагор""",
        "Кубик в кубе" to """кубик[ ._-]+в[ ._-]+кубе|kubik[ ._-]*&[ ._-]*ko""",
        "NewStudio" to """new[ ._-]*studio""",
        "TVShows" to """tvshows""",
        "Amedia" to """amedia|амедиа""",
        "Jaskier" to """jaskier""",
        "Red Head Sound" to """red[ ._-]+head[ ._-]+sound""",
    ).map { (label, aliases) -> label to Regex("(?iu)(?<![\\p{L}\\d])(?:$aliases)(?![\\p{L}\\d])") }

    private val originalBrand = Regex("""(?iu)\b(?:netflix|amazon|hulu|disney|apple[ ._-]*tv)\s+originals?\b""")
    private val languageToken = Regex("""(?iu)(?<![\p{L}\d])(?:rus|eng|ukr|deu|ger|fra|fre|spa|ita|jpn|kor|por)(?![\p{L}\d])""")
    private val languageGroup = Regex("""[\[(]([a-zA-Z]{2,12}(?:[+,/][ ]*[a-zA-Z]{2,12}){0,5})[])]""")
    // The tail of the field: a bracketed group or a run of words between separators, so a full name
    // ("Japanese") stays one word and is never cut into fragments.
    private val subtitleField = Regex(
        """(?iu)(?<![\p{L}\d])(?:subs?|subtitles?|субтитры|суб)(?![\p{L}\d])[ :._-]*(?:\([^)]*\)|\[[^\]]*\]|[a-z]{2,}(?:[+,/ ._-]+[a-z]{2,}){0,5})""",
    )
    private val esubToken = Regex("""(?iu)(?<![\p{L}\d])(?:esubs?|engsubs?)(?![\p{L}\d])""")
    private val subtitlePrefix = Regex("""(?iu)^(?:subs?|subtitles?|субтитры|суб)[ :._-]*""")
    private val subtitleWord = Regex("""[\p{L}]+""")
    private val videoRate = Regex(
        """(?iu)(?<![\p{L}\d])(?:video|видео)(?:[ :._=-]+(?:bitrate|битрейт))?[ :._=-]+(\d{1,7}(?:[.,]\d{1,3})?)\s*(mbps|mbit/s|мбит/с|kbps|kbit/s|кбит/с)(?!\p{L})""",
    )

    // Episode range patterns for series packs and single-episode releases.
    private val sxeRange = Regex(
        """(?iu)(?<![\p{L}\d])[sс][ ._-]*(\d{1,2})[ ._-]*[eе][ ._-]*(\d{1,3})(?:[ ._-]*(?:[-–—][ ._-]*(?:(?:[sс][ ._-]*(\d{1,2})[ ._-]*)?[eе][ ._-]*)?|[eе][ ._-]*)(\d{1,3}))?(?![\p{L}\d])""",
    )
    private val crossRange = Regex(
        """(?iu)(?<![\p{L}\d])(\d{1,2})[xх×](\d{1,3})(?:[ ._-]*[-–—][ ._-]*(?:(\d{1,2})[xх×])?(\d{1,3}))?(?:\s+(?:из|of)\s+\d{1,3})?(?![\p{L}\d])""",
    )
    private val epWord = """(?:сер(?:ия|ии|ий|ию|і[яїйю]|\.)?|(?:эпизод|епізод)(?:а|и|ы|ов|ів)?|episodes?|ep\.?)"""
    private val epSuffixRange = Regex(
        """(?iu)(?<![\p{L}\d])(\d{1,3})(?:\s*[-–—]\s*(\d{1,3}))?(?:-?(?:я|ая|й|ый|ой))?\s+$epWord(?![\p{L}\d])""",
    )
    private val epPrefixRange = Regex(
        """(?iu)(?<![\p{L}\d])$epWord[ .:№#-]*(\d{1,3})(?:\s*[-–—]\s*(\d{1,3}))?(?![\p{L}\d])""",
    )
    private val rangeOfTotal = Regex(
        """(?iu)(?<![\p{L}\d])(\d{1,3})\s*[-–—]\s*(\d{1,3})\s+(?:из|of)\s+(\d{1,3})(?![\p{L}\d])""",
    )
    private val singleOfTotal = Regex(
        """(?iu)[\[(]\s*(\d{1,3})\s+(?:из|of)\s+(\d{1,3})\s*[])]""",
    )
    private val nonEpisodeCrossNumbers = setOf(240, 264, 265, 266, 360, 480, 540, 576, 720, 1080, 2160)

    fun studios(text: String): List<String> = studioNames.mapNotNull { (label, regex) ->
        regex.find(text)?.let { it.range.first to label }
    }.sortedBy { it.first }.map { it.second }

    fun normalizeAudioLanguage(value: String?): String? {
        val code = value?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-') ?: return null
        return languageAliases[code] ?: code.takeIf { it in threeLetterLanguages } ?: twoLetterLanguages[code]
    }

    fun compactAudioLanguage(code: String): String = shortLanguages[code]?.uppercase(Locale.ROOT) ?: code.uppercase(Locale.ROOT)

    private val languageAliases = mapOf(
        "english" to "eng", "russian" to "rus", "ukrainian" to "ukr",
        "ger" to "deu", "german" to "deu", "fre" to "fra", "french" to "fra",
        "spanish" to "spa", "japanese" to "jpn", "chi" to "zho", "dut" to "nld",
    )
    private val twoLetterLanguages = Locale.getISOLanguages().mapNotNull { code ->
        runCatching { code to Locale.forLanguageTag(code).isO3Language }.getOrNull()
    }.toMap()
    private val threeLetterLanguages = twoLetterLanguages.values.toSet()
    private val shortLanguages = twoLetterLanguages.entries.associate { (short, long) -> long to short }

    private fun audioLanguages(text: String): List<String> {
        val audioText = subtitleField.replace(text, " ")
        val codes = languageToken.findAll(audioText).mapNotNull { normalizeAudioLanguage(it.value) }
        val groups = languageGroup.findAll(audioText).flatMap { group ->
            val tokens = group.groupValues[1].split('+', ',', '/').map(::normalizeAudioLanguage)
            if (tokens.all { it != null }) tokens.filterNotNull().asSequence() else emptySequence()
        }
        return (codes + groups).distinct().toList()
    }

    /**
     * Whole words that name a language: the abbreviations of [languageAliases], the ISO 639-1 and
     * 639-2 codes. A word of the field is a language only as a whole word, so «Japanese» is jpn and
     * its fragments («se», «jap») are nothing (REV-A59-P5 F5).
     */
    private val languageWords = buildSet {
        addAll(languageAliases.keys)
        addAll(twoLetterLanguages.keys)
        addAll(threeLetterLanguages)
    }

    /** Normalized ISO 639-2 subtitle languages declared in [text] (e.g. `ESub`, `[Sub: Rus, Eng]`). */
    fun subtitleLanguages(text: String): List<String> {
        val found = linkedSetOf<String>()
        if (esubToken.containsMatchIn(text)) found += "eng"
        for (match in subtitleField.findAll(text)) {
            val tail = subtitlePrefix.replace(match.value, "")
            subtitleWord.findAll(tail).mapNotNullTo(found) { match ->
                normalizeAudioLanguage(match.value.takeIf { it.lowercase(Locale.ROOT) in languageWords })
            }
        }
        return found.toList()
    }

    private fun videoBitrate(text: String): Long? = videoRate.find(text)?.let { match ->
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val scale = if (match.groupValues[2].startsWith("k", true) || match.groupValues[2].startsWith("к", true)) 1_000 else 1_000_000
        (value * scale).toLong().takeIf { it > 0 }
    }

    /**
     * Episode range named in a release title (e.g. `S01E01-E09`, `02x01-06`, `[02x01 из 10]`,
     * `1-10 серии`, `1-9 из 9`). Returns null when the title does not declare specific episodes
     * or spans multiple seasons (like `S01E01-S02E09`).
     */
    fun episodeRange(text: String): EpisodeRange? {
        sxeRange.find(text)?.let { m ->
            val season = m.groupValues[1].toInt()
            val start = m.groupValues[2].toInt()
            val endSeason = m.groupValues[3].toIntOrNull()
            val end = m.groupValues[4].toIntOrNull() ?: start
            if (endSeason != null && endSeason != season) return null
            if (start >= 1 && end >= start) return EpisodeRange(season, start..end)
        }
        crossRange.findAll(text).firstNotNullOfOrNull { m ->
            val season = m.groupValues[1].toInt()
            val epRaw = m.groupValues[2]
            val start = epRaw.toInt()
            val endSeason = m.groupValues[3].toIntOrNull()
            val end = m.groupValues[4].toIntOrNull() ?: start
            val hasRangeOrTotal = m.groupValues[4].isNotEmpty() || m.value.contains("из", true) || m.value.contains("of", true)
            // Single-digit "4x3" / "16x9" are aspect ratios unless part of a range/total or zero-padded ("02x01").
            val looksLikeAspect = !hasRangeOrTotal && epRaw.length == 1
            if (endSeason != null && endSeason != season) null
            else if (looksLikeAspect || start < 1 || end < start || start in nonEpisodeCrossNumbers || end in nonEpisodeCrossNumbers) null
            else EpisodeRange(season, start..end)
        }?.let { return it }

        epSuffixRange.find(text)?.let { m ->
            val start = m.groupValues[1].toInt()
            val end = m.groupValues[2].toIntOrNull() ?: start
            if (start >= 1 && end >= start) return EpisodeRange(null, start..end)
        }
        epPrefixRange.find(text)?.let { m ->
            val start = m.groupValues[1].toInt()
            val end = m.groupValues[2].toIntOrNull() ?: start
            if (start >= 1 && end >= start) return EpisodeRange(null, start..end)
        }
        rangeOfTotal.find(text)?.let { m ->
            val start = m.groupValues[1].toInt()
            val end = m.groupValues[2].toInt()
            val total = m.groupValues[3].toInt()
            if (start >= 1 && end >= start && end <= total) return EpisodeRange(null, start..end)
        }
        singleOfTotal.find(text)?.let { m ->
            val ep = m.groupValues[1].toInt()
            val total = m.groupValues[2].toInt()
            if (ep in 1..total) return EpisodeRange(null, ep..ep)
        }
        return null
    }

    /** Translation kinds named in [text]: a release title or a provider's voice name. */
    fun voices(text: String): Set<VoiceKind> {
        val voiceText = originalBrand.replace(text, " ")
        val found = voicePatterns.filter { (_, regex) -> regex.containsMatchIn(voiceText) }.mapTo(LinkedHashSet()) { it.first }
        // Codes only inside «|» segments, where trackers put them; elsewhere «A» or «D» is just a letter.
        if ('|' in text) text.split('|').drop(1).forEach { segment ->
            segment.split(',', '/', '+').mapNotNullTo(found) { trackerCodes[it.trim()] }
        }
        return VoiceKind.entries.filterTo(LinkedHashSet()) { it in found }
    }

    fun parse(title: String): TitleAttributes {
        val resolution = explicitLines.find(title)?.groupValues?.get(1)?.toInt()
            ?.let(VideoResolution::fromLines)
            ?: if (uhdToken.containsMatchIn(title)) VideoResolution.UHD_4K else null

        val ranges = buildSet {
            if (dolbyVision.containsMatchIn(title)) add(DynamicRange.DOLBY_VISION)
            if (hdr10Plus.containsMatchIn(title)) add(DynamicRange.HDR10_PLUS)
            if (hdr10.containsMatchIn(title)) add(DynamicRange.HDR10)
            if (isEmpty() && hdrGeneric.containsMatchIn(title)) add(DynamicRange.HDR)
        }

        val codec = listOf(VideoCodec.HEVC to hevc, VideoCodec.AV1 to av1, VideoCodec.H264 to h264)
            .mapNotNull { (codec, regex) -> regex.find(title)?.let { it.range.first to codec } }
            .minByOrNull { it.first }
            ?.second

        return TitleAttributes(
            resolution = resolution,
            dynamicRange = ranges,
            explicitSdr = ranges.isEmpty() && sdr.containsMatchIn(title),
            codec = codec,
            voices = voices(title),
            studios = studios(title),
            audioLanguages = audioLanguages(title),
            videoBitrateBps = videoBitrate(title),
            episodeRange = episodeRange(title),
            upscale = isUpscale(title),
        )
    }
}
