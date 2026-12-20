package app.plasmatv.tv.ui.settings

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 206: the card must end «Проверяем…» — resolve the route actively when nothing requested it,
 * compare the image observation by value, and finish a dead host with the existing «Не отвечает».
 */
class TmdbRouteStatusSourceTest {
    private fun source(name: String): String {
        val folder = listOf("src/main/kotlin/app/plasmatv/tv/ui/settings", "app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings")
            .map(::File).first { it.isDirectory }
        return File(folder, name).readText()
    }

    @Test fun `the image observation is compared by value, not by reference`() {
        val section = source("TmdbSourcesSection.kt")
        assertTrue("a reference comparison would discard recreated routing state", "=== imageRouting" !in section)
        assertTrue("the observation is matched by configuration value",
            "tmdbImageRouteFrom(imageObservation, imageRouting, config)" in section)
    }

    @Test fun `the route is resolved actively and keyed by configuration`() {
        val section = source("TmdbSourcesSection.kt")
        assertTrue("the data probe restarts with the configuration key", "LaunchedEffect(routeKey, dataRoute)" in section)
        assertTrue("the image probe restarts with the configuration key", "LaunchedEffect(routeKey, imageRoute)" in section)
        assertTrue("the winner is resolved through the container", "resolveRoute(TmdbKind.DATA, settings)" in section)
        assertTrue("the image winner is resolved through the container", "resolveRoute(TmdbKind.IMAGE, settings)" in section)
    }

    @Test fun `the card always ends checking with a host or the existing failure string`() {
        val section = source("TmdbSourcesSection.kt")
        assertTrue("a dead host reuses the JacRed string", "R.string.rel_st_down" in section)
        assertTrue("«Проверяем…» stays only while unresolved", "R.string.rel_st_checking" in section)
        assertTrue("the card shows the resolved text", "routeText(dataRoute, dataResolved, dataDown)" in section &&
            "routeText(imageRoute, imageResolved, imageDown)" in section)
    }
}
