package app.plasmatv.tv.ui.profile

import android.view.KeyEvent
import app.plasmatv.tv.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.design.*
import app.plasmatv.tv.data.qualityNames
import app.plasmatv.tv.data.toggleQuality
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.SubtitleDefault
import app.plasmatv.tv.data.encodeList
import app.plasmatv.tv.data.profile.PinResult
import app.plasmatv.tv.data.profile.ProfileRepository
import app.plasmatv.tv.data.profile.onboardingPath
import app.plasmatv.tv.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** ONB-FIX-2 п.3 (REV-ONB-2 F3): клавиши, которыми пользователь перемещает или активирует фокус. */
private val ENTRY_NAVIGATION_KEYS = setOf(
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
)

@Composable
internal fun ProfileOnboarding(container: AppContainer, settings: AppSettings?) {
    var language by rememberSaveable { mutableStateOf("ru-RU") }
    ProfileLanguage(language) { OnboardingSteps(container, settings, language) { language = it } }
}

@Composable
private fun OnboardingSteps(container: AppContainer, settings: AppSettings?, language: String, onLanguage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val profiles by container.profiles.profiles.collectAsState(initial = emptyList())
    val startup by container.profiles.startup.collectAsState()
    val googleEnabled by container.googleSync.enabled.collectAsState()
    val oneDriveEnabled by container.oneDriveSync.enabled.collectAsState()
    val yandexEnabled by container.yandexSync.enabled.collectAsState()
    val plasmaEnabled by container.plasmaSync.enabled.collectAsState()
    val syncEnabled = googleEnabled || oneDriveEnabled || yandexEnabled || plasmaEnabled
    val alreadyRestored by container.profiles.onboardingRestored.collectAsState(initial = false)
    var stage by rememberSaveable { mutableIntStateOf(1) }
    var restore by rememberSaveable { mutableStateOf(false) }
    val copy = rememberProfileText()
    var firstId by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableStateOf(ProfileColor.lavender.name) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val first = remember(stage) { FocusRequester() }
    // ONB-FIX п.1 (F1): цель «вниз» с нижней карточки шага 4 — кнопка «Далее».
    val next = remember { FocusRequester() }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = copy(R.string.profile_onb_save_failed) }
            finally { busy = false }
        }
    }

    fun back() {
        error = null
        stage--
    }
    suspend fun useFirstProfile() {
        val id = checkNotNull(firstId?.let(::ProfileId))
        check(container.activateProfile(id) == PinResult.Accepted)
        container.settings.setLanguage(id, language)
    }
    fun saveProfile(next: Boolean) = run {
        val name = draft.trim()
        if (name.isNotEmpty()) {
            if (!validProfileName(name)) { error = copy(R.string.profile_onb_name_length); return@run }
            val id = container.profiles.create(name, ProfileColor.valueOf(color))
            // Every profile made here speaks the language of step 1, not only the first one.
            container.settings.setLanguage(id, language)
            if (firstId == null) firstId = id.value
            draft = ""
            color = availableColor(container.profiles.profiles.first()).name
        } else if (!next || firstId == null) {
            error = copy(R.string.profile_onb_name_missing)
            return@run
        }
        if (next) {
            useFirstProfile()
            stage = 4
        }
    }
    val save: (Map<SettingDefinition, String>) -> Unit = { values -> run { container.settings.setAll(values) } }

    BackHandler(stage > 1 && !busy) { back() }
    if (stage == 3 && restore) {
        ProfileScreen(container, root = true, restored = true, onCancel = ::back, onSelected = { stage = 4 })
        return
    }

    var entryFocusDone by remember(stage) { mutableStateOf(false) }
    // ONB-FIX-2 п.3 (REV-ONB-2 F3): пользователь успел перевести фокус до поздней эмиссии настроек —
    // входной запрос его не перехватывает.
    var entryFocusNavigated by remember(stage) { mutableStateOf(false) }
    LaunchedEffect(stage, settings) {
        if (entryFocusDone) return@LaunchedEffect
        if (!restore && stage >= 4 && container.currentProfile.id.value == null && firstId != null) useFirstProfile()
        if (restore && stage == 4 && container.currentProfile.id.value == null) stage = 3
        // ONB-FIX п.3 (F3): при пересоздании шаг 4 может открыться до эмиссии настроек; цель входа —
        // выбранная карточка движка, поэтому фокус ждёт эмиссии (эффект повторится с загруженными
        // настройками), а не встаёт на карточку по умолчанию.
        // ONB-FIX-2 п.3 (F3): запрос один и только пока пользователь не навигировал — поздняя эмиссия
        // не перехватывает фокус, уже установленный пользователем.
        if (!entryFocusShouldRequest(stage, restore, settings != null, entryFocusNavigated)) return@LaunchedEffect
        withFrameNanos { }
        first.requestFocus()
        entryFocusDone = true
    }

    val total = if (restore) 4 else 5
    val restored = restore && stage == 4
    val title = copy(when (stage) {
        1 -> R.string.profile_onb_welcome
        2 -> R.string.profile_onb_sync_title
        3 -> R.string.profile_onb_create
        4 -> if (restore) R.string.profile_onb_restore else R.string.profile_onb_engine
        else -> R.string.profile_onb_preferences
    })
    val description = copy(when (stage) {
        1 -> R.string.profile_onb_welcome_hint
        2 -> R.string.profile_onb_sync_hint
        3 -> R.string.profile_onb_profile_hint
        4 -> if (!restore) R.string.profile_onb_engine_hint
            else when {
                googleEnabled -> R.string.profile_onb_restore_hint
                oneDriveEnabled -> R.string.onedrive_restore_hint
                yandexEnabled -> R.string.yandex_restore_hint
                plasmaEnabled -> R.string.sync_plasma_restore_hint
                else -> R.string.profile_onb_restore_hint
            }
        else -> R.string.profile_onb_preferences_hint
    })
    // ONB-FIX-2 п.3 (REV-ONB-2 F3): навигационная клавиша — пользователь начал навигацию; поздний
    // входной фокус не перехватывает его цель. Автофокус при входе клавишу не жмёт, поэтому обычный
    // вход на шаг не затрагивается.
    val onboardingKeys = Modifier.onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        if (native.action == KeyEvent.ACTION_DOWN && native.keyCode in ENTRY_NAVIGATION_KEYS) entryFocusNavigated = true
        false
    }
    ProfileBackground(firstStart = true) {
        OnboardingScaffold(stage, total, title, description, modifier = onboardingKeys, error = error, footer = {
            if (stage > 1 && !restored) BackButton(::back, enabled = !busy)
            if (stage == 3 && profiles.size < ProfileRepository.LIMIT - 1) {
                OutlinedButton({ saveProfile(next = false) }, enabled = !busy) {
                    PlasmaIconImage(PlasmaIcon.Add)
                    Spacer(Modifier.width(PlasmaSpace.x2))
                    Text(copy(R.string.profile_onb_add_more))
                }
            }
            val advance: () -> Unit = {
                when {
                    stage == 2 -> run {
                        val found = container.profiles.profiles.first()
                        val path = onboardingPath(syncEnabled || alreadyRestored || container.profiles.onboardingRestored.first(), firstId != null, found, startup)
                        restore = path.restore
                        if (!restore && firstId == null && found.isNotEmpty()) firstId = found.first().id.value
                        stage = if (path.autoSelect?.let { container.activateProfile(it) } == PinResult.Accepted) 4 else 3
                    }
                    stage == 3 -> saveProfile(next = true)
                    stage == 5 || restore && stage == 4 -> run { container.finishOnboarding() }
                    else -> stage++
                }
            }
            if (stage == 2 && !syncEnabled && !alreadyRestored) {
                // The rightmost button of step 2, like «Далее» elsewhere.
                OutlinedButton(advance, Modifier.focusProperties { right = FocusRequester.Cancel }, enabled = !busy) {
                    Text(copy(R.string.profile_onb_skip))
                }
            } else {
                val finish = stage == 5 || restored
                // ONB-FIX п.1 (F1): на шаге 4 «Далее» — цель «вниз» с нижней карточки движка.
                val nextModifier = when {
                    stage == 5 || restored -> Modifier.focusRequester(first)
                    stage == 4 && !restore -> Modifier.focusRequester(next)
                    else -> Modifier
                }
                NextButton(copy(if (finish) R.string.profile_onb_start else R.string.profile_onb_next), advance,
                    nextModifier, enabled = !busy, start = finish)
            }
        }) {
            when (stage) {
                1 -> LanguageStep(language, first, onLanguage)
                2 -> SyncStep(container, first)
                3 -> {
                    if (profiles.isNotEmpty()) Row(Modifier.padding(bottom = PlasmaSpace.x3),
                        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                        profiles.forEach { ProfileAvatar(it.name, it.color, PlasmaOnboarding.CreatedAvatar) }
                    }
                    ProfileStep(draft, { draft = it; error = null }, ProfileColor.valueOf(color), { color = it.name }, first)
                }
                4 -> if (restore) RestoredStep(container, settings, first, save)
                    else TorrentStep(container, settings, first, next, busy, save)
                5 -> settings?.takeIf { it.profileId?.value == firstId }?.let { current ->
                    PreferencesStep(current.autoPick, current.subtitleDefault ?: SubtitleDefault.IF_AUDIO_DIFFERS, save)
                }
            }
        }
    }
}

