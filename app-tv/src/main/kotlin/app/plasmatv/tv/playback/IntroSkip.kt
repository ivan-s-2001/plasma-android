package app.plasmatv.tv.playback

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.data.history.SourceKey

/** A named container chapter; times use the player's millisecond time base. */
data class IntroChapter(val title: String?, val startMs: Long, val endMs: Long)

/**
 * Matroska `ChapterTimeEnd` is optional: Media3 reports such chapters with an unset end. The end of
 * a chapter without one is the start of the next chapter in time (of all chapters, not only named
 * ones); the last such chapter has no reliable end, so it is dropped and never gives a button.
 */
internal fun normalizeIntroChapters(chapters: List<IntroChapter>): List<IntroChapter> {
    val sorted = chapters.sortedBy { it.startMs }
    return sorted.mapIndexedNotNull { index, chapter ->
        if (chapter.endMs > chapter.startMs) chapter
        else sorted.getOrNull(index + 1)?.let { next -> chapter.copy(endMs = next.startMs) }
    }
}

internal fun selectIntroChapter(chapters: List<IntroChapter>): IntroChapter? = chapters
    .filter { chapter ->
        chapter.startMs in 0..600_000 && chapter.endMs > chapter.startMs &&
            chapter.endMs - chapter.startMs in 20_000..180_000 && isIntroTitle(chapter.title)
    }.minByOrNull { it.startMs }

/** «op» alone is too short for a substring: it must be its own word (OP, OP1, OP 2), not Stop or Top Gun. */
private fun isIntroTitle(title: String?): Boolean {
    if (title == null) return false
    if (INTRO_PARTS.any { title.contains(it, ignoreCase = true) }) return true
    return title.split(WORD_SPLIT).any { OP_WORD.matches(it) }
}

private val INTRO_PARTS = listOf("intro", "opening", "заставка", "вступление", "опенинг")
private val WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")
private val OP_WORD = Regex("op\\d*", RegexOption.IGNORE_CASE)

/**
 * Scope of a Back-dismissal: the series episode or the movie, whatever release plays it. Without a
 * known episode every file is its own scope, so one dismissal never hides the offer of another file.
 */
internal fun introScopeKey(media: MediaId?, episode: EpisodeRef?, file: SourceKey): String = when {
    episode != null -> "${episode.series.key}:${episode.season}:${episode.episode}"
    media?.type == MediaType.MOVIE -> media.key
    else -> "${media?.key ?: "local"}:${file.value}"
}

/** One offer per playback, including seeks and player recreation. Clock must be monotonic. */
internal class IntroSkipWindow {
    private var armed = false
    private var shownMs = 0L
    private var lastNow: Long? = null
    private var displayedLast = false
    private var dismissed = false

    /** The 8 s run only while the offer is actually on screen; hidden time does not count. */
    fun visible(chapter: IntroChapter?, positionMs: Long, nowMs: Long, displayed: Boolean = true): Boolean {
        if (chapter == null || dismissed) return false
        val last = lastNow
        if (last != null && displayed && displayedLast) shownMs += (nowMs - last).coerceAtLeast(0)
        lastNow = nowMs
        displayedLast = displayed
        val inside = positionMs >= chapter.startMs && positionMs < chapter.endMs - 2_000
        if (!armed) {
            if (!inside) return false
            armed = true
            return true
        }
        if (positionMs < chapter.startMs || positionMs >= chapter.endMs || shownMs >= 8_000) dismissed = true
        return !dismissed
    }

    fun dismiss() { dismissed = true }

    /** The player is released (background, retry): the gap until the next tick is not display time. */
    fun suspendClock() { lastNow = null }
}
