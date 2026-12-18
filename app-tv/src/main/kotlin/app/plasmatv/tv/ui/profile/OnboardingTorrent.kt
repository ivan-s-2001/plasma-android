package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.R
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.design.*
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.DiscoveredServer
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.TorrServerTarget
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.settings.validServerUrl
import app.plasmatv.tv.ui.settings.withScheme
import kotlinx.coroutines.CancellationException

internal sealed interface ServerState {
    data object Missing : ServerState
    data object Checking : ServerState
    data object Connected : ServerState
    data object NeedsPassword : ServerState
    data object Unreachable : ServerState
}

/**
 * Цель пробы панели шага 4 (решение 2026-12-10, п. 2): только внешний TorrServer. Встроенный движок
 * ([AppSettings.engineMode] = embedded, режим по умолчанию) и пустой адрес отменяют пробу — цели нет.
 * Учётные данные нормализованы как у [app.plasmatv.tv.di.AppContainer.torrServerTarget]: повторный
 * ввод пароля снимает имя, пустые значения — null.
 */
internal fun onboardingProbeTarget(settings: AppSettings?): TorrServerTarget? {
    if (settings == null || settings.engineMode != "external" || settings.torrServerUrl.isBlank()) return null
    return TorrServerTarget(
        url = settings.torrServerUrl,
        user = settings.torrServerUser.takeUnless { settings.torrServerPasswordNeedsReentry }?.ifBlank { null },
        password = settings.torrServerPassword.ifBlank { null },
    )
}

/**
 * ONB-ENGINE-3 п. 1: выбор найденного сервера и подтверждение адреса вручную пишут [SettingKeys.ENGINE_MODE]
 * = external одним сохранением с адресом — карточка «Внешний TorrServer» отмечается и проба идёт к адресу.
 */
internal fun onboardingServerChoice(url: String): Map<SettingDefinition, String> =
    mapOf(SettingKeys.TORRSERVER_URL to url, SettingKeys.ENGINE_MODE to "external")

/** ONB-ENGINE-3 п. 1: пароль меняет только учётные данные, режим движка не трогает. */
internal fun onboardingPasswordChoice(user: String, password: String): Map<SettingDefinition, String> =
    mapOf(SettingKeys.TORRSERVER_USER to user, SettingKeys.TORRSERVER_PASSWORD to password)

/** ONB-ENGINE-3 п. 1: строка сервера помечена выбранной, только когда её адрес — сохранённый. */
internal fun serverRowSelected(external: Boolean, savedUrl: String, rowUrl: String): Boolean =
    external && rowUrl.isNotEmpty() && rowUrl == savedUrl

/**
 * ONB-ENGINE-3 п. 3: панель выбора внешнего сервера (и автопоиск в сети) существует только при внешнем
 * движке; при встроенном остаются две карточки, панель скрыта и поиск в сети не запускается (решение
 * владельца 2026-12-11).
 */
internal fun torrentServerPanelShown(external: Boolean): Boolean = external

/**
 * ONB-FIX п.2 (REV-ONB F2): точка запуска автопоиска панели шага 4. Пока панель скрыта (встроенный
 * движок), поиск в сети не запускается; при внешнем движке запускается, ошибка поиска не рушит шаг,
 * отмена корутины прерывает ожидание (переключение режима отменяет запущенный поиск).
 */