/** Each language describes itself in its own words, whatever is selected. */
@Composable
private fun LanguageStep(language: String, first: FocusRequester, choose: (String) -> Unit) {
    val copy = rememberProfileText()
    // The step opens on the current choice; later choices must not move the requester under the focus.
    val entry = remember { language }
    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.ChoiceGap)) {
        listOf(Triple("ru-RU", R.string.profile_onb_lang_ru, R.string.profile_onb_lang_ru_hint),
            Triple("en-US", R.string.profile_onb_lang_en, R.string.profile_onb_lang_en_hint)).forEach { (code, name, hint) ->
            ChoiceCard(copy(name), copy(hint), { choose(code) }, Modifier.width(PlasmaOnboarding.ChoiceWidth)
                .then(if (code == entry) Modifier.focusRequester(first) else Modifier), selected = code == language) {
                RadioMark(code == language)
            }
        }
    }
}

@Composable
private fun ProfileStep(name: String, onName: (String) -> Unit, color: ProfileColor, onColor: (ProfileColor) -> Unit,
                        first: FocusRequester) {
    val copy = rememberProfileText()
    val colorEntry = remember { FocusRequester() }
    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.AvatarGap)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(PlasmaOnboarding.AvatarLabelGap),
            modifier = Modifier.padding(top = PlasmaOnboarding.FieldLabelGap)) {
            ProfileAvatar(name, color, PlasmaOnboarding.Avatar)
            Text(copy(R.string.profile_preview), style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextSecondary)
        }
        Column(Modifier.width(PlasmaOnboarding.FormWidth)) {
            val label = copy(R.string.profile_name)
            Text(label, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
            Spacer(Modifier.height(PlasmaOnboarding.FieldLabelGap))
            NameField(name, onName, label, Modifier.focusRequester(first), onDown = { colorEntry.requestFocus() })
            Spacer(Modifier.height(PlasmaSpace.x3))
            Text(copy(R.string.profile_color), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
            Spacer(Modifier.height(PlasmaSpace.x2))
            OnboardingColors(color, colorEntry, onColor)
        }
    }
}

