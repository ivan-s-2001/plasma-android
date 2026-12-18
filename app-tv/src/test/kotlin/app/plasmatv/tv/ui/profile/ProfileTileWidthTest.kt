package app.plasmatv.tv.ui.profile

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV-A59-P3-2 находка 3 (ДС 8.5, settings-profiles.html): при трёх профилях ряд — три равные
 * плитки (макет `flex:1`), плитка не растёт от длинного имени; имя читается в две строки с
 * точием, полное имя — в семантике. Прежнее правило роста плитки убрано.
 */
class ProfileTileWidthTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String): String = File(repoRoot(), path).readText()

    @Test fun `three tiles share the row and never grow from the name`() {
        val settings = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileSettings.kt")
        assertTrue("плитки равной ширины ряда", settings.contains("Modifier.width(tile)"))
        assertFalse("плитка не растёт от имени", settings.contains("rememberProfileTileWidth"))
        val design = source("ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt")
        assertFalse("правило роста убрано из дизайн-модуля", design.contains("fun profileTileWidth"))
        assertFalse("измерителя имени больше нет", design.contains("rememberTextMeasurer"))
    }

    @Test fun `a long name stays readable in two lines`() {
        val tile = source("ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt")
            .substringAfter("fun ProfileTile(").substringBefore("/** A row of tiles")
        assertTrue("имя в две строки", tile.contains("maxLines = 2"))
        assertTrue("обрезка точием", tile.contains("TextOverflow.Ellipsis"))
        assertTrue("полное имя, а не подпись плитки, в семантике", tile.contains("contentDescription = name"))
    }
}