internal suspend fun discoverServersForPanel(external: Boolean,
    discover: suspend () -> List<DiscoveredServer>): List<DiscoveredServer>? {
    if (!torrentServerPanelShown(external)) return null
    return try { discover() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { emptyList() }
}

/**
 * ONB-FIX п.1 (REV-ONB F1; решение 2026-12-11): «вниз» с нижней карточки движка ведёт на «Далее».
 * Геометрически ближайшая кнопка футера — «Назад» (карточка слева, обе кнопки футера справа), поэтому
 * переход задан явно; цель одна при обоих режимах движка. Стрелки между карточками не переопределены.
 */
internal enum class EngineCardDownTarget { Next, Nearest }

internal fun engineCardDownTarget(): EngineCardDownTarget = EngineCardDownTarget.Next

/**
 * ONB-FIX п.3 (REV-ONB F3): при пересоздании шаг 4 открывается до эмиссии настроек; цель входа —
 * выбранная карточка движка, поэтому фокус ждёт первой эмиссии настроек, а не встаёт на карточку по
 * умолчанию. Запрос фокуса один (по входу на шаг), поэтому после осознанной навигации пользователя
 * поздняя загрузка фокус не перехватывает.
 */
internal fun entryFocusWaitsForSettings(stage: Int, restore: Boolean, settingsLoaded: Boolean): Boolean =
    stage == 4 && !restore && !settingsLoaded

/**
 * ONB-FIX-2 п.3 (REV-ONB-2 F3): входной фокус запрашивается только если настройка уже загружена и фокус
 * ещё не установлен пользователем. При поздней эмиссии настроек пользователь успевает перевести фокус
 * (например на «Далее»); в этом случае цель сохраняется и поздний запрос фокуса его не перехватывает.
 */
internal fun entryFocusShouldRequest(stage: Int, restore: Boolean, settingsLoaded: Boolean, focusEstablished: Boolean): Boolean =
    !entryFocusWaitsForSettings(stage, restore, settingsLoaded) && !focusEstablished

/**
 * ONB-FIX п.4 (REV-ONB F4): пока запись не завершена (busy), переход в панель исключён — панель может
 * исчезнуть при переключении на встроенный движок, а фокус в уходящей панели теряется. Фокус остаётся
 * на карточке; редактор адреса/пароля закрыт согласованно с режимом (вне условия показа панели).
 */
internal fun panelEntryAllowed(busy: Boolean): Boolean = !busy

/** Probes the saved external TorrServer; the embedded engine or a blank address cancels the probe.
 * A new address, password or engine mode starts over and cancels the old probe. */
@Composable
private fun serverState(container: AppContainer, settings: AppSettings?): State<ServerState> =
    produceState<ServerState>(ServerState.Missing, settings?.torrServerUrl, settings?.torrServerUser,
        settings?.torrServerPassword, settings?.engineMode) {
        if (settings == null || onboardingProbeTarget(settings) == null) { value = ServerState.Missing; return@produceState }
        value = ServerState.Checking
        value = try {
            container.torrentEngine(settings).probe()
            ServerState.Connected
        } catch (e: CancellationException) { throw e }
        catch (e: TorrentEngineException) {
            if (e.error is TorrentEngineError.Unauthorized) ServerState.NeedsPassword else ServerState.Unreachable
        } catch (_: Exception) { ServerState.Unreachable }
    }

private enum class TorrentDialog { ADDRESS, PASSWORD }

/**
 * Editors of the server address and the password. A saved value starts a new check, which removes the
 * button that opened the editor; the focus then goes to [after], which stays on the screen.
 */
@Composable
private fun TorrentDialogs(open: TorrentDialog?, settings: AppSettings?, after: FocusRequester, close: () -> Unit,
                           save: (Map<SettingDefinition, String>) -> Unit) {
    val copy = rememberProfileText()
    var applied by remember { mutableIntStateOf(0) }
    LaunchedEffect(applied) {
        if (applied > 0) {
            withFrameNanos { }
            after.requestFocus()
        }
    }
    fun apply(values: Map<SettingDefinition, String>) {
        save(values)
        close()
        applied++
    }
    when (open) {
        TorrentDialog.ADDRESS -> {
            val label = copy(R.string.profile_onb_torrserver_host)
            OnboardingInputDialog(label, listOf(InputField(label, settings?.torrServerUrl.orEmpty())), close,
                validate = { if (validServerUrl(withScheme(it.single())) == null) copy(R.string.profile_onb_address_error) else null }) {
                apply(onboardingServerChoice(withScheme(it.single())))
            }
        }
        TorrentDialog.PASSWORD -> OnboardingInputDialog(copy(R.string.profile_onb_password_title), listOf(
            InputField(copy(R.string.profile_onb_user), settings?.torrServerUser.orEmpty()),
            InputField(copy(R.string.profile_onb_pass), settings?.torrServerPassword.orEmpty(), secret = true)), close) {
            apply(onboardingPasswordChoice(it[0], it[1]))
        }
        null -> Unit
    }
}

/**
 * Step 4 (8.13): engine cards on the left, the external server panel on the right. The panel has a
 * fixed layout: search results and the connection result appear without moving the focused rows.
 */
@Composable
internal fun TorrentStep(container: AppContainer, settings: AppSettings?, first: FocusRequester, next: FocusRequester,
                         busy: Boolean, save: (Map<SettingDefinition, String>) -> Unit) {
    val copy = rememberProfileText()
    val url = settings?.torrServerUrl.orEmpty()
    val external = settings?.engineMode == "external"
    val state by serverState(container, settings)
    val servers by produceState<List<DiscoveredServer>?>(null, external) {
        // ONB-ENGINE-3 п. 3 / ONB-FIX п. 2: пока панель скрыта (встроенный движок), поиск в сети не запускается.
        value = discoverServersForPanel(external) { container.torrServerDiscovery.discover() }
    }
    var dialog by remember { mutableStateOf<TorrentDialog?>(null) }

    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.TorrentGap)) {
        Column(Modifier.width(PlasmaOnboarding.TorrentColumn), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            // Entry focus lands on the selected card (8.13: «фокус при входе — на рекомендуемом варианте»).
            ChoiceCard(copy(R.string.profile_onb_torrserver_external), copy(R.string.profile_onb_home_server),
                { save(mapOf(SettingKeys.ENGINE_MODE to "external")) },
                // ONB-FIX п.4 (F4): пока запись не завершена, «вправо» в панель исключён — она может исчезнуть.
                Modifier.fillMaxWidth().then(if (external) Modifier.focusRequester(first) else Modifier)
                    .focusProperties { if (!panelEntryAllowed(busy)) right = FocusRequester.Cancel },
                selected = external,
                // ONB-FIX-2 п.4 (REV-ONB-2 F4): повторное нажатие при записи отклоняется с явным
                // состоянием «занято», карточка остаётся фокусируемой — фокус сохраняется.
                busy = busy,
                height = PlasmaOnboarding.CompactCardHeight) { RadioMark(external) }
            ChoiceCard(copy(R.string.profile_onb_torrserver_builtin), copy(R.string.profile_onb_torrserver_builtin_hint),
                { save(mapOf(SettingKeys.ENGINE_MODE to "embedded")) },
                // ONB-FIX п.1 (F1): «вниз» с нижней карточки — на «Далее», не на геометрическую «Назад».
                // ONB-FIX п.4 (F4): пока запись не завершена, «вправо» в панель исключён — она может исчезнуть.
                Modifier.fillMaxWidth().then(if (!external) Modifier.focusRequester(first) else Modifier)
                    .focusProperties {
                        if (engineCardDownTarget() == EngineCardDownTarget.Next) down = next
                        if (!panelEntryAllowed(busy)) right = FocusRequester.Cancel
                    },
                selected = !external,
                // ONB-FIX-2 п.4 (REV-ONB-2 F4): повторное нажатие при записи отклоняется с явным
                // состоянием «занято», карточка остаётся фокусируемой — фокус сохраняется.
                busy = busy,
                height = PlasmaOnboarding.CompactCardHeight) { RadioMark(!external) }
        }
        if (torrentServerPanelShown(external)) Column(Modifier.width(PlasmaOnboarding.TorrentPanel)
            .background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Panel)).padding(PlasmaOnboarding.PanelPadding),
            verticalArrangement = Arrangement.spacedBy(PlasmaOnboarding.PanelGap)) {
            Row(Modifier.height(PlasmaOnboarding.PanelHeader).padding(horizontal = PlasmaSpace.x1),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                // The place of the spinner stays: the header does not move when the search ends.
                Box(Modifier.size(PlasmaOnboarding.Spinner)) { if (servers == null) WaitingSpinner() }
                Text(copy(R.string.profile_onb_found),
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = PlasmaColors.TextSecondary)
            }
            Box(Modifier.fillMaxWidth().height(PlasmaOnboarding.ServerList)) {
                val found = servers
                if (found != null && found.isEmpty()) Text(copy(R.string.profile_onb_not_found),
                    Modifier.align(Alignment.Center).padding(horizontal = PlasmaSpace.x4),
                    style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
                else if (found != null) Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(PlasmaOnboarding.PanelGap)) {
                    found.forEach { server ->
                        key(server.url) {
                            ServerChoiceRow(PlasmaIcon.Server, listOfNotNull(server.name, server.version).joinToString(" "),
                                server.url.substringAfter("://"), serverRowSelected(external, url, server.url),
                                { save(onboardingServerChoice(server.url)) })
                        }
                    }
                }
            }
            // An address typed by hand has no row in the list: show and mark it here.
            val manual = url.isNotBlank() && servers?.none { it.url == url } == true
            ServerChoiceRow(PlasmaIcon.Tune, copy(R.string.profile_onb_manual),
                if (manual) url.substringAfter("://") else copy(R.string.profile_onb_manual_hint),
                serverRowSelected(external, url, if (manual) url else ""),
                { dialog = TorrentDialog.ADDRESS })
            Box(Modifier.fillMaxWidth().height(PlasmaOnboarding.StatusHeight), contentAlignment = Alignment.CenterStart) {
                when (state) {
                    ServerState.Missing -> Unit
                    ServerState.Checking -> StatusLine(null, R.string.profile_onb_connecting, PlasmaColors.TextSecondary)
                    ServerState.Connected -> StatusLine(PlasmaIcon.Check,
                        if (settings?.torrServerUser.isNullOrEmpty()) R.string.profile_onb_connected_open
                        else R.string.profile_onb_connected, PlasmaColors.TextPrimary, PlasmaColors.Success)
                    ServerState.Unreachable -> StatusLine(PlasmaIcon.Error, R.string.profile_onb_torrserver_unreachable,
                        PlasmaColors.Warning)
                    ServerState.NeedsPassword -> PasswordAction(
                        rejected = !settings?.torrServerUser.isNullOrEmpty() || !settings?.torrServerPassword.isNullOrEmpty(),
                    ) { dialog = TorrentDialog.PASSWORD }
                }
            }
        }
    }
    // ONB-FIX п.4 (F4): редактор существует только пока панель видима — при переключении на
    // встроенный движок он закрывается согласованно с панелью и не остаётся висеть.
    if (torrentServerPanelShown(external)) TorrentDialogs(dialog, settings, first, { dialog = null }, save)
    // ONB-FIX п.4 (F4): при скрытой панели состояние редактора очищается — он не вернётся вместе с панелью.
    LaunchedEffect(external) { if (!external) dialog = null }
}

