package app.plasmatv.core.model.media

import java.util.Locale

private val imdbPattern = Regex("tt[0-9]{5,}")
fun verifiedImdbId(value: String?): String? = value?.takeIf(imdbPattern::matches)

private fun titleKey(value: String?): String? = value?.trim()?.lowercase(Locale.ROOT)
    ?.replace('ё', 'е')?.replace(Regex("\\s+"), " ")?.takeIf(String::isNotEmpty)

/**
 * IDs are scoped to a catalog. Across catalogs prefer a verified external ID; otherwise only
 * exact matching year, media type and title, with original titles not conflicting, can match.
 */
private fun MediaSummary.searchIds() = searchAliases + id
private fun sameSearchTitle(a: MediaSummary, b: MediaSummary): Boolean {
    val aIds = a.searchIds()
    val bIds = b.searchIds()
    if (aIds.any { it in bIds }) return true
    if (a.id.type != b.id.type || aIds.any { left -> bIds.any { right -> left.namespace == right.namespace } }) return false
    val imdbA = verifiedImdbId(a.externalImdbId)
    val imdbB = verifiedImdbId(b.externalImdbId)
    if (imdbA != null && imdbB != null) return imdbA == imdbB
    if (a.year == null || a.year != b.year) return false
    val aTitle = titleKey(a.title) ?: return false
    val bTitle = titleKey(b.title) ?: return false
    val aOriginal = titleKey(a.originalTitle)
    val bOriginal = titleKey(b.originalTitle)
    if (aTitle == bTitle) return aOriginal == null || bOriginal == null || aOriginal == bOriginal
    return aOriginal != null && bOriginal != null && aOriginal == bOriginal
}

/** Preserve the first (already visible) ID; merge metadata without replacing user history keys. */
fun mergeSearchResults(base: List<MediaSummary>, incoming: List<MediaSummary>): List<MediaSummary> {
    val result = base.toMutableList()
    incoming.forEach { item ->
        val exact = result.indexOfFirst { item.id in it.searchIds() }
        val candidates = if (exact >= 0) listOf(exact)
            else result.indices.filter { sameSearchTitle(result[it], item) }
        val match = candidates.singleOrNull()?.takeIf { index ->
            exact >= 0 || incoming.none { other -> other.id != item.id && sameSearchTitle(result[index], other) }
        }
        if (match == null) result.add(item)
        else {
            val first = result[match]
            val scores = (listOfNotNull(first.rating, item.rating) + first.additionalRatings + item.additionalRatings)
                .distinctBy { it.source }
            result[match] = first.copy(
                rating = scores.firstOrNull(),
                additionalRatings = scores.drop(1),
                externalImdbId = verifiedImdbId(first.externalImdbId) ?: verifiedImdbId(item.externalImdbId).takeIf { first.id == item.id },
                searchAliases = (first.searchIds() + item.searchIds()) - first.id,
                artwork = Artwork(first.artwork.posterUrl ?: item.artwork.posterUrl, first.artwork.backdropUrl ?: item.artwork.backdropUrl),
                overview = first.overview ?: item.overview,
            )
        }
    }
    return result
}
