package app.plasmatv.tv.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.plasmatv.engine.torrserver.TorrServerSettings
import app.plasmatv.tv.data.FreshReadCache
import app.plasmatv.tv.data.TorrServerTarget
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.UserMessage
import app.plasmatv.tv.ui.loadState
import app.plasmatv.tv.ui.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel экрана «Параметры TorrServer» (PILOT-Q3B): читает настройки `get()`, пишет изменения
 * `set()` и сбрасывает к умолчаниям `resetToDefaults()`. Как у соседних экранов настроек, UI не
 * ходит в HTTP напрямую; уход с экрана отменяет загрузку и запись вместе с viewModelScope.
 *
 * Снимок привязан к цели TorrServer (REV-PQ1 P0): [fetch], [write] и [restoreDefaults] получают
 * [TorrServerTarget] — адрес и учётные данные, с которых модель читается и на которые пишется.
 * Смена цели отменяет идущее чтение и запись, сбрасывает снимок и ошибку и читает настройки заново:
 * модель одного сервера никогда не записывается на другой. [save] строит запись от ожидаемой модели
 * (REV-PQ1 P1-3): правка, сделанная во время записи, не теряется — новая полная модель несёт все
 * правки; неудачная правка отзывается и в следующие записи не едет; пока модели нет и ожидаемой
 * модели нет (загрузка или смена цели), запись отклоняется. Правка во время сброса (REV-PQ1 P2-8)
 * не отменяет сброс и не строится от старой модели: она ждёт результата сброса — успешный строится
 * от него, неудачный или отменённый правку отклоняет.
 * [saveDebounced] откладывает запись шага степпера на [SAVE_DEBOUNCE_MS] в этой же области: уход
 * со страницы не отменяет начатую правку (REV-PQ1 P1-2), смена цели — отменяет.
 */
