package app.plasmatv.core.model.media

import org.junit.Assert.*
import org.junit.Test

class MediaIdentityIndexTest {
    private val t = MediaId.tmdb(MediaType.MOVIE, 11)
    private val k = MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "22")
    private val series = k.copy(type = MediaType.SERIES)

    @Test fun noGuessOrMissingSourceCanCreateAlias() {
        val single = MediaIdentityIndex().observe(t, "tt1234567")
        assertEquals(setOf(t), single.aliases(t))
        assertEquals(setOf(k), single.aliases(k))
        assertEquals(single, single.observe(k, null))
        assertEquals(single, single.observePair(t, "tt1234567", k, "tt9999999"))
        assertEquals(single, single.observePair(t, "tt1234567", series, "tt1234567"))
    }

    @Test fun matchingIndependentObservationsJoinBothProviderIds() {
        val index = MediaIdentityIndex().observe(t, "tt1234567").observe(k, "tt1234567").observe(series, "tt1234567")
        val restored = MediaIdentityIndex(index.observations)
        assertEquals(setOf(t, k), restored.aliases(t))
        assertEquals(setOf(t, k), restored.aliases(k))
        assertEquals(t, restored.canonical(k))
        assertEquals(series, restored.canonical(series))
        assertEquals(setOf(t.key, k.key), restored.aliasesForEntity(k.key))
    }

    @Test fun duplicateProviderIdOrContradictoryImdbQuarantinesAlias() {
        val linked = MediaIdentityIndex().observePair(t, "tt1234567", k, "tt1234567")
        assertEquals(setOf(t,k), linked.aliases(k))
        val duplicate = linked.observe(k.copy(value = "99"), "tt1234567")
        assertEquals(setOf(k), duplicate.aliases(k))
        assertEquals(setOf(t), duplicate.aliases(t))
        val contradiction = linked.observe(t, "tt9999999")
        assertEquals(setOf(k), contradiction.aliases(k))
        assertEquals(setOf(t), contradiction.aliases(t))
    }

    @Test fun episodeKeyCanFollowVerifiedSeriesButPreservesEpisodeNumber() {
        val tv = t.copy(type = MediaType.SERIES)
        val index = MediaIdentityIndex().observePair(tv, "tt1234567", series, "tt1234567")
        assertEquals(setOf("${series.key}/s2e3"), index.aliasesForEntity("${series.key}/s2e3"))
        assertEquals(setOf("${tv.key}/s2e3", "${series.key}/s2e3"), index.aliasesForExactFile("${series.key}/s2e3"))
        assertEquals("file:${series.key}", index.canonicalEntity("file:${series.key}"))
        assertEquals(series, index.navigation(tv, setOf(MediaId.KINOPOISK)))
        assertEquals(tv, index.navigation(tv, setOf(MediaId.TMDB, MediaId.KINOPOISK)))
    }
}
