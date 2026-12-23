package app.plasmatv.core.model.recommendations

import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import java.time.LocalDate
import kotlin.math.ln
import kotlin.math.pow

/**
 * Titles related to one title, most relevant first (TMDB `/recommendations`, then `/similar`).
 * Later sources (Jellyfin library, extensions) implement the same port.
 */
fun interface RelatedTitlesSource {
    suspend fun related(id: MediaId): List<MediaSummary>
}

/**
 * Which TMDB-style collection (franchise) a movie belongs to. Two light requests at most per movie: its collection
 * id, then, once per collection, the ids of all its parts. Series have no collections.
 */
interface CollectionSource {
    /** Collection id of a movie, null when it belongs to none. */
    suspend fun collectionIdOf(id: MediaId): Long?
    /** The movies of a collection. */
    suspend fun partsOf(collectionId: Long): List<MediaId>
}

/**
 * What the user's own actions say about one movie or series (docs/29-recommendations.md). Built from
 * events after the recommendation reset only; the caller does the filtering.
 */
data class TitleActivity(
    val media: MediaId,
    /** Movie: finished. */
    val finished: Boolean = false,
    /** Series: episodes watched to the end or marked watched. */
    val watchedEpisodes: Int = 0,
    /** Largest share (0..1) of one viewing that was watched. */
    val bestFraction: Float = 0f,
    /** A viewing was started (≥ the resume threshold): it counts for «abandoned». */
    val started: Boolean = false,
    val favorite: Boolean = false,
    /** Time of the latest viewing or bookmark, ms since epoch. */
    val lastEventMs: Long,
)

/** One anchor: a title with its weight (positive) used to ask for related titles. */
data class Anchor(val media: MediaId, val weight: Double)

/**
 * Taste profile. [weights]: signed weight of every title with a signal, already decayed by age.
 * [exists]: the plain (undecayed) sum of positive weights reached [RecommendationEngine.PROFILE_THRESHOLD];
 * an old history keeps the profile, only its influence fades.
 */
class RecommendationProfile(
    val weights: Map<MediaId, Double>,
    val exists: Boolean,
    /** Collection of a title where known: the films of one collection count as one anchor (see [RecommendationEngine.mergeAnchors]). */
    collectionOf: (MediaId) -> Long? = { null },
) {
    /** The titles that drive the recommendations, strongest first. */
    val anchors: List<Anchor> = RecommendationEngine.mergeAnchors(
        weights.filterValues { it > 0 }.entries
            .sortedWith(compareByDescending<Map.Entry<MediaId, Double>> { it.value }.thenBy { it.key.key })
            .map { Anchor(it.key, it.value) },
        collectionOf,
    ).take(RecommendationEngine.ANCHORS)

    /** Titles the user dropped without finishing; never recommended again. */
    val abandoned: Set<MediaId> = weights.filterValues { it < 0 }.keys
}

class RelatedTitles(val anchor: MediaId, val items: List<MediaSummary>)

/** A candidate with the part of its score that comes from the anchors. */
class Scored(val summary: MediaSummary, val anchorScore: Double, val bestAnchor: MediaId? = null)

/** Result of one calculation: the home row and the wider pool the catalog sort reuses. */
class Recommendations(
    val shown: List<MediaSummary>,
    val pool: List<Scored>,
    /** Share of each genre name in the taste profile, summing to 1. */
    val genreProfile: Map<String, Double>,
)

/**
 * Pure recommendation maths: no Android, no network. Weights, thresholds and limits are starting
 * values from docs/29-recommendations.md, to be tuned on real use.
 */
