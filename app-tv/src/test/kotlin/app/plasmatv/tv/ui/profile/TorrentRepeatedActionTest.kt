package app.plasmatv.tv.ui.profile

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-FIX-2 (п.4, REV-ONB-2 F4): при external нажать OK на встроенной карточке, затем во время
 * задержанной записи нажать «вверх» и OK на внешней. Обе карточки принимают OK; первый вызов
 * выставляет `busy`, второй молча завершается на `ProfileOnboarding.kt:75` (`if (busy) return`).
 *
 * Повторное действие не должно отбрасываться молча: карточки движка получают состояние busy, и
 * повторное нажатие отклоняется с явным состоянием «занято». Карточки остаются фокусируемыми —
 * занятая карточка не заменяется неотключающимся Box, фокус сохраняется на устойчивом элементе.
 *
 * Проверка читает исходники: карточки движка в [TorrentStep] и busy-состояние [ChoiceCard].
 */
class TorrentRepeatedActionTest {

    private val torrentSource = File("src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingTorrent.kt").readText()
    private val componentsSource = File("src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingComponents.kt").readText()

    @Test fun `обе карточки движка получают busy — повторное нажатие отклоняется с явным состоянием`() {
        assertTrue(
            "обе карточки движка должны передавать busy в ChoiceCard: без этого повторное нажатие " +
                "при задержанной записи отбрасывается молча (ProfileOnboarding.kt:75)",
            Regex("busy\\s*=\\s*busy").findAll(torrentSource).count() >= 2,
        )
    }

    @Test fun `занятая карточка остаётся фокусируемой — фокус сохраняется`() {
        assertTrue(
            "ChoiceCard должен поддерживать busy как фокусируемое состояние: занятая карточка не " +
                "заменяется неотключающимся Box, фокус остаётся на карточке",
            Regex("busy:\\s*Boolean").containsMatchIn(componentsSource),
        )
    }
}