package app.plasmatv.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** A59-P1 L5: the footer of the filter sheets never shows a «считаем…» placeholder; the count joins it when known. */
class AppliedFooterTest {
    @Test fun `while the count is unknown the footer is the fixed phrase`() {
        assertEquals("Применяется сразу", appliedFooter("Применяется сразу", null))
    }

    @Test fun `the phrase is the one of the language, not a literal`() {
        assertEquals("Applies at once · found: 44", appliedFooter("Applies at once", "found: 44"))
    }

    @Test fun `the count is appended`() {
        assertEquals("Применяется сразу · найдено: 44", appliedFooter("Применяется сразу", "найдено: 44"))
    }
}
