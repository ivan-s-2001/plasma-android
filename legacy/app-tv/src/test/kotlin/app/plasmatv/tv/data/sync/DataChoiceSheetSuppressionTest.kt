package app.plasmatv.tv.data.sync

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * REV-SYNC P1-2в: подавление модального окна заканчивается вместе с листом настроек — в том числе когда
 * экран уничтожен, пока лист данных открыт. Чистая логика [DataChoiceSheetSuppression]; Compose-привязка
 * (LaunchedEffect(report) + DisposableEffect(dispose)) проверяется на эмуляторе, JVM здесь не гонит Compose.
 */
class DataChoiceSheetSuppressionTest {

    /** Лист данных открыт — подавление активно. */
    @Test fun anOpenDataSheetSuppressesTheModal() = runBlocking {
        val suppression = DataChoiceSheetSuppression()
        suppression.report(sheetIsData = true)
        assertTrue(suppression.open.first())
    }

    /** Лист закрыт (или другой лист) — подавления нет. */
    @Test fun aClosedSheetDoesNotSuppress() = runBlocking {
        val suppression = DataChoiceSheetSuppression()
        suppression.report(sheetIsData = true)
        suppression.report(sheetIsData = false)
        assertFalse(suppression.open.first())
    }

    /** Экран уничтожен с открытым листом — подавление должно закончиться, а не остаться true. */
    @Test fun disposingEndsSuppressionEvenWithTheSheetOpen() = runBlocking {
        val suppression = DataChoiceSheetSuppression()
        suppression.report(sheetIsData = true)
        assertTrue("лист открыт — подавление активно", suppression.open.first())
        suppression.dispose()
        assertFalse("уничтожение экрана снимает подавление", suppression.open.first())
    }

    /** Повторное уничтожение безопасно. */
    @Test fun disposingTwiceStaysClosed() = runBlocking {
        val suppression = DataChoiceSheetSuppression()
        suppression.report(sheetIsData = true)
        suppression.dispose()
        suppression.dispose()
        assertFalse(suppression.open.first())
    }
}