/** Short set of the auto-pick rules (8.10, mockup onb-5-prefs); the rest stays in Settings. */
@Composable
private fun PreferencesStep(prefs: AutoPickPreferences, subtitles: SubtitleDefault,
                            save: (Map<SettingDefinition, String>) -> Unit) {
    val copy = rememberProfileText()
    Column(verticalArrangement = Arrangement.spacedBy(PlasmaOnboarding.GroupGap)) {
        val qualities = listOf(VideoResolution.UHD_4K, VideoResolution.FULL_HD, VideoResolution.HD, null)
        ChipGroup(copy(R.string.profile_onb_quality), qualities,
            label = { it?.let(::qualityLabel) ?: copy(R.string.profile_onb_quality_any) },
            selected = { if (it == null) prefs.qualities.isEmpty() else it in prefs.qualities }) {
            save(mapOf(SettingKeys.AUTOPICK_QUALITY to encodeList(qualityNames(toggleQuality(prefs.qualities, it)))))
        }
        val voices = listOf(VoiceKind.DUB, VoiceKind.MVO, VoiceKind.AVO, VoiceKind.ORIGINAL)
        ChipGroup(copy(R.string.profile_onb_voice), voices, label = { voiceName(copy, it) },
            selected = { it in prefs.voices }) { kind ->
            val next = if (kind in prefs.voices) prefs.voices - kind else prefs.voices + kind
            save(mapOf(SettingKeys.AUTOPICK_VOICES to encodeList(VoiceKind.entries.filter { it in next }.map { it.name })))
        }
        ChipGroup(copy(R.string.profile_onb_subtitles), SubtitleDefault.entries, label = {
            copy(when (it) {
                SubtitleDefault.OFF -> R.string.profile_onb_subtitles_off
                SubtitleDefault.IF_AUDIO_DIFFERS -> R.string.profile_onb_subtitles_audio
                SubtitleDefault.ALWAYS -> R.string.profile_onb_subtitles_always
            })
        }, selected = { it == subtitles }) { save(mapOf(SettingKeys.SUBTITLE_DEFAULT to it.name)) }
    }
}