object RecommendationEngine {
    const val ANCHORS = 8
    const val ROW_SIZE = 20
    const val POOL_SIZE = 80
    const val PROFILE_THRESHOLD = 0.6
    const val FULL = 1.0
    const val PARTIAL = 0.6
    const val ABANDONED = -0.5
    const val HALF_LIFE_DAYS = 60.0
    const val ABANDON_AFTER_DAYS = 14L
    const val ABANDON_BELOW = 0.15f
    const val PARTIAL_FROM = 0.3f
    const val GENRE_WEIGHT = 0.3
    const val POPULARITY_WEIGHT = 0.1
    const val MIN_VOTES_MOVIE = 50
    const val MIN_VOTES_SERIES = 30
    /** Below the floor a title still passes with this many votes and a good score (as NuvioTV does, docs/02-research.md). */
    const val MIN_VOTES_RELAXED = 20
    const val MIN_RATING_RELAXED = 6.0
    const val PER_COLLECTION = 2
    const val PER_ANCHOR = 4
    /** Films of one collection as anchors: the strongest counts fully, every other adds this share of its weight, up to [MERGE_CAP]× the strongest. */
    const val MERGE_SHARE = 0.3
    const val MERGE_CAP = 1.5
    /** Length of a TMDB recommendations page: the position scale of the anchor score. */
    const val RELATED_PAGE = 20
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** Plain weight of one title before decay; 0 when it says nothing. */
    fun baseWeight(a: TitleActivity, nowMs: Long): Double {
        val fullyWatched = if (a.media.type == MediaType.MOVIE) a.finished else a.watchedEpisodes >= 2
        val partlyWatched = a.finished || a.watchedEpisodes >= 1 || a.bestFraction >= PARTIAL_FROM
        val idleDays = (nowMs - a.lastEventMs) / DAY_MS
        return when {
            fullyWatched -> FULL
            partlyWatched -> PARTIAL
            a.favorite -> PARTIAL
            a.started && a.bestFraction < ABANDON_BELOW && idleDays >= ABANDON_AFTER_DAYS -> ABANDONED
            else -> 0.0
        }
    }

    fun profile(activities: List<TitleActivity>, nowMs: Long, collectionOf: (MediaId) -> Long? = { null }): RecommendationProfile {
        val base = activities.associateWith { baseWeight(it, nowMs) }
        val weights = base.mapNotNull { (a, w) ->
            if (w == 0.0) return@mapNotNull null
            val days = ((nowMs - a.lastEventMs).coerceAtLeast(0)).toDouble() / DAY_MS
            a.media to w * 0.5.pow(days / HALF_LIFE_DAYS)
        }.toMap()
        return RecommendationProfile(weights, base.values.filter { it > 0 }.sum() >= PROFILE_THRESHOLD - 1e-9, collectionOf)
    }

    /**
     * Anchors of one collection become one: watching three «Hunger Games» films must not take three of the eight anchor slots,
     * the slots go to other tastes. The strongest film stays the anchor (its related titles are asked for), the others add
     * [MERGE_SHARE] of their weight, at most [MERGE_CAP]× the strongest. [sorted]: strongest first.
     */
    fun mergeAnchors(sorted: List<Anchor>, collectionOf: (MediaId) -> Long?): List<Anchor> {
        val merged = LinkedHashMap<Any, Anchor>()
        val strongest = HashMap<Long, Anchor>()
        for (a in sorted) {
            val collection = collectionOf(a.media)
            if (collection == null) { merged[a.media] = a; continue }
            val first = strongest[collection]
            if (first == null) { strongest[collection] = a; merged[collection] = a; continue }
            val current = merged.getValue(collection)
            merged[collection] = Anchor(first.media, minOf(current.weight + MERGE_SHARE * a.weight, first.weight * MERGE_CAP))
        }
        return merged.values.sortedWith(compareByDescending<Anchor> { it.weight }.thenBy { it.media.key })
    }

    /**
     * Collection awareness for candidates: of one collection at most [PER_COLLECTION] titles stay — the earliest by year, which is the
     * part to watch first — and they take the best anchor score of the whole collection, so a franchise ranks as one unit
     * at its best. Titles with an unknown collection are untouched.
     */
    fun collapseCollections(items: List<Scored>, collectionOf: (MediaId) -> Long?): List<Scored> {
        val groups = items.withIndex().filter { collectionOf(it.value.summary.id) != null }.groupBy { collectionOf(it.value.summary.id)!! }
        val dropped = HashSet<Int>()
        val replaced = HashMap<Int, Scored>()
        for (members in groups.values) {
            if (members.size <= PER_COLLECTION) continue
            val best = members.maxBy { it.value.anchorScore }.value
            val keep = members.sortedWith(compareBy({ it.value.summary.year ?: Int.MAX_VALUE }, { it.index })).take(PER_COLLECTION)
            members.filter { it !in keep }.forEach { dropped += it.index }
            // The kept parts take the places the kept ones had, earliest part first: equal scores keep the watching order.
            keep.map { it.index }.sorted().zip(keep).forEach { (position, part) ->
                replaced[position] = Scored(part.value.summary, best.anchorScore, best.bestAnchor)
            }
        }
        return items.withIndex().filter { it.index !in dropped }.map { replaced[it.index] ?: it.value }
    }