class TorrServerSettingsViewModel internal constructor(
    targets: Flow<TorrServerTarget>,
    private val fetch: suspend (TorrServerTarget) -> TorrServerSettings,
    private val write: suspend (TorrServerTarget, TorrServerSettings) -> Unit,
    private val restoreDefaults: suspend (TorrServerTarget) -> TorrServerSettings,
    /** A60-6 (пункт 2): кеш короткой свежести чтений настроек. Null — без кеша (тесты и
      *  принудительное перечитывание); в приложении кеш убирает повторные чтения подряд. */
    private val readCache: FreshReadCache<TorrServerSettings>? = null,
) : ViewModel() {
    constructor(container: AppContainer) : this(
        targets = container.settings.settings.map { container.torrServerTarget(it) },
        fetch = { target -> container.torrServerSettingsClient(target).get() },
        write = { target, settings -> container.torrServerSettingsClient(target).set(settings) },
        restoreDefaults = { target -> container.torrServerSettingsClient(target).resetToDefaults() },
        readCache = container.torrServerSettingsCache,
    ) { container.cancelWithProfile(checkNotNull(viewModelScope.coroutineContext[Job])) }

    /** Настройки сервера сейчас: загрузка, затем данные или ошибка последнего чтения. */
    private val _settings = MutableStateFlow<LoadState<TorrServerSettings>>(LoadState.Loading)
    val settings = _settings.asStateFlow()

    /**
     * Сбой последнего сохранения или сброса; экран показывает его один раз и снимает
     * ([clearOperationError]). Пока идёт запись, уже загруженные настройки остаются на экране.
     */
    private val _operationError = MutableStateFlow<UserMessage?>(null)
    val operationError = _operationError.asStateFlow()

    /**
     * Сколько операций (сохранение или сброс) успешно завершилось с момента создания. Экран
     * тостит при изменении числа; StateFlow, а не однократное событие, — сигнал не теряется,
     * если экран в этот момент не собран, и тесты видят его без фонового коллектора.
     */
    private val _savedCount = MutableStateFlow(0L)
    val savedCount = _savedCount.asStateFlow()

    /**
     * Сколько операций (сохранение или сброс) упало с момента создания — зеркало [savedCount] для
     * строк с числом: сбой записи не меняет модель на экране, поэтому строка по этому счётчику
     * возвращает показанное значение к серверному (REV-PQ1 P2-1). Отмена не считается сбоем.
     */
    private val _failedCount = MutableStateFlow(0L)
    val failedCount = _failedCount.asStateFlow()

    private var target: TorrServerTarget? = null
    private var loadJob: Job? = null
    private var operationJob: Job? = null
    private val pendingSaves = HashMap<String, Job>()

    /**
     * Последняя отправленная на запись модель, включая неподтверждённые сервером правки
     * (REV-PQ1 P1-3): каждая новая запись строится от неё, поэтому правка во время идущей записи
     * не теряется — побеждающая полная модель несёт все правки. Сбрасывается сменой цели, сбросом
     * к умолчаниям и перечитыванием (свежее чтение — истина сервера), а также падением записи:
     * неудачная правка отзывается и в следующие записи не едет — пока более свежая уже не
     * отправлена.
     */
    private var expected: TorrServerSettings? = null

    /**
     * Идущий сброс, если есть (REV-PQ1 P2-8): значение его завершения — true только когда сброс
     * удался. Правка, пришедшая во время сброса, ждёт этот результат и не отменяет сброс; сбойный
     * или отменённый сброс правку отклоняет. Новый сброс заменяет идущий — тогда цепная правка
     * старого сброса видит свой результат (false/отмена) и отклоняется.
     */
    private var resetOutcome: CompletableDeferred<Boolean>? = null

    init {
        viewModelScope.launch {
            targets.collect { next ->
                if (next == target) return@collect
                val previous = target
                target = next
                // REV-PQ1 P0: адрес или учётные данные изменились — всё со старого сервера
                // отменяется и забывается: чтение, идущая запись, ошибка и сам снимок.
                // A60-6 (пункт 2): кеш настроек тоже забывается — значение старого сервера не
                // должно читаться для нового адреса.
                // A60-6 FIX (F2): очистка только при реальной смене цели. При первичной эмиссии
                // target ещё null, а значение кеша для нового адреса может быть свежим — очистка
                // сбрасывала бы общий кеш при каждом повторном входе на страницу.
                if (previous != null) readCache?.clear()
                loadJob?.cancel()
                operationJob?.cancel()
                // REV-PQ1 P1-2: отложенные записи шагов старого сервера — тоже.
                pendingSaves.values.forEach(Job::cancel)
                pendingSaves.clear()
                // REV-PQ1 P1-3: ожидаемая модель тоже принадлежит старому серверу — забывается.
                expected = null
                _operationError.value = null
                reload()
            }
        }
    }

    /** Читает настройки с сервера заново; идущее чтение отменяется, снимок сбрасывается в загрузку. */
    fun reload() {
        val target = target ?: return
        loadJob?.cancel()
        // REV-PQ1 P1-3: свежее чтение — истина сервера; правки, не дошедшие до него, не переносятся
        // в следующую запись (иначе нетронутые поля несут бы старую модель при показанных серверных).
        expected = null
        _settings.value = LoadState.Loading
        loadJob = viewModelScope.launch {
            _settings.value = loadState { readCached(target) }
        }
    }

    /**
     * A60-6 (пункт 2): чтение настроек через кеш короткой свежести. Повторные чтения подряд в пределах
     * окна возвращают уже прочитанное значение; после записи/сброса кеш инвалидируется, поэтому
     * следующее чтение берёт свежее значение сервера. Без кеша ([readCache] null) читает напрямую.
     */
    private suspend fun readCached(target: TorrServerTarget): TorrServerSettings {
        val cache = readCache ?: return fetch(target)
        return cache.getOrLoad(target) { fetch(target) }
    }

    /**
     * Пишет изменения на сервер: [update] применяется к ожидаемой модели — последней отправленной
     * (REV-PQ1 P1-3), а не к последней успешной, поэтому правка, сделанная во время идущей записи,
     * не теряется: новая запись — полная модель со всеми правками. Предыдущая запись отменяется:
     * побеждает последняя; отмена более свежей записью ожидаемую модель не отзывает. Если запись
     * падает, эта правка отзывается (ожидаемая модель возвращается к последней успешной) и в
     * следующие записи не едет. Пока нет ни модели, ни ожидаемой модели (загрузка или смена цели),
     * запись отклоняется. После успеха записанная модель становится текущей.
     *
     * REV-PQ1 P2-8: правка во время сброса не отменяет сброс и не строится от старой модели —
     * она ждёт результата сброса: успешный сброс даёт базу для записи, сбойный или отменённый
     * (смена цели) правку отклоняет.
     */
    fun save(update: (TorrServerSettings) -> TorrServerSettings) {
        val target = target ?: return
        val reset = resetOutcome
        if (reset != null) {
            viewModelScope.launch {
                // Отмена и сбой сброса — false; тогда правка не принимается (состояние сервера
                // неизвестно) и ни одна строка не получает запись от старой модели.
                val ok = runCatching { reset.await() }.getOrDefault(false)
                if (ok) save(update) // строится от результата сброса: expected пуст, снимок — его
            }
            return
        }
        val base = expected
            ?: (_settings.value as? LoadState.Content<TorrServerSettings>)?.value
            ?: return
        val edited = update(base)
        expected = edited
        runOperation {
            try {
                write(target, edited)
                // A60-6 (пункт 2): запись изменила сервер — кеш устарел, следующее чтение читает заново.
                readCache?.invalidate(target)
                _settings.value = LoadState.Content(edited)
                _savedCount.update { it + 1 }
            } catch (e: CancellationException) {
                throw e // отмена более свежей записью: её ожидаемая модель остаётся на месте
            } catch (e: Exception) {
                // Неудачная правка не едет дальше (REV-PQ1 P1-3): пока более свежая запись уже не
                // отправлена, ожидаемая модель отзывается — следующая запись строится от последней
                // успешной, то от того, что пользователь видит на экране.
                if (expected == edited) expected = null
                throw e
            }
        }
    }

    /**
     * Отложенная запись шага степпера (REV-PQ1 P1-2): запись строки с ключом [key] выполняется
     * через [SAVE_DEBOUNCE_MS] после последнего вызова, новый вызов отменяет отложенную запись
     * этого ключа — побеждает последнее. Дебаунс живёт в [viewModelScope], а не в композиции
     * строки: уход со страницы не отменяет начатую правку (уход с раздела отменяет её, как и любую
     * другую работу ViewModel). Как у [save]: пока нет ни снимка, ни ожидаемой модели, запись
     * отклоняется; смена цели отменяет все отложенные записи.
     */
    fun saveDebounced(key: String, update: (TorrServerSettings) -> TorrServerSettings) {
        pendingSaves[key]?.cancel()
        pendingSaves[key] = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            pendingSaves.remove(key)
            save(update)
        }
    }

    /**
     * «Сбросить к умолчаниям»: состояние становится результатом собственного get() сервера после `def`.
     * REV-PQ1 P2-8: запись, идущая в момент сброса, отменяется сбросом (побеждает последний); правка
     * же, пришедшая во время сброса, сброс не отменяет — она ждёт [resetOutcome] и строится от его
     * результата, а сбойный сброс её отклоняет: сброс молча не теряется и старая модель не пишется.
     */
    fun resetToDefaults() {
        val target = target ?: return
        // REV-PQ1 P1-3: сброс отменяет и все неотправленные/неподтверждённые правки.
        expected = null
        val outcome = CompletableDeferred<Boolean>()
        resetOutcome = outcome
        runOperation {
            var done = false
            try {
                val reset = restoreDefaults(target)
                // A60-6 (пункт 2): сброс изменил сервер — кеш устарел, следующее чтение читает заново.
                readCache?.invalidate(target)
                _settings.value = LoadState.Content(reset)
                _savedCount.update { it + 1 }
                done = true
            } finally {
                // Результат фиксируется при любом исходе: успех, сбой и отмена (смена цели) —
                // цепная правка ждёт именно исход своего сброса, а не состояние общего флага.
                // REV-Q3B-TAILS P0: флаг сброса снимается ДО сигнала — на Main.immediate
                // `complete` возобновляет цепную правку синхронно, внутри себя; если флаг ещё
                // виден, правка ревенится в ту же цепь и крутит главный поток.
                if (resetOutcome === outcome) resetOutcome = null
                outcome.complete(done)
            }
        }
    }

    fun clearOperationError() { _operationError.value = null }

    private fun runOperation(block: suspend () -> Unit) {
        _operationError.value = null
        operationJob?.cancel()
        operationJob = viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // REV-PQ1 P2-1: строки с числом по этому счётчику возвращаются к серверному
                // значению — сбой не меняет модель, а показанное значение ушло вперёд.
                _failedCount.update { it + 1 }
                _operationError.value = e.toUserMessage()
            }
        }
    }
}

/** Отложенная запись шага: значение пишется после последнего нажатия стрелки (PILOT-Q3B; REV-PQ1 P1-2 — в ViewModel). */
private const val SAVE_DEBOUNCE_MS = 600L
