package app.plasmatv.tv.ui.profile

import android.view.KeyEvent
import app.plasmatv.tv.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.design.*
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.encodeList
import app.plasmatv.tv.data.profile.PinResult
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
    val startup by container.profiles.startup.collectAsState()
    val googleEnabled by container.googleSync.enabled.collectAsState()
    val oneDriveEnabled by container.oneDriveSync.enabled.collectAsState()
    val yandexEnabled by container.yandexSync.enabled.collectAsState()
    val plasmaEnabled by container.plasmaSync.enabled.collectAsState()
    val syncEnabled = googleEnabled || oneDriveEnabled || yandexEnabled || plasmaEnabled
    val alreadyRestored by container.profiles.onboardingRestored.collectAsState(initial = false)
    // 1: welcome/language; 2: optional cloud sync; 3: new profile or existing picker;
    // 4: optional existing-profile summary. A fresh setup only visits 1 and 3.
    var stage by rememberSaveable { mutableIntStateOf(1) }
    var restore by rememberSaveable { mutableStateOf(false) }
    var visitedSync by rememberSaveable { mutableStateOf(false) }
    var existingPicker by rememberSaveable { mutableStateOf(false) }
    val copy = rememberProfileText()
    var newProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    var defaultDraft by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableStateOf(ProfileColor.lavender.name) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val first = remember(stage) { FocusRequester() }
    val nameFocus = remember(stage) { FocusRequester() }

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
        stage = when (stage) {
            4 -> { existingPicker = true; 3 }
            3 -> if (visitedSync) 2 else 1
            else -> 1
        }
    }

    fun proceedToProfiles() = run {
        val found = container.profiles.profiles.first()
        // Existing local data (e.g. first launch was interrupted) has the same
        // PIN-safe selection path as restored data, even without sync enabled.
        val path = quickOnboardingPath(found, startup)
        restore = path.restore
        if (!restore) {
            val defaultName = copy(R.string.profile_onb_default_name)
            if (draft.isBlank() || draft == defaultDraft) draft = defaultName
            defaultDraft = defaultName
        }
        val selected = path.autoSelect?.let { container.activateProfile(it) } == PinResult.Accepted
        existingPicker = restore && !selected
        stage = if (selected) 4 else 3
    }

    fun saveProfile() = run {
        val existing = container.profiles.profiles.first()
        // A retry after creating the profile must not create another one. Only
        // this freshly created profile receives automatic initial preferences.
        val newId = newProfileId?.let(::ProfileId)?.takeIf { id -> existing.any { it.id == id } }
        if (newId == null && existing.isNotEmpty()) {
            restore = true
            existingPicker = true
            stage = 3
            return@run
        }
        val name = draft.trim().ifEmpty { copy(R.string.profile_onb_default_name) }
        if (!validProfileName(name)) {
            error = copy(R.string.profile_onb_name_length)
            return@run
        }
        val id = newId ?: container.profiles.create(name, ProfileColor.valueOf(color)).also { newProfileId = it.value }
        check(container.activateProfile(id) == PinResult.Accepted)
        container.settings.setLanguage(id, language)
        // The normal device default is the embedded engine. No device write here:
        // interrupted/restored setups must keep their saved engine settings.
        // On this newly created profile let AutoPick choose any supported quality.
        container.settings.setAll(mapOf(SettingKeys.AUTOPICK_QUALITY to encodeList(emptyList())))
        container.finishOnboarding()
    }
    val save: (Map<SettingDefinition, String>) -> Unit = { values -> run { container.settings.setAll(values) } }

    BackHandler(stage > 1 && !busy) { back() }
    if (stage == 3 && restore) {
        ProfileScreen(container, root = true, restored = true,
            onboardingProgress = quickOnboardingProgress(stage, visitedSync, existingPicker = true),
            onCancel = ::back, onSelected = { existingPicker = true; stage = 4 })
        return
    }

    var entryFocusDone by remember(stage) { mutableStateOf(false) }
    var entryFocusNavigated by remember(stage) { mutableStateOf(false) }
    LaunchedEffect(stage, settings) {
        if (entryFocusDone) return@LaunchedEffect
        // An older interrupted five-step setup may have saved step 4 or 5.
        // Re-select its existing profile rather than assuming it is safe to open.
        if (stage >= 4 && (!restore || container.currentProfile.id.value == null)) {
            proceedToProfiles()
            return@LaunchedEffect
        }
        if (!entryFocusShouldRequest(stage, restore, settings != null, entryFocusNavigated)) return@LaunchedEffect
        withFrameNanos { }
        first.requestFocus()
        entryFocusDone = true
    }

    val (step, total) = quickOnboardingProgress(stage, visitedSync, existingPicker)
    val existingSummary = restore && stage == 4
    val finish = stage == 3 || existingSummary
    val title = copy(when (stage) {
        1 -> R.string.profile_onb_welcome
        2 -> R.string.profile_onb_sync_title
        3 -> R.string.profile_onb_create
        else -> R.string.profile_onb_restore
    })
    val description = copy(when (stage) {
        1 -> R.string.profile_onb_welcome_hint
        2 -> R.string.profile_onb_sync_hint
        3 -> R.string.profile_onb_quick_hint
        else -> when {
            googleEnabled -> R.string.profile_onb_restore_hint
            oneDriveEnabled -> R.string.onedrive_restore_hint
            yandexEnabled -> R.string.yandex_restore_hint
            plasmaEnabled -> R.string.sync_plasma_restore_hint
            else -> R.string.profile_onb_resume_hint
        }
    })
    val onboardingKeys = Modifier.onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        if (native.action == KeyEvent.ACTION_DOWN && native.keyCode in ENTRY_NAVIGATION_KEYS) entryFocusNavigated = true
        false
    }
    ProfileBackground(firstStart = true) {
        OnboardingScaffold(step, total, title, description, modifier = onboardingKeys, error = error, footer = {
            if (stage > 1 && !existingSummary) BackButton(::back, enabled = !busy)
            if (stage == 1) {
                OutlinedButton({ visitedSync = true; stage = 2 }, enabled = !busy) {
                    Text(copy(R.string.profile_onb_restore_action))
                }
            }
            val advance: () -> Unit = {
                when (stage) {
                    1 -> { visitedSync = false; proceedToProfiles() }
                    2 -> proceedToProfiles()
                    3 -> saveProfile()
                    else -> run { container.finishOnboarding() }
                }
            }
            if (stage == 2 && !syncEnabled && !alreadyRestored) {
                OutlinedButton(advance, Modifier.focusProperties { right = FocusRequester.Cancel }, enabled = !busy) {
                    Text(copy(R.string.profile_onb_skip))
                }
            } else {
                NextButton(copy(if (finish) R.string.profile_onb_start else R.string.profile_onb_next), advance,
                    if (finish) Modifier.focusRequester(first) else Modifier, enabled = !busy, start = finish)
            }
        }) {
            when (stage) {
                1 -> LanguageStep(language, first, onLanguage)
                2 -> SyncStep(container, first)
                3 -> ProfileStep(draft, { draft = it; error = null }, ProfileColor.valueOf(color), { color = it.name }, nameFocus)
                4 -> if (existingSummary) RestoredStep(container, settings, first, save)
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
