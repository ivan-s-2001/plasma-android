package app.plasmatv.tv.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext

/**
 * A60-6 (пункт 1): параллельные одинаковые инспекции раздач телефона присоединяются к одному
 * загрузочному обещанию вместо повторной работы у TV.
 *
 * Повторяет проверенный полёт [app.plasmatv.core.torrentsearch.DefaultSearchCoordinator]: загрузка
 * живёт в общем масштабе и переживает отдельный запрос телефона; каждый ожидающий — подписчик;
 * когда последний подписчик уходит, загрузка отменяется. Ошибка доходит до всех подписчиков. Ключ
 * привязывает загрузку к цели engine и локатору, с которыми её создали: другой ключ начинает новую
 * загрузку, а не присоединяется к устаревшей.
 */
internal class InspectionFlights(private val scope: CoroutineScope) {
    private class Flight(val request: Deferred<*>) {
        var subscribers = 0
    }

    private val lock = Any()
    private val flights = mutableMapOf<Any, Flight>()

    @Suppress("UNCHECKED_CAST")
    suspend fun <T> await(key: Any, load: suspend () -> T): T {
        val flight = synchronized(lock) {
            val existing = flights[key]
            if (existing != null) {
                existing.subscribers++
                existing
            } else {
                Flight(scope.async(start = CoroutineStart.LAZY) { load() }).also { created ->
                    created.subscribers = 1
                    flights[key] = created
                    created.request.invokeOnCompletion {
                        synchronized(lock) { flights.remove(key, created) }
                    }
                }
            }
        }
        try {
            return (flight.request as Deferred<T>).await()
        } finally {
            val cancel = synchronized(lock) {
                --flight.subscribers == 0 && flights.remove(key, flight)
            }
            if (cancel) withContext(NonCancellable) { flight.request.cancelAndJoin() }
        }
    }
}