    /** Genre shares of the anchors' genres, weighted by anchor weight, normalised to 1. */
    fun genreProfile(profile: RecommendationProfile, genresOf: Map<MediaId, List<String>>): Map<String, Double> {
        val sums = HashMap<String, Double>()
        for (anchor in profile.anchors) for (genre in genresOf[anchor.media].orEmpty()) sums.merge(genre, anchor.weight, Double::plus)
        val total = sums.values.sum()
        return if (total <= 0) emptyMap() else sums.mapValues { it.value / total }
    }

    /**
     * Why a title never gets recommended: unreleased, too few votes. Seen titles are the caller's set. The vote floor
     * (50 movies / 30 series) has one exception: from [MIN_VOTES_RELAXED] votes on, a score of at least
     * [MIN_RATING_RELAXED] is enough, so a little-known good title is not lost. Unreleased titles have no votes at all.
     */
    fun isEligible(item: MediaSummary, today: LocalDate): Boolean {
        if ((item.year ?: 0) > today.year) return false
        val votes = item.rating?.votes ?: 0
        if (votes >= if (item.id.type == MediaType.MOVIE) MIN_VOTES_MOVIE else MIN_VOTES_SERIES) return true
        return votes >= MIN_VOTES_RELAXED && (item.rating?.value ?: 0.0) >= MIN_RATING_RELAXED
    }

    /**
     * Candidates of every anchor with their summed anchor score: `Σ weight × (1 − position / 20)`.
     * A title several anchors point at gets the sum. Seen, abandoned, unreleased and barely rated
     * titles are dropped.
     */
    fun candidates(profile: RecommendationProfile, related: List<RelatedTitles>, excluded: Set<MediaId>, today: LocalDate): List<Scored> {
        val weight = profile.anchors.associate { it.media to it.weight }
        val summaries = LinkedHashMap<MediaId, MediaSummary>()
        val total = HashMap<MediaId, Double>()
        val best = HashMap<MediaId, Pair<MediaId, Double>>()
        for (batch in related) {
            val w = weight[batch.anchor] ?: continue
            batch.items.take(RELATED_PAGE).forEachIndexed { position, item ->
                if (item.id in excluded || item.id in profile.abandoned || item.id == batch.anchor || !isEligible(item, today)) return@forEachIndexed
                val part = w * (1.0 - position.toDouble() / RELATED_PAGE)
                summaries.putIfAbsent(item.id, item)
                total.merge(item.id, part, Double::plus)
                if (best[item.id]?.second?.let { it < part } != false) best[item.id] = batch.anchor to part
            }
        }
        return summaries.map { (id, summary) -> Scored(summary, total.getValue(id), best[id]?.first) }
    }

    /** Candidates ordered by the full score; ties keep the incoming order. */
    fun rank(pool: List<Scored>, genreProfile: Map<String, Double>): List<Scored> {
        if (pool.isEmpty()) return pool
        val maxPop = pool.maxOf { popularity(it.summary) }.takeIf { it > 0 } ?: 1.0
        return pool.withIndex().sortedWith(
            compareByDescending<IndexedValue<Scored>> { score(it.value, genreProfile, maxPop) }.thenBy { it.index },
        ).map { it.value }
    }

    private fun popularity(item: MediaSummary) = ln(1.0 + (item.rating?.votes ?: 0))

    private fun score(c: Scored, genreProfile: Map<String, Double>, maxPopularity: Double): Double {
        val genre = c.summary.genres.sumOf { genreProfile[it] ?: 0.0 }.coerceAtMost(1.0)
        return c.anchorScore + GENRE_WEIGHT * genre + POPULARITY_WEIGHT * popularity(c.summary) / maxPopularity
    }

