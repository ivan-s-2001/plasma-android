package app.plasmatv.core.model.recommendations

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.Rating
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationEngineTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L
    private val today = LocalDate.of(2026, 11, 24)

    private fun movie(n: Long) = MediaId.tmdb(MediaType.MOVIE, n)
    private fun series(n: Long) = MediaId.tmdb(MediaType.SERIES, n)

    private fun summary(id: MediaId, votes: Int = 500, genres: List<String> = emptyList(), year: Int? = 2020, rating: Double = 7.0) =
        MediaSummary(id, "t${id.value}", null, year, null, genres, Rating("TMDB", rating, votes), Artwork(null, null))

    private fun activity(id: MediaId, ago: Long = 0, finished: Boolean = false, episodes: Int = 0, fraction: Float = 0f,
                         started: Boolean = false, favorite: Boolean = false) =
        TitleActivity(id, finished, episodes, fraction, started, favorite, now - ago * day)

    private fun weight(a: TitleActivity) = RecommendationEngine.baseWeight(a, now)

    // — weights —

    @Test fun finishedMovieAndTwoEpisodesWeighFull() {
        assertEquals(1.0, weight(activity(movie(1), finished = true, fraction = 1f)), 0.0)
        assertEquals(1.0, weight(activity(series(1), episodes = 2)), 0.0)
        assertEquals(1.0, weight(activity(series(1), episodes = 5)), 0.0)
    }

    @Test fun oneEpisodeOrThirtyPercentWeighPartial() {
        assertEquals(0.6, weight(activity(series(1), episodes = 1)), 0.0)
        assertEquals(0.6, weight(activity(movie(1), fraction = 0.3f, started = true)), 0.0)
        assertEquals(0.6, weight(activity(series(1), fraction = 0.45f, started = true)), 0.0)
    }

    @Test fun favoriteWeighsPartialAndBeatsAbandoning() {
        assertEquals(0.6, weight(activity(movie(1), favorite = true)), 0.0)
        assertEquals(0.6, weight(activity(movie(1), ago = 30, fraction = 0.05f, started = true, favorite = true)), 0.0)
    }

    @Test fun abandonedNeedsLowShareAndTwoWeeks() {
        assertEquals(-0.5, weight(activity(movie(1), ago = 14, fraction = 0.1f, started = true)), 0.0)
        assertEquals(0.0, weight(activity(movie(1), ago = 13, fraction = 0.1f, started = true)), 0.0)
        // 15–29 %: neither interest nor dislike.
        assertEquals(0.0, weight(activity(movie(1), ago = 30, fraction = 0.2f, started = true)), 0.0)
    }

    @Test fun weightDecaysByHalfEverySixtyDays() {
        val p = RecommendationEngine.profile(listOf(activity(movie(1), ago = 60, finished = true), activity(movie(2), finished = true)), now)
        assertEquals(0.5, p.weights.getValue(movie(1)), 1e-9)
        assertEquals(1.0, p.weights.getValue(movie(2)), 1e-9)
    }

    // — profile —

    @Test fun profileNeedsOneWeightyTitle() {
        assertFalse(RecommendationEngine.profile(emptyList(), now).exists)
        assertTrue(RecommendationEngine.profile(listOf(activity(movie(1), favorite = true)), now).exists)
        assertTrue(RecommendationEngine.profile(listOf(activity(series(1), episodes = 1)), now).exists)
        // Below the threshold: only a negative signal and a short look.
        assertFalse(RecommendationEngine.profile(listOf(activity(movie(1), fraction = 0.2f, started = true),
            activity(movie(2), ago = 20, fraction = 0.05f, started = true)), now).exists)
    }

    @Test fun oldHistoryKeepsTheProfileEvenWhenFaded() {
        val p = RecommendationEngine.profile(listOf(activity(movie(1), ago = 600, finished = true)), now)
        assertTrue(p.exists)
        assertTrue(p.weights.getValue(movie(1)) < 0.01)
    }

    @Test fun anchorsAreTheEightStrongest() {
        val acts = (1L..12L).map { activity(movie(it), ago = it, finished = true) }
        val p = RecommendationEngine.profile(acts, now)
        assertEquals(8, p.anchors.size)
        assertEquals((1L..8L).map { movie(it) }, p.anchors.map { it.media })
    }

    @Test fun abandonedTitleIsNeverAnAnchorButIsRemembered() {
        val p = RecommendationEngine.profile(listOf(activity(movie(1), finished = true), activity(movie(2), ago = 20, fraction = 0.02f, started = true)), now)
        assertEquals(listOf(movie(1)), p.anchors.map { it.media })
        assertEquals(setOf(movie(2)), p.abandoned)
    }

    @Test fun genreProfileSumsToOne() {
        val p = RecommendationEngine.profile(listOf(activity(movie(1), finished = true), activity(movie(2), favorite = true)), now)
        val g = RecommendationEngine.genreProfile(p, mapOf(movie(1) to listOf("Драма", "Фантастика"), movie(2) to listOf("Драма")))
        assertEquals(1.0, g.values.sum(), 1e-9)
        assertEquals(1.6 / 2.6, g.getValue("Драма"), 1e-9)
        assertTrue(g.getValue("Драма") > g.getValue("Фантастика"))
    }

    // — candidates —

    private fun profileOf(vararg a: TitleActivity) = RecommendationEngine.profile(a.toList(), now)

    private fun related(anchor: MediaId, vararg ids: MediaId) = RelatedTitles(anchor, ids.map { summary(it) })

    @Test fun scoreIsWeightTimesPositionAndSumsAcrossAnchors() {
        val p = profileOf(activity(movie(1), finished = true), activity(movie(2), favorite = true))
        val c = RecommendationEngine.candidates(p, listOf(
            related(movie(1), movie(10), movie(11)),
            related(movie(2), movie(11)),
        ), emptySet(), today).associate { it.summary.id to it.anchorScore }
        assertEquals(1.0, c.getValue(movie(10)), 1e-9)
        // 11: 1.0 × (1 − 1/20) + 0.6 × (1 − 0/20)
        assertEquals(0.95 + 0.6, c.getValue(movie(11)), 1e-9)
    }

    @Test fun excludesSeenFavoriteAbandonedUnreleasedAndBarelyRated() {
        val p = profileOf(activity(movie(1), finished = true), activity(movie(9), ago = 20, fraction = 0.01f, started = true))
        val items = listOf(
            summary(movie(10)),                                   // fine
            summary(movie(11)),                                   // seen (in excluded)
            summary(movie(12), votes = 49, rating = 5.9),         // too few votes (movie), no good score to make up for it
            summary(movie(13), votes = 50),                       // exactly enough
            summary(series(14), votes = 29, rating = 5.0),        // too few votes (series)
            summary(series(15), votes = 30),
            summary(movie(16), year = 2027),                      // not out yet
            summary(movie(9)),                                    // abandoned
            summary(movie(17), year = null),                      // year unknown is allowed
        )
        val got = RecommendationEngine.candidates(p, listOf(RelatedTitles(movie(1), items)), setOf(movie(11)), today).map { it.summary.id }
        assertEquals(listOf(movie(10), movie(13), series(15), movie(17)), got)
    }

    @Test fun fewVotesPassWithAGoodScore() {
        val today = today
        fun ok(votes: Int, rating: Double, id: MediaId = movie(1)) = RecommendationEngine.isEligible(summary(id, votes = votes, rating = rating), today)
        assertTrue(ok(49, 6.0)); assertTrue(ok(20, 7.5)); assertTrue(ok(29, 6.0, series(1)))
        assertFalse(ok(49, 5.9)); assertFalse(ok(19, 9.0)); assertFalse(ok(0, 10.0)); assertFalse(ok(29, 5.9, series(1)))
        // The old floor needs no score.
        assertTrue(ok(50, 3.0))
        // Never an unreleased one, however it is rated.
        assertFalse(RecommendationEngine.isEligible(summary(movie(2), votes = 500, rating = 9.0, year = 2027), today))
    }

    @Test fun relatedOfNonAnchorIsIgnored() {
        val p = profileOf(activity(movie(1), finished = true))
        assertTrue(RecommendationEngine.candidates(p, listOf(related(movie(2), movie(10))), emptySet(), today).isEmpty())
    }

    @Test fun genreAndPopularityBreakTies() {
        val p = profileOf(activity(movie(1), finished = true))
        val a = Scored(summary(movie(10), genres = listOf("Комедия")), 0.0)
        val b = Scored(summary(movie(11), genres = listOf("Драма")), 0.0)
        val c = Scored(summary(movie(12), votes = 5000, genres = listOf("Комедия")), 0.0)
        val ranked = RecommendationEngine.rank(listOf(a, b, c), mapOf("Драма" to 1.0)).map { it.summary.id }
        assertEquals(listOf(movie(11), movie(12), movie(10)), ranked)
        assertTrue(p.exists)
    }

    // — recommend —

    @Test fun noProfileMeansNothing() {
        val p = profileOf(activity(movie(1), fraction = 0.1f, started = true))
        assertTrue(RecommendationEngine.recommend(p, emptyMap(), listOf(related(movie(1), movie(2))), emptySet(), today).shown.isEmpty())
    }

    @Test fun anchorContributesAtMostFourTitles() {
        val p = profileOf(activity(movie(1), finished = true), activity(movie(2), favorite = true))
        val first = (10L..25L).map { movie(it) }.toTypedArray()
        val second = (30L..35L).map { movie(it) }.toTypedArray()
        val r = RecommendationEngine.recommend(p, emptyMap(), listOf(related(movie(1), *first), related(movie(2), *second)), emptySet(), today)
        val byAnchor = r.shown.groupBy { it.id.value.toLong() < 30 }
        assertEquals(4, byAnchor.getValue(true).size)
        assertEquals(4, byAnchor.getValue(false).size)
    }

    @Test fun collectionLimitAppliesWhereCollectionsAreKnown() {
        val p = profileOf(activity(movie(1), finished = true), activity(movie(2), finished = true))
        val r = RecommendationEngine.recommend(p, emptyMap(),
            listOf(related(movie(1), movie(10), movie(11), movie(12)), related(movie(2), movie(13))), emptySet(), today,
            collectionOf = { if (it.value.toLong() in 10L..12L) 99L else null })
        assertEquals(2, r.shown.count { it.id.value.toLong() in 10L..12L })
        assertTrue(movie(13) in r.shown.map { it.id })
    }

    @Test fun moviesAndSeriesFollowTheAnchorShare() {
        // Six movie anchors and two series anchors: three quarters of the 20 titles are movies.
        val acts = (1L..6L).map { activity(movie(it), finished = true) } + (7L..8L).map { activity(series(it), episodes = 3) }
        val rel = (1L..6L).map { a -> RelatedTitles(movie(a), (0L..4L).map { summary(movie(100 * a + it)) }) } +
            (7L..8L).map { a -> RelatedTitles(series(a), (0L..4L).map { summary(series(100 * a + it)) }) }
        val r = RecommendationEngine.recommend(RecommendationEngine.profile(acts, now), emptyMap(), rel, emptySet(), today)
        assertEquals(15, r.shown.count { it.id.type == MediaType.MOVIE })
        assertEquals(5, r.shown.count { it.id.type == MediaType.SERIES })
    }

    @Test fun quotaIsFilledFromTheOtherTypeWhenOneRunsOut() {
        val p = profileOf(activity(movie(1), finished = true), activity(series(2), episodes = 3))
        val rel = listOf(RelatedTitles(movie(1), (100L..103L).map { summary(movie(it)) }),
            RelatedTitles(series(2), (200L..203L).map { summary(series(it)) }))
        // Both anchors give 4 titles at most: 8 in total, nothing is lost to the quota.
        assertEquals(8, RecommendationEngine.recommend(p, emptyMap(), rel, emptySet(), today).shown.size)
    }

    @Test fun rowHasAtMostTwentyAndKeepsBestFirst() {
        val acts = (1L..8L).map { activity(movie(it), finished = true) }
        val rel = (1L..8L).map { a -> RelatedTitles(movie(a), (0L..19L).map { summary(movie(1000 * a + it)) }) }
        val r = RecommendationEngine.recommend(RecommendationEngine.profile(acts, now), emptyMap(), rel, emptySet(), today)
        assertEquals(20, r.shown.size)
        assertEquals(r.shown.map { it.id }, r.pool.map { it.summary.id }.filter { it in r.shown.map { s -> s.id } })
    }

    // — catalog —

    private val filter = CatalogFilter(MediaType.MOVIE)

    @Test fun acceptsChecksOnlyWhatTheDescriptionKnows() {
        val item = summary(movie(1), genres = listOf("Драма"), year = 2015, rating = 7.5)
        assertTrue(RecommendationEngine.accepts(filter, null, item))
        assertFalse(RecommendationEngine.accepts(filter.copy(type = MediaType.SERIES), null, item))
        assertTrue(RecommendationEngine.accepts(filter.copy(genreId = "18"), "Драма", item))
        assertFalse(RecommendationEngine.accepts(filter.copy(genreId = "35"), "Комедия", item))
        assertFalse(RecommendationEngine.accepts(filter.copy(genreId = "18"), null, item))
        assertTrue(RecommendationEngine.accepts(filter.copy(yearFrom = 2010, yearTo = 2019), null, item))
        assertFalse(RecommendationEngine.accepts(filter.copy(yearFrom = 2016), null, item))
        assertFalse(RecommendationEngine.accepts(filter.copy(yearTo = 2014), null, item))
        assertFalse(RecommendationEngine.accepts(filter.copy(yearFrom = 2010), summary(movie(2), year = null)))
        assertTrue(RecommendationEngine.accepts(filter.copy(minRating = 7.0), null, item))
        assertFalse(RecommendationEngine.accepts(filter.copy(minRating = 8.0), null, item))
        // Country and runtime are not in the short description.
        assertFalse(RecommendationEngine.accepts(filter.copy(country = "US"), null, item))
        assertFalse(RecommendationEngine.accepts(filter.copy(runtimeFrom = 90), null, item))
    }

    @Test fun subgenreFilterKeepsPoolTitlesOutOfTheCatalogSample() {
        val item = summary(movie(1), genres = listOf("Боевик"))
        // The genre alone does not prove the subgenre (a keyword set); pool titles carry no keywords.
        assertFalse(RecommendationEngine.accepts(filter.copy(genreId = "28", subgenreId = "779"), "Боевик", item))
        assertTrue(RecommendationEngine.accepts(filter.copy(genreId = "28"), "Боевик", item))
        val out = RecommendationEngine.forCatalog(
            listOf(Scored(item, 1.0)),
            listOf(summary(movie(20), genres = listOf("Боевик"))),
            emptyMap(), filter.copy(genreId = "28", subgenreId = "779"), "Боевик", emptySet(), today)
        assertEquals(listOf(movie(20)), out.map { it.id })
    }

    private fun RecommendationEngine.accepts(f: CatalogFilter, item: MediaSummary) = accepts(f, null, item)

    @Test fun catalogMergesPoolAndDiscoverWithoutRepeats() {
        val pool = listOf(Scored(summary(movie(10), genres = listOf("Драма")), 1.0), Scored(summary(movie(11)), 0.5),
            Scored(summary(movie(12), year = 2000), 2.0))
        val discover = listOf(summary(movie(20)), summary(movie(10)), summary(movie(21), genres = listOf("Драма")), summary(movie(30)))
        val out = RecommendationEngine.forCatalog(pool, discover, mapOf("Драма" to 1.0), filter.copy(yearFrom = 2010), null, setOf(movie(30)), today)
        // 12 is too old for the filter, 30 is seen; 10 comes once with its anchor score.
        assertEquals(listOf(movie(10), movie(11), movie(21), movie(20)), out.map { it.id })
    }

    @Test fun catalogDropsWhatHomeDrops() {
        val out = RecommendationEngine.forCatalog(emptyList(),
            listOf(summary(movie(1), votes = 10), summary(movie(2), year = 2027), summary(movie(3))), emptyMap(), filter, null, emptySet(), today)
        assertEquals(listOf(movie(3)), out.map { it.id })
    }

    // — collections —

    private val franchise = mapOf(movie(1) to 77L, movie(2) to 77L, movie(3) to 77L, movie(40) to 88L)
    private val inCollection: (MediaId) -> Long? = { franchise[it] }

    @Test fun anchorsOfOneCollectionBecomeOneAndFreeTheSlots() {
        val acts = listOf(activity(movie(1), finished = true), activity(movie(2), ago = 1, finished = true), activity(movie(3), ago = 2, finished = true),
            activity(movie(4), ago = 3, finished = true))
        val plain = RecommendationEngine.profile(acts, now).anchors
        assertEquals(4, plain.size)
        val merged = RecommendationEngine.profile(acts, now, inCollection).anchors
        // One anchor for the three films of collection 77, the other film stays.
        assertEquals(2, merged.size)
        val head = merged.first()
        assertEquals(movie(1), head.media)
        // Strongest (1.0) + 0.3 of the other two, but never above 1.5× the strongest.
        assertEquals(minOf(1.0 + 0.3 * plain[1].weight + 0.3 * plain[2].weight, 1.5), head.weight, 1e-9)
    }

    @Test fun mergedAnchorIsBelowTheCapForFewFilmsAndOnlyTheStrongestIsAsked() {
        val acts = listOf(activity(movie(1), finished = true), activity(movie(2), ago = 300, finished = true), activity(movie(40), ago = 200, finished = true))
        val anchors = RecommendationEngine.profile(acts, now, inCollection).anchors
        // The second film is faded to ≈ 0.03: it adds almost nothing.
        assertEquals(1.0 + 0.3 * RecommendationEngine.profile(acts, now).weights.getValue(movie(2)), anchors.first { it.media == movie(1) }.weight, 1e-9)
        assertEquals(listOf(movie(1), movie(40)), anchors.map { it.media })
    }

    @Test fun mergeKeepsTitlesWithoutCollectionAndSlotsForOthers() {
        val acts = (1L..3L).map { activity(movie(it), finished = true) } + (50L..60L).map { activity(movie(it), ago = it, finished = true) }
        val anchors = RecommendationEngine.profile(acts, now, inCollection).anchors
        assertEquals(8, anchors.size)
        assertEquals(1, anchors.count { it.media in setOf(movie(1), movie(2), movie(3)) })
    }

    private fun scored(n: Long, year: Int?, score: Double) = Scored(summary(movie(n), year = year), score, movie(1))

    @Test fun collectionKeepsTheTwoEarliestPartsWithTheBestScore() {
        val items = listOf(scored(10, 2023, 0.9), scored(11, 2012, 0.2), scored(12, 2014, 0.3), scored(13, 2013, 0.1), scored(14, 2020, 0.5))
        val collection = mapOf(movie(10) to 5L, movie(11) to 5L, movie(12) to 5L, movie(13) to 5L)
        val out = RecommendationEngine.collapseCollections(items) { collection[it] }
        // 12 and 10 are dropped (later), 11 and 13 stay — and rank by the best score of the franchise (0.9); 14 has no collection.
        assertEquals(listOf(11L, 13L, 14L), out.map { it.summary.id.value.toLong() })
        assertEquals(0.9, out[0].anchorScore, 0.0); assertEquals(0.9, out[1].anchorScore, 0.0); assertEquals(0.5, out[2].anchorScore, 0.0)
    }

    @Test fun smallCollectionsAndUnknownTitlesAreUntouched() {
        val items = listOf(scored(10, 2023, 0.9), scored(11, 2012, 0.2), scored(20, 2000, 0.1))
        val out = RecommendationEngine.collapseCollections(items) { if (it == movie(10) || it == movie(11)) 5L else null }
        assertEquals(items.map { it.summary.id }, out.map { it.summary.id })
        assertEquals(0.9, out[0].anchorScore, 0.0); assertEquals(0.2, out[1].anchorScore, 0.0)
    }

    @Test fun unknownYearGoesLast() {
        val items = listOf(scored(10, null, 0.9), scored(11, 2012, 0.2), scored(12, 2014, 0.3))
        val out = RecommendationEngine.collapseCollections(items) { 5L }
        assertEquals(listOf(11L, 12L), out.map { it.summary.id.value.toLong() })
    }

    @Test fun recommendRowShowsFirstPartsOfAFranchise() {
        val p = profileOf(activity(movie(1), finished = true))
        val parts = (100L..105L).map { summary(movie(it), year = 2010 + (it - 100).toInt()) }
        val other = (200L..203L).map { summary(movie(it), year = 2000) }
        val rel = listOf(RelatedTitles(movie(1), parts.reversed() + other))
        val withCollections = RecommendationEngine.recommend(p, emptyMap(), rel, emptySet(), today, collectionOf = { if (it.value.toLong() in 100L..105L) 9L else null })
        val shown = withCollections.shown.map { it.id.value.toLong() }
        assertEquals(listOf(100L, 101L), shown.filter { it in 100L..105L })
        // The franchise ranks at its best position: its earliest parts come first, not after the others.
        assertTrue(shown.indexOf(100L) < shown.indexOf(200L))
        // Without the collection map the later parts that TMDB lists first would fill the row.
        val plain = RecommendationEngine.recommend(p, emptyMap(), rel, emptySet(), today).shown.map { it.id.value.toLong() }
        assertEquals(4, plain.count { it in 100L..105L })
    }

    @Test fun catalogUsesOnlyKnownCollections() {
        val items = listOf(summary(movie(10), year = 2023), summary(movie(11), year = 2012), summary(movie(12), year = 2014), summary(movie(13)))
        val out = RecommendationEngine.forCatalog(emptyList(), items, emptyMap(), filter, null, emptySet(), today) { if (it.value.toLong() <= 12) 5L else null }
        assertEquals(setOf(11L, 12L, 13L), out.map { it.id.value.toLong() }.toSet())
    }
}
