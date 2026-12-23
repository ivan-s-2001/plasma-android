package app.plasmatv.tv.ui.settings

import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.rememberProfileText
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.tv.material3.*
import app.plasmatv.design.*
import app.plasmatv.engine.torrserver.TorrServerSettings
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.components.ErrorView
import app.plasmatv.tv.ui.namingServer

/**
 * «Параметры TorrServer» (settings-torrserver.html): вложенная страница внутри раздела
 * «Торрент-движок» — меню разделов остаётся, колонка деталей заменяется параметрами сервера.
 * PILOT-Q3B этап Б: шаг 2 — группа «Кеш»; шаг 3 — группа «Сеть» с режимами ретрекеров
 * и «Сбросить к умолчаниям» с подтверждением (опасный диалог 8.15); шаг 4 — иконки строк и
 * заголовка карточки по макету, включая «Размер кеша», «Предзагрузка», «Упреждающее чтение»
 * и «Путь сохранения» (исправления по сверке, 2026-12-08).
 * Данные читаются и пишутся только через [TorrServerSettingsViewModel]; UI не ходит в HTTP напрямую.
 */
@Composable
internal fun TorrServerParamsPage(container: AppContainer, s: AppSettings, version: String?, onClose: () -> Unit) {
    val text = rememberProfileText()
    val vm: TorrServerSettingsViewModel = viewModel(factory = viewModelFactory { initializer { TorrServerSettingsViewModel(container) } })
    val state by vm.settings.collectAsState()
    val operationError by vm.operationError.collectAsState()
    val savedCount by vm.savedCount.collectAsState()
    // Тосты перекрывают контент и не забирают фокус (7.7); id перезапускает таймер при повторе.
    var toast by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var toastSeq by remember { mutableLongStateOf(0L) }
    fun showToast(message: String) {
        toastSeq += 1
        toast = toastSeq to message
    }
    // Успех: счётчик сверяется с базой при первом кадре, поэтому повторное открытие страницы
    // не показывает старый тост.
    var toastedCount by remember { mutableLongStateOf(savedCount) }
    LaunchedEffect(savedCount) {
        if (savedCount > toastedCount) {
            toastedCount = savedCount
            showToast(text(R.string.ts_params_saved))
        }
    }
    // Ошибка показывается один раз и снимается, как operationError на ViewModel (макет, состояние 6).
    LaunchedEffect(operationError) {
        if (operationError != null) {
            showToast(text(R.string.ts_params_save_failed))
            vm.clearOperationError()
        }
    }
    // Каждое открытие страницы перечитывает настройки (REV-PQ1 P0): ViewModel живёт дольше страницы,
    // и сервер мог измениться между открытиями, в том числе из веб-интерфейса. При первом открытии
    // цель ещё не получена — перечитывание сделает сам наблюдатель целей в ViewModel.
    LaunchedEffect(Unit) { vm.reload() }
    Box(Modifier.fillMaxSize()) {
        when (val current = state) {
            LoadState.Loading -> ParamsSkeleton()
            is LoadState.Failed -> ErrorView(
                message = current.message.namingServer(s.torrServerUrl),
                onRetry = vm::reload,
                onOpenSettings = null,
                secondaryLabel = text(R.string.ts_params_edit_address),
                onSecondary = onClose,
            )
            is LoadState.Content -> ParamsContent(vm, current.value)
        }
        toast?.let { (id, message) ->
            key(id) { Toast(message, onTimeout = { if (toast?.first == id) toast = null }) }
        }
    }
}

/** Загрузка (макет, состояние 3): раскладка группы «Кеш» без данных, статично (6.1); в макете «Сеть» не показывается. */
@Composable
private fun ParamsSkeleton() {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        SkeletonTextLine(PlasmaSize.StepperLabel, MaterialTheme.typography.titleLarge)
        SkeletonList(rows = CACHE_GROUP_ROWS, rowHeight = PlasmaSize.SettingRow)
    }
}