    /**
     * Home row and pool. Variety: at most [PER_COLLECTION] titles of one collection and [PER_ANCHOR] from
     * one anchor; movies and series take the share they have among the anchors. [collectionOf] is empty
     * where the source does not know collections (TMDB lists do not carry them).
     */
    fun recommend(
        profile: RecommendationProfile,
        genresOf: Map<MediaId, List<String>>,
        related: List<RelatedTitles>,
        excluded: Set<MediaId>,
        today: LocalDate,
        collectionOf: (MediaId) -> Long? = { null },
        limit: Int = ROW_SIZE,
    ): Recommendations {
        if (!profile.exists) return Recommendations(emptyList(), emptyList(), emptyMap())
        val genres = genreProfile(profile, genresOf)
        val ranked = rank(collapseCollections(candidates(profile, related, excluded, today), collectionOf), genres)
        val anchors = profile.anchors
        val movieShare = if (anchors.isEmpty()) .5 else anchors.count { it.media.type == MediaType.MOVIE }.toDouble() / anchors.size
        val movieQuota = Math.round(limit * movieShare).toInt()
        val quota = mapOf(MediaType.MOVIE to movieQuota, MediaType.SERIES to limit - movieQuota)
        val picked = LinkedHashMap<MediaId, Scored>()
        val perAnchor = HashMap<MediaId, Int>()
        val perCollection = HashMap<Long, Int>()
        val perType = HashMap<MediaType, Int>()
        // The second pass fills what the type quota left empty; the other limits always hold.
        for (strictTypes in listOf(true, false)) {
            for (c in ranked) {
                if (picked.size >= limit) break
                if (c.summary.id in picked) continue
                val type = c.summary.id.type
                if (strictTypes && (perType[type] ?: 0) >= quota.getValue(type)) continue
                val collection = collectionOf(c.summary.id)
                if (collection != null && (perCollection[collection] ?: 0) >= PER_COLLECTION) continue
                if (c.bestAnchor != null && (perAnchor[c.bestAnchor] ?: 0) >= PER_ANCHOR) continue
                picked[c.summary.id] = c
                perType.merge(type, 1, Int::plus)
                collection?.let { perCollection.merge(it, 1, Int::plus) }
                c.bestAnchor?.let { perAnchor.merge(it, 1, Int::plus) }
            }
        }
        // The pool always contains the row, so a stored result can restore both from one list.
        return Recommendations(picked.values.map { it.summary }, (ranked.take(POOL_SIZE) + picked.values).distinctBy { it.summary.id }, genres)
    }

    /**
     * Personal part of the catalog sort: the discover [items] plus the [pool] titles that fit the
     * filter, by the same score; titles that came from anchors keep their anchor score, the rest only
     * genre and popularity.
     */
    fun forCatalog(
        pool: List<Scored>,
        items: List<MediaSummary>,
        genreProfile: Map<String, Double>,
        filter: CatalogFilter,
        genreName: String?,
        excluded: Set<MediaId>,
        today: LocalDate,
        /** Only what is already known: the catalog never asks for collections. */
        collectionOf: (MediaId) -> Long? = { null },
    ): List<MediaSummary> {
        val merged = LinkedHashMap<MediaId, Scored>()
        pool.filter { accepts(filter, genreName, it.summary) }.forEach { merged[it.summary.id] = it }
        items.forEach { merged.putIfAbsent(it.id, Scored(it, 0.0)) }
        val eligible = merged.values.filter { it.summary.id !in excluded && isEligible(it.summary, today) }
        return rank(collapseCollections(eligible, collectionOf), genreProfile).map { it.summary }
    }

    /**
     * Whether a pool title belongs to the catalog [filter], judged by the short description only. A
     * title fits a subgenre only when it carries at least one keyword of the subgenre set; the
     * description has no keywords, so a subgenre filter keeps pool titles out — the sample comes from
     * the provider alone. The same applies to country and runtime: a filter on a field the
     * description lacks cannot be checked, so the title is not added.
     */
    fun accepts(filter: CatalogFilter, genreName: String?, item: MediaSummary): Boolean {
        if (item.id.type != filter.type) return false
        if (filter.genreId != null && (genreName == null || genreName !in item.genres)) return false
        if (filter.yearFrom != null && (item.year ?: return false) < filter.yearFrom) return false
        if (filter.yearTo != null && (item.year ?: return false) > filter.yearTo) return false
        if (filter.minRating != null && (item.rating?.value ?: return false) < filter.minRating) return false
        if (filter.subgenreId != null) return false
        if (filter.country != null || filter.runtimeFrom != null || filter.runtimeTo != null) return false
        return true
    }
}
