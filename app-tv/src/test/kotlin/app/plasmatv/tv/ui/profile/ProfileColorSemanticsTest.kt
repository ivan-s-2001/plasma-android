package app.plasmatv.tv.ui.profile

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-FIX (п.5, REV-ONB F5; N7): круги цвета на шаге 3 описываются для экранного диктора именем на
 * языке интерфейса ([colorName]), а не англ. ключом палитры. Мутация M3 (`contentDescription =
 * option.name`) выживала, потому что ресурсы в обеих локалях остались, а [ProfileColorStringsTest]
 * читал только XML. Здесь проверка читает привязку семантики кнопки цвета в исходнике и падает при
 * возврате ключа палитры.
 */
class ProfileColorSemanticsTest {

    private val source = File("src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingComponents.kt").readText()

    @Test fun `кнопка цвета описывается локализованным именем, а не ключом палитры`() {
        assertTrue("contentDescription кнопки цвета должен строиться через colorName (N7)",
            Regex("contentDescription\\s*=\\s*colorName\\(").containsMatchIn(source))
        assertFalse("contentDescription не должен возвращаться к ключу палитры option.name (N7)",
            Regex("contentDescription\\s*=\\s*option\\.name").containsMatchIn(source))
    }
}