@Composable
private fun ParamsContent(vm: TorrServerSettingsViewModel, model: TorrServerSettings) {
    val text = rememberProfileText()
    // Запись строится внутри ViewModel от ожидаемой модели (REV-PQ1 P0/P1-3): правка, сделанная во
    // время идущей записи, не теряется — новая полная модель несёт все правки; пока нет ни модели,
    // ни ожидаемой (смена адреса), запись отклоняется — чужая модель не уйдёт на этот адрес.
    fun commit(block: (TorrServerSettings) -> TorrServerSettings) { vm.save(block) }
    // Шаг степпера пишется с дебаунсом в ViewModel (REV-PQ1 P1-2): уход со страницы не отменяет
    // начатую правку. Ключ — поле модели строки; два нажатия подряд дают одну запись последнего.
    fun commitDebounced(key: String, block: (TorrServerSettings) -> TorrServerSettings) { vm.saveDebounced(key, block) }
    // REV-PQ1 P2-1: счётчик сбоев записи — строки с числом по нему возвращаются к серверному
    // значению, потому что сбой не меняет модель, а показанное значение уже ушло вперёд.
    val failedCount by vm.failedCount.collectAsState()
    val firstRow = remember { FocusRequester() }
    // Фокус начинается на первой строке группы; состояние ошибки само фокусирует «Повторить».
    // REV-PQ1 P2-7: поздний ответ не имеет права забирать фокус, если пользователь отвёл его в меню
    // во время загрузки — фокус берётся, только пока контент его держит (вне шелла фокус не отнимать).
    val shell = LocalFocusShell.current
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (shell?.menuFocused != true) runCatching { firstRow.requestFocus() }
    }
    var confirming by remember { mutableStateOf(false) }
    Column(
        // Отступ снизу — внутри прокрутки (как DetailsScreen): кольцо фокуса последней строки
        // не обрезается краем прокрутки (REV-PQ1 P2-5.3).
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = PlasmaSpace.SafeTop),
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
    ) {
        Text(text(R.string.ts_params_cache), style = MaterialTheme.typography.titleLarge)
        StepperRow(
            label = text(R.string.ts_params_cache_size),
            description = text(R.string.ts_params_cache_size_hint),
            initial = model.cacheSizeBytes / BYTES_PER_MB,
            step = CACHE_SIZE_STEP_MB,
            range = MIN_CACHE_SIZE_MB..Long.MAX_VALUE / BYTES_PER_MB,
            format = { text(R.string.ts_params_megabytes, it) },
            onCommit = { mb -> commitDebounced("cacheSizeBytes") { it.copy(cacheSizeBytes = mb * BYTES_PER_MB) } },
            failedCount = failedCount,
            focusRequester = firstRow,
            icon = PlasmaIcon.Cache,
        )
        StepperRow(
            label = text(R.string.ts_params_preload),
            description = text(R.string.ts_params_preload_hint),
            initial = model.preloadCachePercent.toLong(),
            step = PERCENT_STEP,
            range = 0L..100L,
            format = { "$it %" },
            onCommit = { v -> commitDebounced("preloadCachePercent") { it.copy(preloadCachePercent = v.toInt()) } },
            failedCount = failedCount,
            icon = PlasmaIcon.Route,
        )
        StepperRow(
            label = text(R.string.ts_params_read_ahead),
            description = text(R.string.ts_params_read_ahead_hint),
            initial = model.readerReadAheadPercent.toLong(),
            step = PERCENT_STEP,
            range = 5L..100L,
            format = { "$it %" },
            onCommit = { v -> commitDebounced("readerReadAheadPercent") { it.copy(readerReadAheadPercent = v.toInt()) } },
            failedCount = failedCount,
            icon = PlasmaIcon.Forward,
        )
        SwitchRow(text(R.string.ts_params_disk_cache), text(R.string.ts_params_disk_cache_hint), model.useDisk,
            { on -> commit { it.copy(useDisk = on) } }, icon = PlasmaIcon.Disk)
        SettingField(
            text(R.string.ts_params_path), model.torrentsSavePath,
            { path -> commit { it.copy(torrentsSavePath = path.trim()) } },
            description = text(R.string.ts_params_path_hint),
            hint = text(R.string.ts_params_path_help),
            icon = PlasmaIcon.Folder,
        )
        SwitchRow(text(R.string.ts_params_drop), text(R.string.ts_params_drop_hint), model.removeCacheOnDrop,
            { on -> commit { it.copy(removeCacheOnDrop = on) } }, icon = PlasmaIcon.Trash)
        Text(text(R.string.ts_params_network), style = MaterialTheme.typography.titleLarge)
        StepperRow(
            label = text(R.string.ts_params_peers),
            description = text(R.string.ts_params_peers_hint),
            initial = model.connectionsLimit.toLong(),
            step = CONNECTIONS_STEP,
            range = 0L..CONNECTIONS_MAX,
            format = { it.toString() },
            onCommit = { v -> commitDebounced("connectionsLimit") { it.copy(connectionsLimit = v.toInt()) } },
            failedCount = failedCount,
            icon = PlasmaIcon.Tune,
        )
        StepperRow(
            label = text(R.string.ts_params_download),
            description = text(R.string.ts_params_download_hint),
            initial = model.downloadRateLimitKbs.toLong(),
            step = RATE_STEP_KBS,
            range = 0L..RATE_MAX_KBS,
            format = { text(R.string.ts_params_kilobytes_second, it) },
            onCommit = { v -> commitDebounced("downloadRateLimitKbs") { it.copy(downloadRateLimitKbs = v.toInt()) } },
            failedCount = failedCount,
            icon = PlasmaIcon.Download,
        )
        StepperRow(
            label = text(R.string.ts_params_upload),
            description = text(R.string.ts_params_upload_hint),
            initial = model.uploadRateLimitKbs.toLong(),
            step = RATE_STEP_KBS,
            range = 0L..RATE_MAX_KBS,
            format = { text(R.string.ts_params_kilobytes_second, it) },
            onCommit = { v -> commitDebounced("uploadRateLimitKbs") { it.copy(uploadRateLimitKbs = v.toInt()) } },
            failedCount = failedCount,
            icon = PlasmaIcon.Upload,
        )
        SwitchRow(text(R.string.ts_params_disable_upload), text(R.string.ts_params_disable_upload_hint), model.disableUpload,
            { on -> commit { it.copy(disableUpload = on) } }, icon = PlasmaIcon.SearchOff)
        RetrackerModeCard(model.retrackersMode) { mode -> commit { it.copy(retrackersMode = mode) } }
        OutlinedButton(onClick = { confirming = true }) {
            PlasmaIconImage(PlasmaIcon.History)
            Spacer(Modifier.width(PlasmaSpace.x2))
            Text(text(R.string.ts_params_defaults), style = MaterialTheme.typography.labelLarge)
        }
    }
    if (confirming) {
        ResetDefaultsDialog(onCancel = { confirming = false }, onConfirm = {
            confirming = false
            vm.resetToDefaults()
        })
    }
}

