package app.plasmatv.tv.ui.profile

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-FIX (п.1, REV-ONB F1; решение 2026-12-11): с нижней карточки движка «вниз» ведёт на «Далее»,
 * а не на геометрически ближайшую «Назад» (карточка слева, обе кнопки футера справа). Цель одна при
 * обоих режимах движка; стрелки между карточками не переопределены и сохраняют обычный порядок.
 *
 * REV-ONB-2 (F1a): прежний юнит проверял только возвращаемый enum и проходил при удалении всей
 * привязки из композиции (мутация F1 выжила). Здесь проверка читает исходник нижней карточки: она
 * падает при удалении привязки `down = next` или смене её цели с «Далее» на «Назад».
 */
class EngineCardDownTest {

    private val source = File("src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingTorrent.kt").readText()

    @Test fun `вниз с нижней карточки движка ведёт на «Далее»`() {
        assertEquals(EngineCardDownTarget.Next, engineCardDownTarget())
    }

    @Test fun `привязка «вниз = Далее» в композиции нижней карточки не удалена и не перенаправлена`() {
        assertTrue(
            "нижняя карточка должна привязывать «вниз» к «Далее» под целью EngineCardDownTarget.Next; " +
                "без привязки фокус уходит на геометрическую «Назад»",
            Regex("engineCardDownTarget\\(\\)\\s*==\\s*EngineCardDownTarget\\.Next\\)\\s*down\\s*=\\s*next")
                .containsMatchIn(source),
        )
    }
}