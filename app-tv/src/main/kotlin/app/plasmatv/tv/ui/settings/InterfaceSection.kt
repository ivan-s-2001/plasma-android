package app.plasmatv.tv.ui.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.rememberProfileText

/** A language of the interface, named in its own words whatever is selected. */
internal class InterfaceLanguage(val code: String, @StringRes val name: Int)

internal val INTERFACE_LANGUAGES = listOf(
    InterfaceLanguage("ru-RU", R.string.profile_onb_lang_ru), InterfaceLanguage("en-US", R.string.profile_onb_lang_en),
)

/** An unknown code reads as Russian, the way the interface itself falls back. */
@StringRes
internal fun interfaceLanguageName(code: String): Int = (INTERFACE_LANGUAGES.firstOrNull { it.code == code } ?: INTERFACE_LANGUAGES.first()).name

/** What choosing [code] in the language sheet writes: the language key of the current profile and nothing else. */
internal fun languageChange(code: String): Map<SettingDefinition, String> = mapOf(SettingKeys.LANGUAGE to code)

/** The language sheet's choice: saved to the profile at once. */
internal fun chooseLanguage(save: (Map<SettingDefinition, String>) -> Unit, code: String) = save(languageChange(code))

/**
 * «Интерфейс» (`settings-interface.html`): the language of the CURRENT profile (decision 2026-11-25, docs/30-profiles.md:
 * it travels with the profile, there is no device language), the screensaver, reduced motion, then recommendations.
 * Poster status is a profile setting.
 */
@Composable
internal fun InterfaceSection(container: AppContainer, s: AppSettings, first: FocusRequester,
                              save: (Map<SettingDefinition, String>) -> Unit) {
    val text = rememberProfileText()
    SettingsPage(text(R.string.settings_section_interface)) {
        LanguageRow(container, s.language, Modifier.focusRequester(first)) { chooseLanguage(save, it) }
        ScreensaverRow(s.screensaverMinutes) { save(mapOf(SettingKeys.SCREENSAVER_MINUTES to it.toString())) }
        SwitchRow(text(R.string.settings_reduced_motion), text(R.string.settings_reduced_motion_hint), s.reducedMotion,
            { save(mapOf(SettingKeys.REDUCED_MOTION to it.toString())) }, icon = PlasmaIcon.Display)
        SwitchRow(text(R.string.settings_poster_status), text(R.string.settings_poster_status_hint), s.posterWatchStatus,
            { save(mapOf(SettingKeys.POSTER_WATCH_STATUS to it.toString())) }, icon = PlasmaIcon.Check)
        SettingGroupLabel(text(R.string.settings_catalog_visibility))
        SwitchRow(text(R.string.settings_catalog_hide_upcoming), text(R.string.settings_catalog_hide_upcoming_hint),
            s.catalogHideUpcoming, { save(mapOf(SettingKeys.CATALOG_HIDE_UPCOMING to it.toString())) }, icon = PlasmaIcon.History)
        SwitchRow(text(R.string.settings_catalog_hide_watched), text(R.string.settings_catalog_hide_watched_hint),
            s.catalogHideWatched, { save(mapOf(SettingKeys.CATALOG_HIDE_WATCHED to it.toString())) }, icon = PlasmaIcon.Check)
        CatalogRatingRow(s.catalogMinRating) { save(mapOf(SettingKeys.CATALOG_MIN_RATING to it.toString())) }
        RecommendationsBlock(s.recoUseHistory, save)
    }
}

@Composable
private fun LanguageRow(container: AppContainer, language: String, modifier: Modifier, onChange: (String) -> Unit) {
    val text = rememberProfileText()
    var choosing by remember { mutableStateOf(false) }
    val profiles by container.profiles.profiles.collectAsState(initial = emptyList())
    val current by container.currentProfile.id.collectAsState()
    SettingRow(text(R.string.settings_language), text(interfaceLanguageName(language)), { choosing = true }, modifier,
        icon = PlasmaIcon.Display)
    if (choosing) OptionSheet(text(R.string.settings_language), { choosing = false },
        subtitle = profiles.firstOrNull { it.id == current }?.let { text(R.string.settings_language_subtitle, it.name) }) {
        INTERFACE_LANGUAGES.forEach { option ->
            OptionRow(text(option.name), null, option.code == language, { onChange(option.code); choosing = false })
        }
    }
}

/** A local discovery threshold applies to both home and catalog; unknown ratings are retained. */
@Composable
private fun CatalogRatingRow(value: Int, onChange: (Int) -> Unit) {
    val text = rememberProfileText()
    var choosing by remember { mutableStateOf(false) }
    fun label(rating: Int) = if (rating == 0) text(R.string.browse_any) else "$rating+"
    SettingRow(text(R.string.settings_catalog_min_rating), label(value), { choosing = true }, icon = PlasmaIcon.Check)
    if (choosing) OptionSheet(text(R.string.settings_catalog_min_rating), { choosing = false },
        subtitle = text(R.string.settings_catalog_min_rating_hint)) {
        listOf(0, 6, 7, 8).forEach { rating ->
            OptionRow(label(rating), null, rating == value, { onChange(rating); choosing = false })
        }
    }
}

/** «Заставка» (8.18): timeout without a remote key; stored on this TV only (DEVICE). */
@Composable
private fun ScreensaverRow(minutes: Int, onChange: (Int) -> Unit) {
    val text = rememberProfileText()
    var choosing by remember { mutableStateOf(false) }
    SettingRow(text(R.string.settings_screensaver),
        if (minutes <= 0) text(R.string.setting_screensaver_off) else text(R.string.settings_screensaver_after, minutes),
        { choosing = true }, icon = PlasmaIcon.History)
    if (choosing) OptionSheet(text(R.string.settings_screensaver), { choosing = false },
        subtitle = text(R.string.settings_screensaver_subtitle)) {
        ScreensaverTiming.TIMEOUT_CHOICES.forEach { value ->
            FilterChip(if (value <= 0) text(R.string.setting_screensaver_off) else text(R.string.setting_screensaver_after, value), value == minutes,
                onClick = { onChange(value); choosing = false })
        }
    }
}

/**
 * «Рекомендации» (8.19, docs/29-recommendations.md): the switch and the reset, both SHARED. The reset stores the
 * time; only what is watched after it shapes the taste, the history itself stays.
 */
@Composable
private fun RecommendationsBlock(useHistory: Boolean, save: (Map<SettingDefinition, String>) -> Unit) {
    val text = rememberProfileText()
    var confirming by remember { mutableStateOf(false) }
    SettingGroupLabel(text(R.string.settings_reco_group))
    SwitchRow(text(R.string.settings_reco_history), text(R.string.settings_reco_history_hint), useHistory,
        { save(mapOf(SettingKeys.RECO_USE_HISTORY to it.toString())) }, icon = PlasmaIcon.Sparkle)
    SettingRow(text(R.string.settings_reco_reset), null, { confirming = true }, icon = PlasmaIcon.History)
    Footnote(text(R.string.settings_reco_note))
    if (confirming) {
        // Dangerous and shared with the other TVs (8.15): the safe action has the focus.
        DangerDialog(text(R.string.settings_reco_reset_title), text(R.string.settings_reco_reset_body),
            text(R.string.settings_reset), text(R.string.settings_cancel),
            onCancel = { confirming = false },
            onConfirm = {
                save(mapOf(SettingKeys.RECO_RESET_AT to System.currentTimeMillis().toString())); confirming = false
            },
            icon = PlasmaIcon.History)
    }
}
