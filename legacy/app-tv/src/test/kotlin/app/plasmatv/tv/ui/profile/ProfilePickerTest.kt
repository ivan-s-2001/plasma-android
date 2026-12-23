package app.plasmatv.tv.ui.profile

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A59-P4, пункт 4 (18-design-system.md 8.20, mockup profile-pick.html): «Кто смотрит?» —
 * «Управлять профилями» с иконка-карандаш, заголовок выше (смещение центра к верху),
 * подпись «Последним смотрел …» в обоих языках.
 */
class ProfilePickerTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String): String = File(repoRoot(), path).readText()

    @Test fun `the manage button carries the pencil icon`() {
        val picker = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileScreen.kt")
            .substringAfter("private fun ProfilePicker(")
        assertTrue("«Управлять профилями» — с карандашом (макет)", picker.contains("PlasmaIcon.Edit"))
        val icons = source("ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt")
        assertTrue("PlasmaIcon.Edit есть в дизайн-модуле", icons.contains("Edit(R.drawable.ic_edit)"))
        assertTrue("иконка карандаша нарисована", File(repoRoot(), "ui/design/src/main/res/drawable/ic_edit.xml").exists())
    }

    @Test fun `the subtitle says last watched in both languages`() {
        val cyrillic = Regex("[А-Яа-яЁё]")
        fun read(folder: String): Map<String, String> {
            val dir = File(repoRoot(), "app-tv/src/main/res/$folder")
            val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            val out = mutableMapOf<String, String>()
            for (file in dir.listFiles { f -> f.name.endsWith("strings.xml") }.orEmpty()) {
                val root = parser.parse(file).documentElement
                for (i in 0 until root.childNodes.length) {
                    val node = root.childNodes.item(i) as? org.w3c.dom.Element ?: continue
                    out[node.getAttribute("name")] = node.textContent
                }
            }
            return out
        }
        val ru = read("values"); val en = read("values-en")
        assertTrue("RU: «Последним смотрел …»", ru.getValue("profile_last").startsWith("Последним смотрел"))
        assertFalse("RU: без «Последний профиль ·»", ru.getValue("profile_last").contains("Последний профиль"))
        assertTrue("EN: «Last watched …»", en.getValue("profile_last").startsWith("Last watched"))
        assertFalse("EN: без «Last profile ·»", en.getValue("profile_last").contains("Last profile"))
        assertTrue(cyrillic.containsMatchIn(ru.getValue("profile_last")))
        assertFalse(cyrillic.containsMatchIn(en.getValue("profile_last")))
    }

    @Test fun `the title sits above the centre, as in the mockup`() {
        val picker = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileScreen.kt")
            .substringAfter("private fun ProfilePicker(").substringBefore("private fun ProfileTile(")
        // Заголовок остаётся на месте, кнопку опускает отдельный отступ к её позиции в макете (F4).
        assertTrue("верхний разделитель сохраняет положение заголовка", picker.contains("weight(2f)"))
        assertTrue("нижний разделитель сохраняет положение заголовка", picker.contains("weight(3f)"))
        assertTrue("кнопка смещена отдельно", picker.contains("Spacer(Modifier.height(PlasmaSpace.x16))"))
        assertTrue("заголовок и плитки — ритм макета (x10 после подписи)", picker.contains("PlasmaSpace.x10"))
    }

    @Test fun `settings keeps the edited profile focus anchor while the settings page is replaced`() {
        val screen = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt")
        val page = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileSettings.kt")
        assertTrue("якорь плитки хранится в SettingsScreen", screen.contains("profileFocusId"))
        assertTrue("якорь передаётся обратно в ProfileSettings", screen.contains("lastAnchor = profileFocusId"))
        assertFalse("якорь не теряется вместе с ProfileSettings", page.contains("var lastAnchor by rememberSaveable"))
    }
}