/** A titled row of chips. Entering from another row lands on the (first) selected chip. */
@Composable
private fun <T> ChipGroup(title: String, options: List<T>, label: (T) -> String, selected: (T) -> Boolean, onClick: (T) -> Unit) {
    val entry = remember { FocusRequester() }
    val target = options.indexOfFirst(selected).coerceAtLeast(0)
    Column(verticalArrangement = Arrangement.spacedBy(PlasmaOnboarding.GroupLabelGap)) {
        Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = PlasmaColors.TextSecondary)
        Row(Modifier.focusProperties { onEnter = { entry.requestFocus() } }.focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.ChipGap)) {
            options.forEachIndexed { index, option ->
                OnboardingChip(label(option), selected(option),
                    if (index == target) Modifier.focusRequester(entry) else Modifier) { onClick(option) }
            }
        }
    }
}

internal fun qualityLabel(quality: VideoResolution): String =
    if (quality == VideoResolution.UHD_4K) "4K" else app.plasmatv.core.model.source.AutoPick.qualityLabel(quality)

internal fun qualitySummary(
    qualities: Set<VideoResolution>,
    any: String,
    label: (VideoResolution) -> String = ::qualityLabel,
): String = qualities.sortedByDescending { it.lines }.joinToString(", ", transform = label).ifEmpty { any }

internal fun voiceName(copy: ProfileText, kind: VoiceKind): String = when (kind) {
    VoiceKind.DUB -> copy(R.string.profile_onb_voice_dub)
    VoiceKind.MVO -> copy(R.string.profile_onb_voice_mvo)
    VoiceKind.AVO -> copy(R.string.profile_onb_voice_avo)
    VoiceKind.ORIGINAL -> copy(R.string.profile_onb_voice_original)
    // Kinds without a chip here can only arrive from Settings or sync.
    else -> kind.label
}

/**
 * The palette key is for storage and sync; the screen reader gets a name in the interface language (N7).
 * ONB-FIX-2 п.5 (REV-ONB-2 F5): [resolve] подменяет поиск строки (в UI это [ProfileText], в юните —
 * таблица ресурсов без Android), поэтому подпись каждого цвета вычислима и проверяема в обоих языках.
 */
internal fun colorName(color: ProfileColor, resolve: (Int) -> String): String = when (color) {
    ProfileColor.lavender -> resolve(R.string.profile_color_lavender)
    ProfileColor.mint -> resolve(R.string.profile_color_mint)
    ProfileColor.sky -> resolve(R.string.profile_color_sky)
    ProfileColor.peach -> resolve(R.string.profile_color_peach)
    ProfileColor.rose -> resolve(R.string.profile_color_rose)
    ProfileColor.lemon -> resolve(R.string.profile_color_lemon)
    ProfileColor.aqua -> resolve(R.string.profile_color_aqua)
    ProfileColor.silver -> resolve(R.string.profile_color_silver)
}
