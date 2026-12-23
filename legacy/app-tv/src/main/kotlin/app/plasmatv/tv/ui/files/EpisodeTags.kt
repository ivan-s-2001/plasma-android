package app.plasmatv.tv.ui.files

import app.plasmatv.tv.R

/** Numbers read from a file path. A seasonless number is not an episode identity. */
data class EpisodeTag(val season: Int?, val episode: Int)

/** A single video that contains several consecutive episodes in one season. */
data class CombinedEpisodes(val season: Int, val episodes: IntRange) {
    val numberLabel: String get() = "${episodes.first}–${episodes.last}"
}

data class ParsedEpisodeFile(
    val tag: EpisodeTag?,
    val combined: CombinedEpisodes?,
    val suggestions: List<EpisodeTag>,
    val reason: Int?,
    val bonus: Boolean,
)

object EpisodeTags {
    private const val START = "(?<![\\p{L}\\d])"
    private const val SEP = "[ ._-]*"
    private const val END = "(?=(?:v\\d+)?(?:[^\\p{L}\\d]|$))"
    private const val SEASON_WORD = "(?:season|сезон|sezon|temporada|staffel|stagione)"
    private const val EPISODE_WORD = "(?:episodes?|сер(?:ия|ии|ий|ию|і[яїйю]|\\.)?|(?:эпизод|епізод)(?:а|и|ы|ов|ів)?|serija|seriya|seria|episodio|cap[ií]tulo|folge|b[oö]l[uü]m)"
    private const val NUMBER = "(\\d{1,3})"

    private val tokenEnd = rx(END)
    private val seasonEpisode = rx("${START}[sс]$SEP$NUMBER$SEP[eе]$SEP$NUMBER(?!\\d)")
    private val combinedTail = rx(
        "^[ ._]*(?:[-–—]$SEP(?:(?:[sс]$SEP$NUMBER$SEP)?[eе]$SEP)?|[eе]$SEP)$NUMBER$END",
    )
    private val crossEpisode = rx("$START$NUMBER[ _]*[xх×][ _]*$NUMBER(?!\\d)")
    private val episodePrefix = rx("$START(?:ep?|$EPISODE_WORD)$SEP(?:[:№#])?$SEP$NUMBER$END")
    private val episodeSuffix = rx("$START$NUMBER(?:-?(?:я|ая|й|ый|ой))?$SEP$EPISODE_WORD(?!\\p{L})")
    private val seasonPrefix = rx("$START$SEASON_WORD$SEP(?:[:№]$SEP)?$NUMBER(?![\\p{L}\\d])")
    private val seasonSuffix = rx("$START$NUMBER(?:-?(?:й|ый|ой|го|st|nd|rd|th))?$SEP$SEASON_WORD(?!\\p{L})")
    private val episodeOfTotal = rx("$START$NUMBER$SEP(?:of|из|з)$SEP(\\d{1,3})$END")
    private val numericRange = rx("^$NUMBER$SEP[-–—]$SEP$NUMBER$")
    private val shortSeason = rx("${START}[sс]$SEP$NUMBER(?![\\p{L}\\d])")
    private val seasonRange = rx("^[ ._]*(?:[-–—&,/+]|\\b(?:and|to|и|по)\\b)\\s*[sс]?$SEP\\d")
    private val suffixSeasonRange = rx("\\d$SEP[-–—&,/+]$SEP$NUMBER(?:-?(?:й|ый|ой))?$SEP$SEASON_WORD")
    private const val NEXT_MARKER = "(?:[eе]|[xх](?!26[456](?!\\d)))"
    private val continuation = rx("^$SEP$NEXT_MARKER$SEP\\d|^[ ._]*[-–—+&,]$SEP(?:$NEXT_MARKER$SEP)?\\d{1,3}(?![\\p{L}\\d])")
    private val precedingRange = rx("\\d[ ._]*[-–—+&,]$SEP$")
    private val bare = rx("^$NUMBER(?:v\\d+)?$")
    private val numberedStart = rx("^$NUMBER(?:[ ._]*[-–—]$SEP|[._]$SEP)(?=\\p{L})")
    private val part = rx("${START}(?:part|часть)$SEP$NUMBER$END")
    private val dashNumber = rx("[ ._][-–—][ ._]+$NUMBER$END")
    private val bonusFolder = rx("(?:featurettes?|extras?|bonus(?:[ ._-]+(?:features?|content))?|behind[ ._-]+the[ ._-]+scenes|бонусы?|доп(?:олнительные)?[ ._-]*материалы)")
    private val extras = rx("${START}(?:ncop|nced|oped|op|ed|ova|oad|specials?|extras?|bonus|trailers?|samples?|бонусы?)(?:[ ._-]*\\d{1,3})?(?![\\p{L}\\d])")
    private val resolutions = setOf(240, 360, 480, 540, 576, 720)

