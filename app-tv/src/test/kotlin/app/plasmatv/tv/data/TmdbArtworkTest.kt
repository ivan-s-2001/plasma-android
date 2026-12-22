package app.plasmatv.tv.data

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.profile.watchNextPoster
import app.plasmatv.tv.data.recommendations.RecoJson
import app.plasmatv.tv.data.recommendations.StoredTitle
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TmdbArtworkTest {
    private fun title(base: String = "https://old.example/prefix") = MediaSummary(
        MediaId.tmdb(MediaType.MOVIE, 1), "Фильм", null, 2026, null, emptyList(), null,
        Artwork("$base/t/p/w342/poster.jpg", "$base/t/p/w1280/backdrop.jpg"))

    @Test fun customPrefixRetainsArtworkWhenStored() {
        assertEquals("/poster.jpg", tmdbImagePath("https://custom.example/images/w342/poster.jpg"))
    }

    @Test fun legacyFavoritesReadWithoutRewritingAndNewFavoritesStorePaths() {
        val saved = SavedFavorite.of(title())
        assertEquals("/poster.jpg", saved.poster)
        assertEquals("/backdrop.jpg", saved.backdrop)
        val legacy = Json.encodeToString(SavedFavorite.serializer(), saved.copy(
            poster = title().artwork.posterUrl, backdrop = title().artwork.backdropUrl))
        val read = Json.decodeFromString(SavedFavorite.serializer(), legacy).summary()!!
        assertEquals("/poster.jpg", read.artwork.posterUrl)
        for (imageBase in listOf("", "https://new.example/root/t/p/", "https://another.example/t/p/")) {
            val current = read.currentArtwork(imageBase)
            val base = imageBase.ifEmpty { "https://image.tmdb.org/t/p/" }.trimEnd('/')
            assertEquals("$base/w342/poster.jpg", current.artwork.posterUrl)
            assertEquals("$base/w1280/backdrop.jpg", current.artwork.backdropUrl)
        }
        assertTrue(legacy.contains("old.example")) // Input remains untouched: read migration only.
    }

    @Test fun relatedAndRecommendationStorageDiscardOldBaseOnReadAndWrite() {
        val encoded = RecoJson.encodeTitles(listOf(title()))
        assertFalse(encoded.contains("old.example"))
        val legacy = Json.encodeToString(StoredTitle.serializer(), StoredTitle.of(title()).copy(
            poster = "https://old.example/prefix/t/p/original/poster.jpg"))
        val decoded = RecoJson.decodeTitles("[$legacy]")!!.single()
        assertEquals("/poster.jpg", decoded.artwork.posterUrl)
        assertEquals("https://new.example/root/t/p/w342/poster.jpg", decoded.currentArtwork("https://new.example/root/t/p/").artwork.posterUrl)
        assertEquals("https://image.tmdb.org/t/p/w342/poster.jpg", decoded.currentArtwork("").artwork.posterUrl)
    }

    @Test fun watchNextRebasesStoredSummaryForTheCurrentImageMirror() {
        val cached = title().storedArtwork()
        assertEquals("https://new.example/root/t/p/w342/poster.jpg", watchNextPoster(cached, "https://new.example/root/t/p/"))
        assertEquals("https://image.tmdb.org/t/p/w342/poster.jpg", watchNextPoster(cached, ""))
        assertNull(watchNextPoster(cached, null))
        assertEquals("https://new.example/root/t/p/w342/poster.jpg", watchNextPoster(null,
            "https://new.example/root/t/p/", title().artwork.posterUrl, title().id))
        assertNull(watchNextPoster(null,
            null, title().artwork.posterUrl, title().id))
        assertNull(watchNextPoster(null, "https://new.example"))
    }

    @Test fun mergedPosterIsNotLostOrSentToTheTmdbMirror() {
        val kpPoster = "https://kinopoiskapiunofficial.tech/images/posters/kp/123.jpg"
        val merged = title().copy(artwork = Artwork(kpPoster + "?token=discarded", null))
        assertEquals(kpPoster, merged.storedArtwork().artwork.posterUrl)
        assertEquals(kpPoster, merged.storedArtwork().currentArtwork("https://mirror.example").artwork.posterUrl)
        assertEquals(kpPoster, merged.storedArtwork().currentArtwork(null).artwork.posterUrl)
        assertNull(tmdbImagePath("https://unrelated.example/poster.jpg"))
    }

    @Test fun nonTmdbAndMissingImagesKeepTheirContract() {
        val other = title().copy(id = MediaId("other", MediaType.MOVIE, "1"))
        assertEquals(other, other.storedArtwork().currentArtwork("https://new.example"))
        assertNull(tmdbImageUrl(null, "", "w300"))
        assertEquals("/image.jpg", tmdbImagePath("https://old.example/prefix/t/p/w300/image.jpg?token=discarded#fragment"))
        assertEquals("https://new.example/path/t/p/w300/image.jpg", tmdbImageUrl("/image.jpg", "https://new.example/path/t/p/", "w300"))
    }
}
