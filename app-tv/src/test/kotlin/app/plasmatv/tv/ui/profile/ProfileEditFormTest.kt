package app.plasmatv.tv.ui.profile

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A59-P4, пункт 3 (18-design-system.md 8.20, mockup profile-edit.html): форма «Изменить профиль» —
 * меню остаётся (страница шелла, а не окно поверх него), поля от 112 dp, имя — поле ввода,
 * иконки замка/корзины/галочки, язык — «… · у каждого профиля свой».
 */
class ProfileEditFormTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String): String = File(repoRoot(), path).readText()

    /** Тело формы ProfileForm — от объявления до конца функции. */
    private fun profileForm(): String {
        val src = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileScreen.kt")
        val start = src.indexOf("private fun ProfileForm(")
        assertTrue("ProfileForm найдена", start >= 0)
        return src.substring(start, src.indexOf("internal val languages", start))
    }

    @Test fun `the form keeps the menu and puts the fields at the content margin`() {
        val settings = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt")
        assertTrue("правка профиля — страница шелла, меню остаётся", settings.contains("ProfileScreen(container"))
        val profileSettings = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileSettings.kt")
        assertFalse("настройки не открывают окно поверх шелла", profileSettings.contains("ProfileOverlay("))
        val form = profileForm()
        assertTrue("поля от 112 dp (макет 224 px)", form.contains("PlasmaSpace.ContentStart"))
        assertFalse("не отступ онбординга 80 dp", form.contains("PlasmaOnboarding.Margin"))
    }

    @Test fun `the name is a real input field`() {
        val form = profileForm()
        assertTrue("имя — поле ввода (макет — label с курсором)", form.contains("NameField("))
        assertFalse("имя не строка с шевроном-редактором", form.contains("SettingField(copy(R.string.profile_name"))
    }

    @Test fun `the form carries the lock, trash and check icons`() {
        val form = profileForm()
        assertTrue("замок у ПИН-кода", form.contains("PlasmaIcon.Lock"))
        assertTrue("корзина у «Удалить профиль»", form.contains("PlasmaIcon.Trash"))
        assertTrue("галочка у «Сохранить»", form.contains("PlasmaIcon.Check"))
        val icons = source("ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt")
        assertTrue("PlasmaIcon.Lock есть в дизайн-модуле", icons.contains("Lock(R.drawable.ic_lock)"))
        assertTrue("иконка замка нарисована", File(repoRoot(), "ui/design/src/main/res/drawable/ic_lock.xml").exists())
    }

    @Test fun `the bottom focus frame has a safe inset`() {
        assertTrue("форма оставляет место под нижней рамкой фокуса",
            profileForm().contains("bottom = PlasmaSpace.SafeTop"))
    }

    @Test fun `the language row says every profile has its own`() {
        val form = profileForm()
        assertTrue("подпись языка — «у каждого профиля свой»", form.contains("R.string.profile_language_own"))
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
        assertTrue("нет строки profile_language_own в русском", ru.containsKey("profile_language_own"))
        assertTrue("нет строки profile_language_own в английском", en.containsKey("profile_language_own"))
        assertTrue("по-русски с кириллицей", cyrillic.containsMatchIn(ru.getValue("profile_language_own")))
        assertFalse("по-английски без кириллицы", cyrillic.containsMatchIn(en.getValue("profile_language_own")))
    }
}
