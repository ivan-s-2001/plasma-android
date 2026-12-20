package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.MediaSummary

/**
 * Artwork of the cards of each row, mapped once per card: a row that grew by a page maps that page only, a row that did
 * not change is not touched at all (a long row would otherwise be parsed again for every page of every row).
 * Not thread-safe: one collector calls it.
 */
class RowArtwork(private val map: (MediaSummary, proxy: String?) -> MediaSummary) {
    private class Mapped(val source: List<MediaSummary>, val proxy: String?, val result: List<MediaSummary>)
    private val rows = HashMap<String, Mapped>()

    fun of(sectionId: String, items: List<MediaSummary>, proxy: String?): List<MediaSummary> {
        val before = rows[sectionId]?.takeIf { it.proxy == proxy }
        if (before != null && before.source === items) return before.result
        val kept = if (before != null && before.source.size <= items.size && before.source.indices.all { before.source[it] === items[it] }) before else null
        val result = if (kept == null) items.map { map(it, proxy) }
            else ArrayList<MediaSummary>(items.size).apply { addAll(kept.result); for (i in kept.source.size until items.size) add(map(items[i], proxy)) }
        rows[sectionId] = Mapped(items, proxy, result)
        return result
    }
}