/**
 * Строка с числом: ←/→ меняют значение на [step] в пределах [range], OK ничего не делает —
 * значение меняется только стрелками. Показанное значение движется сразу, запись на сервер
 * откладывает ViewModel на окно дебаунса (600 мс) после последнего нажатия, новое нажатие отменяет
 * отложенную запись строки, побеждает последнее. Дебаунс переживает уход со страницы
 * (REV-PQ1 P1-2): шаг раньше задержки не пропадает. [initial] — значение сервера: при смене
 * модели строка показывает серверную. После сбоя записи строка возвращается к [initial]
 * (REV-PQ1 P2-1): [failedCount] — счётчик сбоев ViewModel; сбой не меняет модель, поэтому без
 * сбоя строка осталась бы с несохранённым значением. Значение вне диапазона UI (задано на
 * сервере) стрелка не двигает против себя: «Вправо» выше максимума и «Влево» ниже минимума
 * ничего не делают (REV-PQ1 P2-2, [stepValue]). Шаги в макете не зафиксированы: кеш — 16 МБ
 * (компромисс между точностью и случайными скачками); «Сеть» — соединения 5 в пределах
 * 0..[CONNECTIONS_MAX], скорость 64 КБ/с в пределах 0..[RATE_MAX_KBS] (10 МБ/с); 0 для скорости —
 * без ограничения.
 */
@Composable
private fun StepperRow(
    label: String,
    description: String,
    initial: Long,
    step: Long,
    range: LongRange,
    format: (Long) -> String,
    onCommit: (Long) -> Unit,
    failedCount: Long,
    modifier: Modifier = Modifier,
    icon: PlasmaIcon? = null,
    focusRequester: FocusRequester? = null,
) {
    var value by remember(initial) { mutableLongStateOf(initial) }
    // REV-PQ1 P2-1: сбой записи не меняет модель — строка показывает серверное значение.
    LaunchedEffect(failedCount) { value = initial }
    fun bump(delta: Long) {
        val next = stepValue(value, delta, range) ?: return
        value = next
        onCommit(next)
    }
    SettingRow(
        label, description, {},
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> { bump(-step); true }
                    Key.DirectionRight -> { bump(step); true }
                    else -> false
                }
            },
        icon = icon,
        trailing = {
            // Табличные цифры (макет): значения строк не «прыгают» при изменении.
            Text(format(value), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
        },
    )
}

