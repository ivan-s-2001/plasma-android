package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.data.DiscoveredServer
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-FIX (п.2, REV-ONB F2): проверка через точку запуска поиска. Мутация M1 (удаление выхода перед
 * `discover()` при встроенном движке) выживала, потому что существующие тесты вызывали булеву функцию
 * `torrentServerPanelShown` напрямую и пропускали проверку в корутине. Здесь запуск идёт через
 * [discoverServersForPanel]: при встроенном движке поиск не запускается, при внешнем — запускается,
 * отмена прерывает запущенный поиск (переключение режима отменяет его).
 *
 * REV-ONB-2 (F2a): отмена сама по себе не доказывает, что смена режима прерывает поиск — эффект
 * `produceState` привязан к режиму ключом `external`. Если ключ убрать, при external → embedded активный
 * поиск продолжится, хотя панель исчезнет. Здесь проверка читает исходник и падает без ключа режима.
 */
class TorrentDiscoveryLaunchTest {

    private val source = File("src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingTorrent.kt").readText()

    @Test fun `при встроенном движке поиск в сети не запускается`() = runBlocking {
        var launches = 0
        val result = discoverServersForPanel(external = false) { launches++; emptyList() }
        assertEquals("поиск не должен запускаться при скрытой панели", 0, launches)
        assertNull(result)
    }

    @Test fun `при внешнем движке поиск запускается и результат возвращается`() = runBlocking {
        var launches = 0
        val servers = listOf(DiscoveredServer("MatriX", "http://host:8090", "141"))
        val result = discoverServersForPanel(external = true) { launches++; servers }
        assertEquals(1, launches)
        assertEquals(servers, result)
    }

    @Test fun `ошибка поиска не рушит шаг`() = runBlocking {
        val result = discoverServersForPanel(external = true) { throw IllegalStateException("нет сети") }
        assertEquals(emptyList<DiscoveredServer>(), result)
    }

    @Test fun `отмена прерывает запущенный поиск`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val job = launch {
            discoverServersForPanel(external = true) {
                started.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        started.await() // поиск действительно запущен и ждёт результата
        job.cancelAndJoin()
        assertTrue("отмена должна прервать ожидание поиска", stopped.isCompleted)
    }

    @Test fun `поиск шага 4 привязан к режиму движка — смена режима отменяет поиск`() {
        assertTrue(
            "produceState поиска должен быть привязан к режиму ключом external: без ключа смена режима " +
                "external → embedded не отменяет запущенный поиск",
            Regex("produceState<List<DiscoveredServer>\\?>\\s*\\(\\s*null\\s*,\\s*external\\s*\\)")
                .containsMatchIn(source),
        )
    }
}