package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

/**
 * 8b (owner decision 2026-12-10): the mandatory dataset-switch question. Logic tests for the states
 * the queue names: launch with a pending choice, appearance at runtime, player/onboarding suppression
 * and the show after, «Назад» not closing, one answer for several clouds of one group, error and
 * retry, and no network. The window itself (focus, Back) is the Compose layer; here the dismiss path
 * is what matters — only «Продолжить без синхронизации» with no network closes it.
 */
class DatasetSwitchPromptTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun longApplyExceedingFiveMinutesStaysWorkingWithProgressAndCompletes() = runTest {
        val progress = kotlinx.coroutines.flow.MutableStateFlow<app.plasmatv.core.sync.TransferProgress?>(null)
        val seen = mutableListOf<app.plasmatv.core.sync.TransferProgress?>()
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(DatasetSwitchPrompt.Waiting("google", "Google Drive", "long-apply") {
            for (step in 1..5) {
                kotlinx.coroutines.delay(60_000L)
                progress.value = app.plasmatv.core.sync.TransferProgress(step, 5)
            }
        }), suppressed = false, networkAvailable = true)
        val applying = launch { prompt.answerShown(useCloud = true) }
        runCurrent()
        assertEquals(DatasetSwitchPrompt.Phase.WORKING, prompt.state.value.phase)
        seen += progress.value
        for (minute in 1..4) {
            advanceTimeBy(60_000L)
            runCurrent()
            assertEquals("minute $minute must stay WORKING without a 60s timeout",
                DatasetSwitchPrompt.Phase.WORKING, prompt.state.value.phase)
            assertFalse("long apply must not complete early at minute $minute", applying.isCompleted)
            seen += progress.value
        }
        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue("apply completes after 5 minutes when work finishes", applying.isCompleted)
        applying.join()
        seen += progress.value
        assertEquals(DatasetSwitchPrompt.Phase.HIDDEN, prompt.state.value.phase)
        assertEquals(
            listOf(null,
                app.plasmatv.core.sync.TransferProgress(1, 5),
                app.plasmatv.core.sync.TransferProgress(2, 5),
                app.plasmatv.core.sync.TransferProgress(3, 5),
                app.plasmatv.core.sync.TransferProgress(4, 5),
                app.plasmatv.core.sync.TransferProgress(5, 5)),
            seen,
        )
    }

    @Test fun transportTimeoutFailsWithTimeoutAndRetryCanSucceed() = runTest {
        var attempts = 0
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(DatasetSwitchPrompt.Waiting("google", "Google Drive", "timeout") {
            attempts++
            if (attempts == 1) throw java.net.SocketTimeoutException("read timed out")
        }), suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        assertEquals(DatasetSwitchPrompt.Phase.FAILED, prompt.state.value.phase)
        assertEquals(SyncError.TIMEOUT, prompt.state.value.error)
        assertTrue("transport timeout offers offline continuation", prompt.state.value.offline)
        prompt.retryShown()
        assertEquals(2, attempts)
        assertEquals(DatasetSwitchPrompt.Phase.HIDDEN, prompt.state.value.phase)
    }

    @Test fun chooseRetryAndOfflineDispatchAreIgnoredDuringExternalWork() = runBlocking {
        var chooseCalls = 0
        val choosePrompt = DatasetSwitchPrompt()
        choosePrompt.update(listOf(DatasetSwitchPrompt.Waiting("google", "Google", "choose") { chooseCalls++ }), false, true)
        val chooseQuestion = requireNotNull(choosePrompt.state.value.question)
        choosePrompt.beginLoading(chooseQuestion)
        choosePrompt.dispatch(DatasetSwitchPrompt.Action.Choose(chooseQuestion, true))
        assertEquals(0, chooseCalls)
        choosePrompt.endLoading(chooseQuestion)
        assertEquals(DatasetSwitchPrompt.Phase.ASKING, choosePrompt.state.value.phase)

        var retryCalls = 0
        val retryPrompt = DatasetSwitchPrompt()
        retryPrompt.update(listOf(DatasetSwitchPrompt.Waiting("google", "Google", "retry") {
            retryCalls++
            throw SyncFailure(SyncError.STORAGE)
        }), false, true)
        retryPrompt.answerShown(true)
        val retryQuestion = requireNotNull(retryPrompt.state.value.question)
        retryPrompt.beginLoading(retryQuestion)
        retryPrompt.dispatch(DatasetSwitchPrompt.Action.Retry(retryQuestion))
        assertEquals(1, retryCalls)
        retryPrompt.endLoading(retryQuestion)
        assertEquals(DatasetSwitchPrompt.Phase.FAILED, retryPrompt.state.value.phase)

        val offlinePrompt = DatasetSwitchPrompt()
        offlinePrompt.update(listOf(cloud("google", "Google", "offline")), false, false)
        val offlineQuestion = requireNotNull(offlinePrompt.state.value.question)
        offlinePrompt.beginLoading(offlineQuestion)
        offlinePrompt.dispatch(DatasetSwitchPrompt.Action.ContinueOffline(offlineQuestion))
        offlinePrompt.endLoading(offlineQuestion)
        assertEquals(DatasetSwitchPrompt.Phase.ASKING, offlinePrompt.state.value.phase)
    }

    private val calls = mutableListOf<Pair<String, Boolean>>()

    private fun cloud(key: String, title: String, group: String?, fail: SyncError? = null) =
        DatasetSwitchPrompt.Waiting(key, title, group) { useCloud ->
            calls += key to useCloud
            if (fail != null) throw SyncFailure(fail)
        }

    private fun DatasetSwitchPrompt.State.requirePhase(expected: DatasetSwitchPrompt.Phase) =
        assertEquals("phase", expected, phase)

    @Test fun waitingDatesPassThroughToStateWithoutFabrication() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(DatasetSwitchPrompt.Waiting("google", "Google Диск", "g-dates", null,
            localDateMs = 1_700_000_000_000L, cloudDateMs = 1_700_000_060_000L) {}),
            suppressed = false, networkAvailable = true)
        assertEquals(1_700_000_000_000L, prompt.state.value.localDateMs)
        assertEquals(1_700_000_060_000L, prompt.state.value.cloudDateMs)

        prompt.update(listOf(cloud("google", "Google Диск", "g-nodates")), suppressed = false, networkAvailable = true)
        assertNull(prompt.state.value.localDateMs)
        assertNull(prompt.state.value.cloudDateMs)
    }

    /** Запуск с ожидающим выбором: облако уже ждёт — окно показано, группа и провайдер названы. */
    @Test fun aPendingChoiceAtLaunchShowsTheWindow() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("google", "Google Диск", "g1")), suppressed = false, networkAvailable = true)
        val state = prompt.state.value
        state.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        assertEquals("g1", state.group)
        assertEquals(listOf("Google Диск"), state.titles)
        assertFalse(state.offline)
    }

    /** Окно называет облака по маршрутам: заголовок берётся из ресурсов по ключу, а не из строки сборки
     *  контейнера (SYNC-EMU: в EN-окне облака оставались «Google Диск · Яндекс Диск»). */
    @Test fun theQuestionNamesTheRoutesOfTheGroupInTheSameOrderAsTheTitles() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("google", "Google Диск", "g1"), cloud("yandex", "Яндекс Диск", "g1")),
            suppressed = false, networkAvailable = true)
        assertEquals(listOf("google", "yandex"), prompt.state.value.routes)
        assertEquals(listOf("Google Диск", "Яндекс Диск"), prompt.state.value.titles)
    }

    /** Появление во время работы: облако начинает ждать — окно появляется сразу, без перезапуска. */
    @Test fun aChoiceAppearingAtRuntimeShowsTheWindow() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(emptyList(), suppressed = false, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        prompt.update(listOf(cloud("onedrive", "OneDrive", "g2")), suppressed = false, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        assertEquals("g2", prompt.state.value.group)
    }

    @Test fun workingStateHidesChoiceActionsUntilTheLongStepCompletes() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(DatasetSwitchPrompt.Waiting("google", "Google Drive", "busy") {
            started.complete(Unit)
            release.await()
        }), suppressed = false, networkAvailable = true)
        val answer = launch { prompt.answerShown(useCloud = true) }
        started.await()
        assertEquals(DatasetSwitchPrompt.Phase.WORKING, prompt.state.value.phase)
        assertTrue(prompt.state.value.busy)
        assertEquals(emptyList<app.plasmatv.tv.ui.sync.SwitchAction>(),
            app.plasmatv.tv.ui.sync.switchActions(prompt.state.value))
        release.complete(Unit)
        answer.join()
        assertEquals(DatasetSwitchPrompt.Phase.HIDDEN, prompt.state.value.phase)
    }

    @Test fun externalLongStepUsesWorkingStateAndReturnsToAuthorizationFailureOnTimeout() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(DatasetSwitchPrompt.Waiting("google", "Google Drive", null,
            app.plasmatv.core.sync.SyncError.AUTHORIZATION) {}), suppressed = false, networkAvailable = true)
        val question = requireNotNull(prompt.state.value.question)
        prompt.beginLoading(question)
        assertEquals(DatasetSwitchPrompt.Phase.WORKING, prompt.state.value.phase)
        assertTrue(prompt.state.value.busy)
        prompt.endLoading(question)
        assertEquals(DatasetSwitchPrompt.Phase.FAILED, prompt.state.value.phase)
        assertTrue(prompt.state.value.needsSignIn)
    }

    /** Поверх плеера и онбординга не показывать; показать сразу после выхода из них. */
    @Test fun suppressedOverPlayerAndShownAfter() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val waiting = listOf(cloud("yandex", "Яндекс Диск", "g3"))
        prompt.update(waiting, suppressed = true, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Воспроизведение не прерывается, выбор ждёт; после выхода из плеера окно показывается.
        prompt.update(waiting, suppressed = false, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
    }

    /** «Назад» не закрывает: без сети закрыть нечем — единственный путь закрытия отклоняется. */
    @Test fun backDoesNotCloseWhileWaiting() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("google", "Google Диск", "g4")), suppressed = false, networkAvailable = true)
        prompt.dismissShown() // нет сети нет — отклоняется
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        assertFalse(prompt.state.value.offline)
    }

    /** Один ответ на несколько облаков одной новой группы: ответ применяется ко всем сразу. */
    @Test fun oneAnswerCoversEveryCloudOfTheSameGroup() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(
            listOf(cloud("google", "Google Диск", "same"), cloud("onedrive", "OneDrive", "same")),
            suppressed = false, networkAvailable = true)
        assertEquals(2, prompt.state.value.titles.size)
        prompt.answerShown(useCloud = true)
        assertEquals(listOf("google" to true, "onedrive" to true), calls)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    /** Разные группы — по очереди: первый ответ не затрагивает облако другой группы. */
    @Test fun differentGroupsAreAnsweredInTurn() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(
            listOf(cloud("google", "Google Диск", "g1"), cloud("plasma", "Plasma Sync", "g2")),
            suppressed = false, networkAvailable = true)
        assertEquals("g1", prompt.state.value.group)
        prompt.answerShown(useCloud = false)
        assertEquals(listOf("google" to false), calls) // только облако первой группы
        assertEquals("g2", prompt.state.value.group) // очередь перешла ко второй группе
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        prompt.answerShown(useCloud = false)
        assertEquals(listOf("google" to false, "plasma" to false), calls)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    /** Ошибка и повтор: неудачный ответ оставляет окно с ошибкой; «Повторить» повторяет попытку. */
    @Test fun errorKeepsTheWindowAndRetryRepeatsIt() = runBlocking {
        var attempts = 0
        val flaky = DatasetSwitchPrompt.Waiting("google", "Google Диск", "g5") { useCloud ->
            calls += "google" to useCloud
            attempts++
            if (attempts == 1) throw SyncFailure(SyncError.STORAGE)
        }
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(flaky), suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        val failed = prompt.state.value
        failed.requirePhase(DatasetSwitchPrompt.Phase.FAILED)
        assertEquals(SyncError.STORAGE, failed.error)
        assertFalse("данные не потеряны: облако всё ещё ждёт", failed.titles.isEmpty())
        prompt.retryShown()
        assertEquals(2, attempts)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        assertEquals(listOf("google" to true, "google" to true), calls)
    }

    /** Нет сети: окно можно закрыть «Продолжить без синхронизации»; вопрос вернётся при сети. */
    @Test fun noNetworkClosesAndTheQuestionReturns() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val waiting = listOf(cloud("google", "Google Диск", "g6"))
        prompt.update(waiting, suppressed = false, networkAvailable = false)
        assertTrue("нет сети — можно закрыть", prompt.state.value.offline)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        prompt.dismissShown()
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Сеть восстановилась — вопрос вернулся (при следующем запуске или восстановлении сети).
        prompt.update(waiting, suppressed = false, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
    }

    /** Новая смена набора после ответа: облако снова ждёт (новый объект ожидания) — вопрос
      *  задаётся заново, прежний ответ не переносится (один ответ на одну смену). */
    @Test fun aNewSetChangeAsksAgain() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val waiting = cloud("google", "Google Диск", "g8")
        prompt.update(listOf(waiting), suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Тот же объект — та же смена: ответ держится.
        prompt.update(listOf(waiting), suppressed = false, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Новый объект — новая смена: вопрос снова.
        prompt.update(listOf(cloud("google", "Google Диск", "g9")), suppressed = false, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        assertEquals("g9", prompt.state.value.group)
    }

    /** Ошибка без сети: «Продолжить без синхронизации» доступна и после неудачной попытки. */
    @Test fun offlineFailureAllowsClosing() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("google", "Google Диск", "g7", fail = SyncError.OFFLINE)),
            suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        val state = prompt.state.value
        state.requirePhase(DatasetSwitchPrompt.Phase.FAILED)
        assertTrue(state.offline)
        prompt.dismissShown()
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    /** Один ответ на три облака одной новой группы И на Plasma Sync (решение 2026-12-10: окно покрывает
      *  любого подключённого провайдера): все четыре провайдера общей группы отвечаются одной кнопкой. */
    @Test fun oneAnswerCoversThreeCloudsAndPlasmaSyncOfTheSameGroup() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(
            listOf(cloud("google", "Google Диск", "same"), cloud("onedrive", "OneDrive", "same"),
                cloud("yandex", "Яндекс Диск", "same"), cloud("plasma", "Plasma Sync", "same")),
            suppressed = false, networkAvailable = true)
        assertEquals("все провайдеры группы названы", 4, prompt.state.value.titles.size)
        prompt.answerShown(useCloud = true)
        assertEquals(listOf("google" to true, "onedrive" to true, "yandex" to true, "plasma" to true), calls)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    /** REV-SYNC P1-2б: поздний участник той же новой группы получает уже данный ответ — дедупликация
      *  по ключу провайдера не должна переспрашивать его. Объект google тот же (так его переиспользует
      *  SwitchWatcher), OneDrive — новый ключ той же группы после ответа. */
    @Test fun aLateCloudOfAnAnsweredGroupGetsTheGivenAnswer() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val google = cloud("google", "Google Диск", "g11")
        prompt.update(listOf(google), suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Поздний участник той же группы сообщает ожидание после первого ответа.
        prompt.update(listOf(google, cloud("onedrive", "OneDrive", "g11")), suppressed = false, networkAvailable = true)
        // OneDrive получает уже данный ответ, окно не переспрашивает и остаётся скрытым.
        assertEquals(listOf("google" to true, "onedrive" to true), calls)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    /** REV-SYNC P1-2б: новый набор (новый объект) всё ещё переспрашивается — авто-ответ только для
      *  не виданных ранее ключей, ответ на группу не подменяет новую смену. */
    @Test fun aNewSetChangeStillAsksAgainAfterGroupAnswer() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val google = cloud("google", "Google Диск", "g12")
        prompt.update(listOf(google), suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Новый объект той же группы — новая смена: вопрос заново, авто-ответ не применяется.
        prompt.update(listOf(cloud("google", "Google Диск", "g12")), suppressed = false, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        assertEquals(listOf("google" to true), calls) // авто-ответ не выполнялся
    }

    /** REV-SYNC P1-4в: отказ старого Plasma Sync сервера (409 → GENERATION_CONFLICT на маршруте
      *  plasma-sync) даёт понятную подсказку «обновите сервер» (serverOld), а не generic-ошибку;
      *  «Повторить» повторяет перенос (снова конфликт, пока сервер не обновлён). */
    @Test fun aRejectedPlasmaSyncSwitchMarksServerOld() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("plasma-sync", "Plasma Sync", "g13", fail = SyncError.GENERATION_CONFLICT)),
            suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        val failed = prompt.state.value
        failed.requirePhase(DatasetSwitchPrompt.Phase.FAILED)
        assertEquals(SyncError.GENERATION_CONFLICT, failed.error)
        assertTrue("отказ старого сервера — понятная подсказка", failed.serverOld)
        // «Повторить» повторяет перенос: снова конфликт, пока сервер не обновлён.
        prompt.retryShown()
        assertEquals(SyncError.GENERATION_CONFLICT, prompt.state.value.error)
        assertTrue(prompt.state.value.serverOld)
        assertEquals(listOf("plasma-sync" to true, "plasma-sync" to true), calls)
    }

    /** REV-SYNC P1-4в: GENERATION_CONFLICT другого маршрута (не plasma-sync) — НЕ подсказка «обновите
      *  сервер», а generic-ошибка (подсказка только для Plasma Sync). */
    @Test fun aGenerationConflictOfAnotherRouteIsNotServerOld() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("google", "Google Диск", "g14", fail = SyncError.GENERATION_CONFLICT)),
            suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        val failed = prompt.state.value
        failed.requirePhase(DatasetSwitchPrompt.Phase.FAILED)
        assertEquals(SyncError.GENERATION_CONFLICT, failed.error)
        assertFalse("конфликт не Plasma Sync — generic-ошибка", failed.serverOld)
    }

    /** Следующий запуск после «Продолжить без синхронизации»: закрытие держалось только до конца запуска
      *  (маршрут остаётся при паузе, вопрос опрашивается заново) — новое окно с тем же ожиданием снова
      *  показывает вопрос, прежкое закрытие не переносится. */
    @Test fun aDismissedQuestionReturnsAtTheNextLaunch() = runBlocking {
        val waiting = cloud("google", "Google Диск", "g10")
        // Первый запуск: сети нет, вопрос закрыт «Продолжить без синхронизации».
        val first = DatasetSwitchPrompt()
        first.update(listOf(waiting), suppressed = false, networkAvailable = false)
        first.dismissShown()
        first.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Следующий запуск: новое окно, то же ожидание (маршрут ждал) — вопрос снова показано.
        val next = DatasetSwitchPrompt()
        next.update(listOf(waiting), suppressed = false, networkAvailable = false)
        next.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        assertTrue("закрытие не переносится на следующий запуск", next.state.value.offline)
    }

    /** REV-SYNC P1-2б: ошибка позднего автоответа, исходный выбор и «Повторить» привязаны к одному
      *  ожиданию — к группе, чей ответ упал, а не к группе, которая спрашивается сейчас. Поздний
      *  провайдер группы G падает, пока окно спрашивает про H; повтор выполняет перенос G, а не H. */
    @Test fun aLateAutoAnswerFailureIsBoundToItsOwnGroup() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val google = cloud("google", "Google Диск", "g1")
        prompt.update(listOf(google), suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Окно спрашивает про другую группу H.
        val plasma = cloud("plasma", "Plasma Sync", "g2")
        prompt.update(listOf(google, plasma), suppressed = false, networkAvailable = true)
        assertEquals("g2", prompt.state.value.group)
        // Поздний провайдер той же группы G падает с OFFLINE при автоответе (первый attempt).
        var lateAttempts = 0
        val lateG1 = DatasetSwitchPrompt.Waiting("yandex", "Яндекс Диск", "g1") { useCloud ->
            calls += "yandex" to useCloud
            lateAttempts++
            if (lateAttempts == 1) throw SyncFailure(SyncError.OFFLINE)
        }
        prompt.update(listOf(google, plasma, lateG1), suppressed = false, networkAvailable = true)
        val failed = prompt.state.value
        failed.requirePhase(DatasetSwitchPrompt.Phase.FAILED)
        assertEquals(SyncError.OFFLINE, failed.error)
        assertEquals("ошибка привязана к группе G, а не к спрашиваемой H", "g1", failed.group)
        assertEquals("окно называет упавшее ожидание", listOf("Яндекс Диск"), failed.titles)
        // «Повторить» повторяет перенос G (не H): набор G применяется, окно переходит к H.
        prompt.retryShown()
        assertEquals("повтор выполнил перенос своей группы", listOf("yandex" to true, "yandex" to true),
            calls.filter { it.first == "yandex" })
        assertFalse("повтор не тронул другую группу H", calls.any { it.first == "plasma" })
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        assertEquals("окно перешло к следующей группе H", "g2", prompt.state.value.group)
    }

    /** REV-SYNC P1-2б: обычный и автоматический ответ не выполняются параллельно для одного ожидания —
      *  второй ответ ждёт завершения первого, а не входит в apply раньше (проба ревью: до завершения
      *  повтора второй вызов answer вошёл в apply, attempts-before-completion=3). */
    @Test fun aSecondAnswerDoesNotEnterWhileTheFirstRuns() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val gate = CompletableDeferred<Unit>()
        val inside = AtomicInteger()
        val maxInside = AtomicInteger()
        val slow = DatasetSwitchPrompt.Waiting("google", "Google Диск", "g1") {
            val now = inside.incrementAndGet()
            maxInside.updateAndGet { maxOf(it, now) }
            try { gate.await() } finally { inside.decrementAndGet() }
        }
        prompt.update(listOf(slow), suppressed = false, networkAvailable = true)
        val first = launch { prompt.answerShown(useCloud = true) }
        yield() // первый ответ завис внутри apply (gate не завершён)
        val second = launch { prompt.answerShown(useCloud = false) }
        yield() // второй вызов должен ждать завершения первого, а не входить в apply
        gate.complete(Unit)
        first.join()
        second.join()
        assertEquals("apply не выполнялся параллельно", 1, maxInside.get())
    }

    /** REV-SYNC P1-2в: участник той же группы, появившийся ВО ВРЕМЯ ответа, тоже получает ответ этой
       *  группы — один ответ на ожидание группы, включая участников, появившихся до завершения ответа.
       *  Без сериализации (update исполняется во время ответа) OneDrive помечается увиденным до
       *  установки groupAnswers[G], пропускается и потом никогда не авто-отвечается (проба ревью:
       *  phase=ASKING, lateAnswers=[]). */
    @Test fun aParticipantAppearingDuringTheAnswerGetsTheGroupAnswer() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val gate = CompletableDeferred<Unit>()
        val slowGoogle = DatasetSwitchPrompt.Waiting("google", "Google Диск", "g1") { useCloud ->
            calls += "google" to useCloud
            gate.await()
        }
        prompt.update(listOf(slowGoogle), suppressed = false, networkAvailable = true)
        val answering = launch { prompt.answerShown(useCloud = true) }
        yield() // ответ завис внутри apply (gate не завершён)
        // OneDrive той же группы появляется, пока ответ выполняется.
        val update = launch {
            prompt.update(listOf(slowGoogle, cloud("onedrive", "OneDrive", "g1")),
                suppressed = false, networkAvailable = true)
        }
        yield() // update ждёт завершения ответа (сериализация), а не помечает OneDrive увиденным
        gate.complete(Unit)
        answering.join()
        update.join()
        // Ответ завершился, затем OneDrive получает уже данный ответ; окно скрыто.
        assertEquals(listOf("google" to true, "onedrive" to true), calls)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    /** REV-SYNC P1-6: отмена ответа — не успешный результат. Исключение доходит до вызывающего,
      *  окно остаётся согласованным с текущим ожиданием (ASKING, busy=false), ответ не записан
      *  (проба ревью: phase=WORKING, busy=false — пересчёт после finally пропущен). Ожидание
      *  остаётся: следующий ответ завершает его. */
    @Test fun aCancelledAnswerIsNotRecordedAsSuccessful() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        var cancelled = true
        val google = DatasetSwitchPrompt.Waiting("google", "Google Диск", "g1") { useCloud ->
            calls += "google" to useCloud
            if (cancelled) { cancelled = false; throw CancellationException("отмена вызывающего") }
        }
        prompt.update(listOf(google), suppressed = false, networkAvailable = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
        val failure = runCatching { prompt.answerShown(useCloud = true) }.exceptionOrNull()
        assertTrue("отмена дошла до вызывающего", failure is CancellationException)
        val state = prompt.state.value
        assertEquals("окно согласовано с ожиданием, а не WORKING", DatasetSwitchPrompt.Phase.ASKING, state.phase)
        assertFalse(state.busy)
        assertNull("отмена — не ошибка", state.error)
        // Ожидание не отвечено: следующий ответ выполняется и закрывает окно.
        prompt.answerShown(useCloud = true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        assertEquals(listOf("google" to true, "google" to true), calls)
    }

    /** REV-SYNC P1-6: отмена автоответа не оставляет ключ в `seen` без подтверждённого результата —
      *  следующий update (перезапущенный LaunchedEffect) авто-отвечает того же позднего участника
      *  данным ответом группы, а не задаёт вопрос об уже отвеченной группе. */
    @Test fun aCancelledAutoAnswerIsRetriedAtTheNextUpdate() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val google = cloud("google", "Google Диск", "g1")
        prompt.update(listOf(google), suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true) // группа g1 отвечена
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
        // Поздний участник g1 появляется; его автоответ отменяется.
        var cancelled = true
        val late = DatasetSwitchPrompt.Waiting("yandex", "Яндекс Диск", "g1") { useCloud ->
            calls += "yandex" to useCloud
            if (cancelled) { cancelled = false; throw CancellationException("отмена эффекта") }
        }
        val failure = runCatching {
            prompt.update(listOf(google, late), suppressed = false, networkAvailable = true)
        }.exceptionOrNull()
        assertTrue("отмена автоответа дошла до вызывающего", failure is CancellationException)
        // Следующий update авто-отвечает того же участника данным ответом; окно скрыто.
        prompt.update(listOf(google, late), suppressed = false, networkAvailable = true)
        assertEquals("поздний участник получил ответ группы", "yandex" to true, calls.last())
        assertEquals("отменённая попытка и успешный повтор", 2, calls.count { it.first == "yandex" })
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    @Test fun aQueuedAnswerCannotApplyToTheNextGroup() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        val first = DatasetSwitchPrompt.Waiting("google", "Google", "g") {
            if (++attempts == 1) throw SyncFailure(SyncError.STORAGE)
            entered.complete(Unit)
            release.await()
        }
        prompt.update(listOf(first, cloud("plasma", "Plasma", "h")), false, true)
        prompt.answerShown(useCloud = false)
        val failed = requireNotNull(prompt.state.value.question)
        val retry = launch { prompt.dispatch(DatasetSwitchPrompt.Action.Retry(failed)) }
        entered.await()
        val obsolete = launch(start = CoroutineStart.UNDISPATCHED) {
            prompt.dispatch(DatasetSwitchPrompt.Action.Choose(failed, useCloud = true))
        }
        release.complete(Unit)
        retry.join()
        obsolete.join()
        assertEquals(2, attempts)
        assertEquals(emptyList<Pair<String, Boolean>>(), calls)
        assertEquals("h", prompt.state.value.group)
    }

    @Test fun aLateProviderGetsTheAnswerEvenIfItWaitedForAnEarlierGroup() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("onedrive", "OneDrive", "old")), false, true)
        prompt.answerShown(useCloud = false)
        val google = cloud("google", "Google", "new")
        prompt.update(listOf(google), false, true)
        prompt.answerShown(useCloud = true)
        prompt.update(listOf(google, cloud("onedrive", "OneDrive", "new")), false, true)
        assertEquals(listOf("onedrive" to false, "google" to true, "onedrive" to true), calls)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    @Test fun aSuccessfulAutoAnswerCannotChangeAnotherGroupsRetryDirection() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("google", "Google", "g")), false, true)
        prompt.answerShown(useCloud = true)
        prompt.update(listOf(cloud("plasma", "Plasma", "h")), false, true)
        prompt.answerShown(useCloud = false)
        var attempts = 0
        val failed = DatasetSwitchPrompt.Waiting("onedrive", "OneDrive", "g") {
            calls += "onedrive" to it
            if (++attempts == 1) throw SyncFailure(SyncError.STORAGE)
        }
        val late = cloud("yandex", "Yandex", "h")
        prompt.update(listOf(failed, late), false, true)
        prompt.update(listOf(failed, late), false, true)
        assertEquals("g", prompt.state.value.group)
        assertEquals(listOf("yandex" to false), calls.filter { it.first == "yandex" })
        prompt.retryShown()
        assertEquals(listOf("onedrive" to true, "onedrive" to true), calls.filter { it.first == "onedrive" })
    }

    @Test fun retryKeepsTheFailedDirectionWithinAnAnsweredGroup() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val google = cloud("google", "Google", "g")
        prompt.update(listOf(google), false, true)
        prompt.answerShown(useCloud = true)
        var attempts = 0
        val oneDrive = DatasetSwitchPrompt.Waiting("onedrive", "OneDrive", "g") { useCloud ->
            calls += "onedrive" to useCloud
            if (++attempts <= 2) throw SyncFailure(SyncError.STORAGE)
        }
        prompt.update(listOf(google, oneDrive), false, true)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.FAILED)
        prompt.answerShown(useCloud = false)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.FAILED)
        prompt.retryShown()
        assertEquals(listOf("google" to true, "onedrive" to true, "onedrive" to false, "onedrive" to false), calls)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.HIDDEN)
    }

    @Test fun aNewQuestionOnTheSameRouteIgnoresAllActionsFromThePreviousGeneration() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(cloud("google", "Google", "g", SyncError.OFFLINE)), false, false)
        prompt.answerShown(useCloud = true)
        val old = requireNotNull(prompt.state.value.question)
        val newWait = cloud("google", "Google", "g")
        prompt.update(listOf(newWait), false, false)
        val new = requireNotNull(prompt.state.value.question)
        assertEquals(old.route, new.route)
        assertEquals(old.group, new.group)
        assertNotEquals(old.generation, new.generation)
        listOf(DatasetSwitchPrompt.Action.Choose(old, true), DatasetSwitchPrompt.Action.Choose(old, false),
            DatasetSwitchPrompt.Action.Retry(old), DatasetSwitchPrompt.Action.ContinueOffline(old))
            .forEach { prompt.dispatch(it) }
        assertEquals(listOf("google" to true), calls)
        assertEquals(new, prompt.state.value.question)
        prompt.state.value.requirePhase(DatasetSwitchPrompt.Phase.ASKING)
    }

    @Test fun lateEndLoadingAfterRouteRemovalDoesNotLeakRecoveryErrorToNewQuestion() = runBlocking {
        val prompt = DatasetSwitchPrompt()
        val first = DatasetSwitchPrompt.Waiting(
            key = "google",
            title = "Google",
            group = "g1",
            initialError = SyncError.AUTHORIZATION,
            apply = { },
        )
        prompt.update(listOf(first), suppressed = false, networkAvailable = true)
        val oldId = requireNotNull(prompt.state.value.question)

        prompt.beginLoading(oldId)
        // Route removed before late endLoading arrives.
        prompt.update(emptyList(), suppressed = false, networkAvailable = true)
        prompt.endLoading(oldId, SyncError.TIMEOUT)

        // A fresh sign-in question for the same route must not inherit the stale error.
        val second = DatasetSwitchPrompt.Waiting(
            key = "google",
            title = "Google",
            group = "g2",
            initialError = SyncError.AUTHORIZATION,
            apply = { },
        )
        prompt.update(listOf(second), suppressed = false, networkAvailable = true)
        assertNull(prompt.state.value.recoveryError)
    }
}

internal suspend fun DatasetSwitchPrompt.answerShown(useCloud: Boolean) =
    dispatch(DatasetSwitchPrompt.Action.Choose(requireNotNull(state.value.question), useCloud))

internal suspend fun DatasetSwitchPrompt.retryShown() =
    dispatch(DatasetSwitchPrompt.Action.Retry(requireNotNull(state.value.question)))

private suspend fun DatasetSwitchPrompt.dismissShown() =
    dispatch(DatasetSwitchPrompt.Action.ContinueOffline(requireNotNull(state.value.question)))