/**
 * Карточка «Режим ретрекеров» (макет): заголовок с иконкой и пояснением и вкладки [SegmentedTabs] на
 * фоне `surface2`. Вкладки — фокусируемые кнопки, а [SettingRow] сам является кнопкой, поэтому
 * карточка собрана из токенов, как строка настроек; выбор вкладки пишется сразу, без задержки.
 * REV-PQ1 P2-3: вход в карточку всегда попадает на выбранную вкладку — контракт [SegmentedSetting]
 * (`onEnter` + [focusGroup] + `selectedFocus`); без него геометрия фокус-поиска ставила фокус на
 * соседнюю вкладку («Добавлять»), и случайный OK менял режим. «Вправо» на последней вкладке
 * останавливается, как у [SegmentedSetting].
 */
@Composable
private fun RetrackerModeCard(mode: Int, onMode: (Int) -> Unit) {
    val text = rememberProfileText()
    val chosen = remember { FocusRequester() }
    val selected = mode.coerceIn(0, RETRACKER_MODES.lastIndex)
    Column(
        Modifier.fillMaxWidth().background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Sm))
            .padding(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.x2),
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlasmaIconImage(PlasmaIcon.Gauge)
            Spacer(Modifier.width(PlasmaSpace.x4))
            Column {
                Text(text(R.string.ts_params_retrackers), style = MaterialTheme.typography.titleMedium)
                Text(text(R.string.ts_params_retrackers_hint), style = MaterialTheme.typography.bodyMedium,
                    color = PlasmaColors.TextSecondary)
            }
        }
        // Lambda передаётся позиционно: четвёртый параметр SegmentedTabs — modifier, не функция.
        SegmentedTabs(RETRACKER_MODES.map { text(it) }, selected, onMode,
            Modifier.focusProperties {
                onEnter = { chosen.requestFocus() }
                onExit = { if (requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
            }.focusGroup(),
            selectedFocus = chosen)
    }
}

/**
 * «Сбросить настройки TorrServer?» (макет, состояние 2): общий опасный диалог 8.15
 * [app.plasmatv.design.DangerDialog] — danger-иконка в заголовке, danger-текст действия,
 * в фокусе «Отмена», Back отменяет, без анимации окна и без системного затемнения поверх своего.
 */
@Composable
private fun ResetDefaultsDialog(onCancel: () -> Unit, onConfirm: () -> Unit) {
    val text = rememberProfileText()
    DangerDialog(text(R.string.ts_params_reset_title),
        text(R.string.ts_params_reset_body),
        text(R.string.ts_params_reset), text(R.string.sync_settings_cancel), onCancel, onConfirm, icon = PlasmaIcon.History)
}

private const val CACHE_GROUP_ROWS = 6
private const val CACHE_SIZE_STEP_MB = 16L
private const val MIN_CACHE_SIZE_MB = 16L
private const val PERCENT_STEP = 5L
private const val CONNECTIONS_STEP = 5L
private const val CONNECTIONS_MAX = 1000L
private const val RATE_STEP_KBS = 64L
private const val RATE_MAX_KBS = 10_240L
private val RETRACKER_MODES = listOf(R.string.ts_params_retrack_keep, R.string.ts_params_retrack_add, R.string.ts_params_retrack_remove, R.string.ts_params_retrack_replace)
private const val BYTES_PER_MB = 1024L * 1024L

/**
 * Шаг степпера на [delta] в пределах [range]; null — шаг не меняет значение. Стрелка не двигает
 * значение в противоположную сторону (REV-PQ1 P2-2): сервер может задать значение вне диапазона UI
 * (веб-интерфейс TorrServer не ограничен), и coerceIn не должен тянуть его к границе против
 * стрелки — «Вправо» выше максимума и «Влево» ниже минимума ничего не делают; стрелка навстречу
 * диапазону, наоборот, притягивает значение к границе (20480 → 10240).
 */
internal fun stepValue(value: Long, delta: Long, range: LongRange): Long? {
    if (delta > 0 && value >= range.last) return null
    if (delta < 0 && value <= range.first) return null
    val next = (value + delta).coerceIn(range.first, range.last)
    return if (next == value) null else next
}
