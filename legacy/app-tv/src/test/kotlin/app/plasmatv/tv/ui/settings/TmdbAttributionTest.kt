package app.plasmatv.tv.ui.settings

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A38-ATTR: TMDB-атрибуция в «Настройки → О приложении» (решение владельца 2026-11-29,
 * docs/11-decisions.md; макет settings-about.html): логотип — официальный ассет TMDB из
 * docs/design/brand/third-party, notice продублирован на обоих языках интерфейса. Compose-тестов
 * на JVM здесь нет, поэтому тест сторожит исходники и файловые строки, как
 * [app.plasmatv.tv.ui.home.HomeUiLanguageTest] и [app.plasmatv.tv.remote.settings.TvStrings].
 */
class TmdbAttributionTest {
    /** Строки ресурсов обоих языковых каталогов, как в [app.plasmatv.tv.remote.settings.TvStrings]. */
    private fun strings(folder: String): Map<String, String> {
        val dir = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return dir.listFiles { f -> f.extension == "xml" }.orEmpty().flatMap { file ->
            val nodes = parser.parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }.map { it.getAttribute("name") to it.textContent }
        }.toMap()
    }

    /** Файл из каталога модуля или из корня репозитория — откуда бы тест ни запускался. */
    private fun file(vararg candidates: String): File =
        candidates.map(::File).first { it.isFile }

    @Test fun `the notice exists in both languages and is not empty`() {
        val ru = strings("values")["tmdb_attribution"]
        val en = strings("values-en")["tmdb_attribution"]
        assertNotNull("нет строки tmdb_attribution в values/", ru)
        assertNotNull("нет перевода tmdb_attribution в values-en/", en)
        assertTrue("tmdb_attribution по-русски пустой", ru!!.isNotBlank())
        assertTrue("tmdb_attribution по-английски пустой", en!!.isNotBlank())
    }

    @Test fun `the Russian notice is the words of the mockup`() {
        val mock = file("../../docs/design/design/screens/settings-about.html", "../docs/design/design/screens/settings-about.html")
        val text = Regex("""class="tmdb-attribution".*?<p[^>]*>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
            .find(mock.readText())!!.groupValues[1]
        assertEquals(text, strings("values").getValue("tmdb_attribution"))
    }

    @Test fun `the English notice carries the sentence TMDB requires`() {
        assertTrue("английский notice без формулировки TMDB",
            strings("values-en").getValue("tmdb_attribution")
                .contains("This product uses the TMDB API but is not endorsed or certified by TMDB."))
    }

    @Test fun `the About screen draws the logo and the notice`() {
        val source = file("src/main/kotlin/app/plasmatv/tv/ui/settings/AboutSection.kt",
            "app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/AboutSection.kt").readText()
        assertTrue("AboutSection не рисует notice TMDB", "R.string.tmdb_attribution" in source)
        assertTrue("AboutSection не рисует логотип TMDB", "R.drawable.tmdb_logo_primary_short" in source)
        assertTrue("ассет логотипа TMDB отсутствует",
            file("src/main/res/drawable/tmdb_logo_primary_short.xml", "app-tv/src/main/res/drawable/tmdb_logo_primary_short.xml").isFile)
    }

    @Test fun `the logo asset is the official TMDB brand path`() {
        val svg = file("../../docs/design/brand/third-party/tmdb/tmdb-logo-primary-short.svg",
            "../docs/design/brand/third-party/tmdb/tmdb-logo-primary-short.svg")
        val drawable = file("src/main/res/drawable/tmdb_logo_primary_short.xml",
            "app-tv/src/main/res/drawable/tmdb_logo_primary_short.xml")
        val brand = Regex("""<path class="cls-1" d="([^"]+)"""").find(svg.readText())!!.groupValues[1]
        val drawn = Regex("""android:pathData="([^"]+)"""").find(drawable.readText())!!.groupValues[1]
        assertEquals("логотип в приложении должен совпадать с бренд-ассетом TMDB", brand, drawn)
    }
}