    fun classify(path: String, seasonHint: Int?): ParsedEpisodeFile {
        if (isBonus(path)) return ParsedEpisodeFile(null, null, emptyList(), null, bonus = true)
        val tag = parse(path, seasonHint)
        val combined = combined(path)
        val name = fileStem(path)
        val explicitPairs = seasonEpisode.findAll(name).toList().ifEmpty {
            crossEpisode.findAll(name).filter {
                it.groupValues[1].toInt() < 100 && it.groupValues[2].toInt() !in resolutions &&
                    it.groupValues[2].toInt() !in 264..266
            }.toList()
        }
        val pairs = explicitPairs.map {
            EpisodeTag(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }.filter { it.episode > 0 }.distinct()
        val suggestions = when {
            combined != null -> combined.episodes.map { EpisodeTag(combined.season, it) }
            tag != null -> listOf(tag)
            else -> pairs
        }
        val reason = when {
            tag?.season != null || combined != null -> null
            pairs.map { it.season }.distinct().size > 1 -> R.string.files_multiple_seasons
            tag != null -> R.string.files_unknown_season
            isAmbiguous(path) -> R.string.files_ambiguous
            else -> R.string.files_no_number
        }
        return ParsedEpisodeFile(tag, combined, suggestions, reason, bonus = false)
    }

    /**
     * Explicit tags in the basename take precedence. An episode directory may name the file
     * when the basename has no number. Plain numbers need independently established season context.
     */
    fun parse(path: String, seasonHint: Int? = null): EpisodeTag? {
        val segments = path.split('/', '\\')
        val name = segments.last().substringBeforeLast('.').trim()
        val folders = segments.dropLast(1).asReversed()
        if (numericRange.matches(name)) return null
        if (isBonus(path)) return null
        val folderSeason = folders.firstNotNullOfOrNull(::directorySeason)
        val season = season(name) ?: folderSeason ?: seasonHint

        explicit(name)?.let { return it.tag?.let { tag -> tag.copy(season = tag.season ?: season) } }
        if (extras.containsMatchIn(name) || folders.any { extras.matches(it) }) return null

        if (season != null) {
            val number = (bare.matchEntire(name) ?: numberedStart.find(name) ?: part.find(name))
                ?.takeUnless { continuation.containsMatchIn(name.substring(it.range.last + 1)) }
                ?.groupValues?.get(1)?.toInt()
            if (number != null) return number.takeIf { it > 0 }?.let { EpisodeTag(season, it) }
            // A dash number is often absolute in anime releases. Season 1 is the only safe
            // context for interpreting it without an absolute-to-season mapping.
            if (season == 1 || (folderSeason != null && !name.startsWith('['))) dashNumber.find(name)?.let { match ->
                if (continuation.containsMatchIn(name.substring(match.range.last + 1))) return null
                return match.groupValues[1].toInt().takeIf { it > 0 && it !in resolutions }?.let { EpisodeTag(season, it) }
            }
        }
        for (folder in folders) {
            val parsed = explicit(folder) ?: continue
            return parsed.tag?.let { it.copy(season = it.season ?: season) }
        }
        return null
    }

    /** Explicit packaging folders for extras. Specials remain catalog season zero. */
    fun isBonus(path: String): Boolean =
        path.split('/', '\\').dropLast(1).any { bonusFolder.matches(it.trim()) }

    fun hasSeasonRange(label: String): Boolean = hasSeasonRange(label, seasonMarkers(label))

    private fun hasSeasonRange(label: String, markers: List<MatchResult>): Boolean =
        suffixSeasonRange.containsMatchIn(label) || markers.any { seasonRange.containsMatchIn(label.substring(it.range.last + 1)) }

    /** A uniquely named season in a file, folder or release label. Packs cannot supply it. */
    fun season(label: String): Int? {
        val markers = seasonMarkers(label)
        if (hasSeasonRange(label, markers)) return null
        val numbered = markers.map { it.groupValues[1].toInt() }
        val paired = seasonEpisode.findAll(label).map { it.groupValues[1].toInt() }
        return (numbered.asSequence() + paired).distinct().singleOrNull()
    }

    private fun directorySeason(name: String): Int? =
        if (name.equals("Specials", ignoreCase = true) || name.equals("Спецвыпуски", ignoreCase = true)) 0
        else season(name)

    private fun seasonMarkers(label: String): List<MatchResult> {
        val episodes = episodePrefix.findAll(label).toList()
        val suffixes = seasonSuffix.findAll(label).filter { marker ->
            episodes.none { marker.range.first in it.range }
        }.toList()
        val prefixes = seasonPrefix.findAll(label).filter { marker ->
            suffixes.none { marker.range.first in it.range }
        }
        return suffixes + prefixes.toList() + shortSeason.findAll(label).toList()
    }

    fun combined(path: String): CombinedEpisodes? {
        val name = fileStem(path)
        val first = seasonEpisode.find(name) ?: return null
        val tail = name.substring(first.range.last + 1)
        val last = combinedTail.find(tail) ?: return null
        val season = first.groupValues[1].toInt()
        val otherSeason = last.groupValues[1].toIntOrNull()
        val start = first.groupValues[2].toInt()
        val end = last.groupValues[2].toInt()
        if (otherSeason != null && otherSeason != season) return null
        val separator = last.value.trimStart(' ', '.', '_').first()
        if (separator !in "-–—" && end != start + 1) return null
        val remainder = tail.substring(last.range.last + 1)
        if (start < 1 || end <= start || continuation.containsMatchIn(remainder) || seasonEpisode.containsMatchIn(remainder)) return null
        return CombinedEpisodes(season, start..end)
    }

    private fun fileStem(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.').trim()

    /** A combined file names multiple episodes and cannot supply a single episode identity. */
    fun isAmbiguous(path: String): Boolean {
        val name = fileStem(path)
        if (numericRange.matches(name)) return true
        val parsed = explicit(name)
        return parsed != null && parsed.tag == null
    }

    private data class Explicit(val tag: EpisodeTag?)

    private fun explicit(name: String): Explicit? {
        val pairs = seasonEpisode.findAll(name).toList().ifEmpty {
            crossEpisode.findAll(name).filter { match ->
                // Leave dimensions and codec tokens alone, while allowing S001E03 via the S/E form.
                val season = match.groupValues[1].toInt()
                val episode = match.groupValues[2].toInt()
                season < 100 && episode !in resolutions && episode !in 264..266
            }.toList()
        }
        if (pairs.isNotEmpty()) {
            val first = pairs.first()
            val end = name.substring(first.range.last + 1)
            val season = first.groupValues[1].toInt()
            val episode = first.groupValues[2].toInt()
            val conflicting = pairs.any { it.groupValues[1].toInt() != season || it.groupValues[2].toInt() != episode }
            return Explicit(EpisodeTag(season, episode).takeIf {
                episode > 0 && !conflicting && !continuation.containsMatchIn(end) && tokenEnd.matchesAt(end, 0)
            })
        }
        val episodeText = StringBuilder(name).apply {
            for (marker in seasonMarkers(name)) {
                for (index in marker.range) setCharAt(index, ' ')
            }
        }.toString()
        val suffixes = episodeSuffix.findAll(episodeText).toList()
        val prefixes = episodePrefix.findAll(episodeText).filter { marker -> suffixes.none { marker.range.first in it.range } }
        val markers = suffixes + prefixes.toList()
        if (markers.isEmpty()) {
            val match = episodeOfTotal.find(episodeText)?.takeUnless {
                precedingRange.containsMatchIn(episodeText.substring(0, it.range.first))
            } ?: return null
            val number = match.groupValues[1].toInt()
            return Explicit(EpisodeTag(null, number).takeIf { number in 1..match.groupValues[2].toInt() })
        }
        val first = markers.first()
        val episode = first.groupValues[1].toInt()
        val range = markers.any {
            precedingRange.containsMatchIn(episodeText.substring(0, it.range.first)) ||
                continuation.containsMatchIn(episodeText.substring(it.range.last + 1))
        }
        return Explicit(EpisodeTag(null, episode).takeIf {
            episode > 0 && !range && markers.all { it.groupValues[1].toInt() == episode }
        })
    }

    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
}

/**
 * Episode identity of a single-video torrent of a series, which skips the file list and so its
 * confirmation step: choosing that release for an episode is the confirmation. A full SxE tag of
 * the file name wins over the episode the user started from (the file is what plays); otherwise
 * the started episode. Null for multi-file torrents, which are confirmed in the file list.
 */
fun singleFileEpisode(
    series: app.plasmatv.core.model.media.MediaId,
    videos: List<app.plasmatv.core.model.torrent.TorrentFile>,
    preferred: app.plasmatv.core.model.media.EpisodeRef?,
): app.plasmatv.core.model.media.EpisodeRef? {
    val file = videos.singleOrNull() ?: return null
    if (EpisodeTags.isBonus(file.path) || EpisodeTags.isAmbiguous(file.path)) return null
    val tag = EpisodeTags.parse(file.path)
    val season = tag?.season
    return if (season != null) runCatching { app.plasmatv.core.model.media.EpisodeRef(series, season, tag.episode) }.getOrNull() ?: preferred
    else preferred
}
