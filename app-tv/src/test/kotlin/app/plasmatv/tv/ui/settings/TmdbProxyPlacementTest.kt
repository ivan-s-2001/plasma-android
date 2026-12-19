package app.plasmatv.tv.ui.settings

import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Owner 2026-12-20 (задача 202, дополнение): «Прокси TMDB» не отдельный раздел настроек — это
 * пункт внутри настроек выбранного провайдера каталога, видимый, пока выбран TMDB; у страницы
 * свой хлебные крошки «Каталог › Прокси TMDB», «Назад» возвращает фокус на строку-пункт.
 */
class TmdbProxyPlacementTest {
    private fun source(name: String): String {
        val folder = listOf("src/main/kotlin/app/plasmatv/tv/ui/settings", "app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings")
            .map(::File).first { it.isDirectory }
        return File(folder, name).readText()
    }

    @Test fun `the settings root has no TMDB proxy section`() {
        val screen = source("SettingsScreen.kt")
        assertTrue("TMDB_PROXY must not be a section", Regex("""TMDB_PROXY\(""").find(screen) == null)
        assertTrue("no TMDB_PROXY branch may remain", "Section.TMDB_PROXY" !in screen)
    }

    @Test fun `the proxy page is nested under the catalog section`() {
        assertTrue("crumb parent: catalog", "parent = text(R.string.settings_section_catalog)" in source("TmdbProxySection.kt"))
        val screen = source("SettingsScreen.kt")
        assertTrue("opened from the catalog page", "onOpenTmdbProxy" in screen)
        assertTrue("only while TMDB is selected", "MediaId.TMDB" in screen)
        assertTrue("Back returns to the opening row", "returnToTmdbProxy" in screen)
    }

    private val base = AppSettings("key", "tmdb", emptyMap(), "", "", "", "")

    @Test fun `the catalog row summarizes the pinned mode`() {
        fun summary(s: AppSettings): String = tmdbProxySummary(s) { it.toString() }
        assertEquals(R.string.settings_status_tmdb_direct.toString(), summary(base.copy(tmdbApiMode = TmdbSourceMode.DIRECT)))
        assertEquals(R.string.settings_status_tmdb_chosen.toString(), summary(base.copy(tmdbApiMode = TmdbSourceMode.CHOSEN)))
        assertEquals(R.string.settings_status_tmdb_proxy_custom.toString(), summary(base.copy(tmdbProxyUrl = "https://x.example/")))
        assertEquals(R.string.search_servers_auto.toString(), summary(base))
    }
}