@Composable
private fun StatusLine(icon: PlasmaIcon?, @StringRes text: Int, color: androidx.compose.ui.graphics.Color,
                       iconColor: androidx.compose.ui.graphics.Color = color) {
    Row(Modifier.padding(horizontal = PlasmaSpace.x1), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        icon?.let { PlasmaIconImage(it, size = PlasmaOnboarding.StatusIcon, tint = iconColor) }
        Text(rememberProfileText()(text), style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PasswordAction(rejected: Boolean, onClick: () -> Unit) {
    val copy = rememberProfileText()
    val shape = RoundedCornerShape(PlasmaShape.Sm)
    androidx.tv.material3.Button(onClick, Modifier.fillMaxWidth().height(PlasmaOnboarding.StatusHeight)
        .focusProperties { right = FocusRequester.Cancel },
        shape = ButtonDefaults.shape(shape), contentPadding = PaddingValues(horizontal = PlasmaSpace.x1),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = PlasmaColors.Surface1, contentColor = PlasmaColors.Warning,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        Row(Modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
            verticalAlignment = Alignment.CenterVertically) {
            PlasmaIconImage(PlasmaIcon.Error, size = PlasmaOnboarding.StatusIcon)
            val problem = if (rejected) R.string.profile_onb_torrserver_rejected else R.string.profile_onb_torrserver_auth
            Text("${copy(problem)} · ${copy(R.string.profile_onb_enter_password)}",
                style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}

private data class Restored(val viewed: Int, val lastViewedMs: Long?)

/**
 * ONB-ENGINE-3 п. 2: что восстановленный шаг показывает про движок. [SettingKeys.ENGINE_MODE] локален для
 * ТВ, [SettingKeys.TORRSERVER_URL] общий, поэтому сочетание «встроенный + непустой адрес» обычное: при
 * встроенном движке шаг показывает его как рабочий вариант (без адреса и без «Адрес не задан»); при внешнем
 * — строку сервера и статус как прежде.
 */
internal sealed interface RestoredServer {
    /** Встроенный движок: рабочий вариант, строки адреса нет. */
    data object Builtin : RestoredServer

    /** Внешний TorrServer: строка адреса и состояние подключения. */
    data class External(val showAddress: Boolean, val statusRes: Int, val ok: Boolean, val pending: Boolean) : RestoredServer
}

internal fun restoredServer(external: Boolean, url: String, state: ServerState): RestoredServer =
    if (!external) RestoredServer.Builtin
    else RestoredServer.External(
        showAddress = url.isNotBlank(),
        statusRes = when (state) {
            ServerState.Missing -> R.string.profile_onb_server_missing
            ServerState.Checking -> R.string.profile_onb_connecting
            ServerState.Connected -> R.string.profile_onb_server_ok
            ServerState.NeedsPassword -> R.string.profile_onb_server_auth
            ServerState.Unreachable -> R.string.profile_onb_torrserver_unreachable
        },
        ok = state == ServerState.Connected,
        pending = state == ServerState.Checking,
    )

/**
 * Step 4 of the restore path (8.13, 3a): what came from the cloud and whether this TV reaches its
 * TorrServer. A server that asks for a password moves the focus to «Ввести пароль» once.
 */
@Composable
internal fun RestoredStep(container: AppContainer, settings: AppSettings?, start: FocusRequester,
                          save: (Map<SettingDefinition, String>) -> Unit) {
    val copy = rememberProfileText()
    val language = LocalUiLanguage.current
    val state by serverState(container, settings)
    val history by remember(container) { container.history.observeAll() }.collectAsState(null)
    val favorites by remember(container) { container.favorites.items }.collectAsState(null)
    val password = remember { FocusRequester() }
    var asked by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<TorrentDialog?>(null) }
    LaunchedEffect(state) {
        if (state == ServerState.NeedsPassword && !asked) {
            asked = true
            withFrameNanos { }
            password.requestFocus()
        }
    }
    val restored = history?.let { (progress, watched) ->
        Restored((progress.map { it.entityKey } + watched.filter { it.watched }.map { it.entityKey }).distinct().size,
            progress.maxOfOrNull { it.updatedAtMs })
    }

    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x8)) {
        Column(Modifier.width(PlasmaOnboarding.RestoreColumn)) {
            RestoredRow(copy(R.string.profile_onb_history), restored?.let { data ->
                if (data.viewed == 0) copy(R.string.profile_onb_history_empty) else listOfNotNull(
                    copy.count(R.plurals.profile_onb_history_count, data.viewed),
                    data.lastViewedMs?.let { copy(R.string.profile_onb_history_last, formatDate(it, language)) },
                ).joinToString(" · ")
            })
            RestoredRow(copy(R.string.profile_onb_favorites), favorites?.let {
                if (it.isEmpty()) copy(R.string.profile_onb_history_empty)
                else copy.count(R.plurals.profile_onb_favorites_count, it.size)
            })
            RestoredRow(copy(R.string.profile_onb_profile_preferences), settings?.autoPick?.let { prefs ->
                listOf(qualitySummary(prefs.qualities, copy(R.string.profile_onb_quality_any)),
                    prefs.voices.joinToString(", ") { voiceName(copy, it) })
                    .filter { it.isNotEmpty() }.joinToString(" · ")
            })
        }
        Column(Modifier.width(PlasmaOnboarding.RestoreColumn)) {
            val url = settings?.torrServerUrl.orEmpty()
            val external = settings?.engineMode == "external"
            when (val server = restoredServer(external, url, state)) {
                RestoredServer.Builtin -> RestoredRow(copy(R.string.profile_onb_torrserver_builtin),
                    copy(R.string.profile_onb_torrserver_builtin_hint))
                is RestoredServer.External -> {
                    RestoredRow(
                        if (server.showAddress) copy(R.string.profile_onb_server_line, url.substringAfter("://")) else "TorrServer",
                        copy(server.statusRes),
                        ok = server.ok, pending = server.pending)
                    val action = Modifier.padding(start = PlasmaSpace.x8, top = PlasmaSpace.x1)
                    when (state) {
                        ServerState.NeedsPassword -> OutlinedButton({ dialog = TorrentDialog.PASSWORD }, action.focusRequester(password)) {
                            Text(copy(R.string.profile_onb_enter_password))
                        }
                        ServerState.Missing, ServerState.Unreachable -> OutlinedButton({ dialog = TorrentDialog.ADDRESS }, action) {
                            Text(copy(R.string.profile_onb_manual))
                        }
                        else -> Unit
                    }
                }
            }
        }
    }
    TorrentDialogs(dialog, settings, start, { dialog = null }, save)
}

@Composable
private fun RestoredRow(title: String, detail: String?, ok: Boolean = true, pending: Boolean = false) {
    Row(Modifier.padding(vertical = PlasmaOnboarding.RestoreRowPadding),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
        Box(Modifier.size(PlasmaOnboarding.RestoreIcon)) {
            if (!pending) PlasmaIconImage(if (ok) PlasmaIcon.Check else PlasmaIcon.Error, size = PlasmaOnboarding.RestoreIcon,
                tint = if (ok) PlasmaColors.Success else PlasmaColors.Warning)
        }
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary, maxLines = 2) }
        }
    }
}
