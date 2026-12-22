package app.plasmatv.tv.ui.files

import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentSession
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** A matched subtitle. Its native reader is created only while the selected sidecar downloads. */
class ExternalSubtitle private constructor(
    val file: TorrentFile,
    internal val preparedHandle: StreamHandle?,
    private val session: TorrentSession?,
    /** BCP-47-ish code guessed from the path (`ru`, `en`, `uk`), null when unknown. */
    val language: String?,
    val label: String,
) {
    constructor(file: TorrentFile, handle: StreamHandle, language: String?, label: String) :
        this(file, handle, null, language, label)

    internal constructor(file: TorrentFile, session: TorrentSession, language: String?, label: String) :
        this(file, null, session, language, label)

    internal suspend fun <T> withStream(read: suspend (StreamHandle) -> T): T {
        preparedHandle?.let { return read(it) }
        val owner = checkNotNull(session)
        val handle = owner.prepare(file.id)
        try {
            return read(handle)
        } finally {
            // The file is local after download. Don't keep an auxiliary reader or its deadlines alive.
            withContext(NonCancellable) {
                try { owner.releaseStream(handle) }
                catch (_: Exception) { /* Session may have been closed concurrently. */ }
            }
        }
    }
}

/** A matched subtitle file before its stream is prepared. */
data class SubtitleCandidate(val file: TorrentFile, val language: String?, val label: String)

object ExternalSubtitleMatcher {
    /** Text formats Media3 can sideload. `.sub` (MicroDVD/VobSub) and `.sup` (PGS) are not. */
    val SUPPORTED = setOf("srt", "ass", "ssa", "vtt")
    const val MAX_SUBTITLES = 30

    /**
     * Single video: every supported subtitle file. Several videos (a series): files whose name
     * starts with the video's name, or with the same suggested season/episode.
     */
    fun match(video: TorrentFile, files: List<TorrentFile>): List<SubtitleCandidate> {
        val subtitles = files.filter { it.extension in SUPPORTED }
        if (subtitles.isEmpty()) return emptyList()
        val videos = files.filter { it.isVideo && !it.isSample }
        val stem = video.name.substringBeforeLast('.').lowercase()
        val tag = EpisodeTags.parse(video.path)
        val matched = if (videos.size <= 1) subtitles else subtitles.filter { sub ->
            val subStem = sub.name.substringBeforeLast('.').lowercase()
            subStem.startsWith(stem) || (tag != null && EpisodeTags.parse(sub.path)?.let { sameEpisode(it, tag) } == true)
        }
        return matched.take(MAX_SUBTITLES).map { SubtitleCandidate(it, guessLanguage(it.path), label(it, stem)) }
    }

    private fun sameEpisode(a: EpisodeTag, b: EpisodeTag) =
        a.episode == b.episode && (a.season == null || b.season == null || a.season == b.season)

    private val RU = Regex("(?iu)(?<![a-z])(rus|ru|russian)(?![a-z])|рус")
    private val EN = Regex("(?iu)(?<![a-z])(eng|en|english)(?![a-z])|англ")
    private val UK = Regex("(?iu)(?<![a-z])(ukr|uk|ua|ukrainian)(?![a-z])|укр")

    fun guessLanguage(path: String): String? {
        val text = path.substringBeforeLast('.')
        val hits = listOf("ru" to RU, "en" to EN, "uk" to UK).filter { it.second.containsMatchIn(text) }
        // Ambiguous ("rus+eng") is unknown rather than wrong.
        return hits.singleOrNull()?.first
    }

    /** Name remainder after the video stem, else the parent folder, else the file name. */
    private fun label(file: TorrentFile, videoStem: String): String {
        val stem = file.name.substringBeforeLast('.')
        val rest = if (stem.lowercase().startsWith(videoStem) && stem.length > videoStem.length)
            stem.substring(videoStem.length).trim(' ', '.', '_', '-') else ""
        val folder = file.path.substringBeforeLast('/', "").substringAfterLast('/')
        val raw = rest.ifEmpty { folder.takeUnless { it.equals("subs", true) || it.isBlank() } ?: stem }
        return sanitizeLabel(raw)
    }
}

/** Remote metadata shown in UI: printable, single line, bounded. */
fun sanitizeLabel(value: String?, max: Int = 60): String =
    value.orEmpty().filter { !it.isISOControl() }.replace(Regex("\\s+"), " ").trim().take(max)
