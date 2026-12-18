package app.plasmatv.tv.remote

import app.plasmatv.core.model.media.*
import app.plasmatv.remote.protocol.ErrorCode
import org.junit.Assert.*
import org.junit.Test

class CatalogCommandsTest {
    @Test fun summaryKeepsCatalogIdentityAndRating() {
        val id = MediaId.tmdb(MediaType.SERIES, 123)
        val summary = MediaSummary(id, "Очень длинное русское название сериала", null, 2025, null, emptyList(),
            Rating("tmdb", 7.1, 400), Artwork("https://images.example/poster.jpg", null)).remote()
        assertEquals(id.key, summary.mediaKey)
        assertEquals(app.plasmatv.remote.protocol.MediaType.tv, summary.type)
        assertEquals(7.1, summary.tmdbRating!!, 0.001)
    }
    @Test fun catalogErrorsMapToWireCodesWithoutExceptionText() {
        assertEquals(ErrorCode.NOT_CONFIGURED, remoteError(CatalogException(CatalogError.NotConfigured)).code)
        assertEquals(ErrorCode.NOT_FOUND, remoteError(CatalogException(CatalogError.NotFound)).code)
        assertEquals(ErrorCode.TIMEOUT, remoteError(CatalogException(CatalogError.Timeout)).code)
        assertEquals(ErrorCode.RATE_LIMITED, remoteError(CatalogException(CatalogError.RateLimited(5))).code)
    }
}
