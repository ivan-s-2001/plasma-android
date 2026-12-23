package app.plasmatv.tv.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.qualityNames
import app.plasmatv.tv.data.toggleQuality
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.VOICE_LANGUAGE_TEXT
import app.plasmatv.tv.data.encodeList
import app.plasmatv.tv.data.voiceLongName
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.qualityLabel
import app.plasmatv.tv.ui.profile.rememberProfileText

/**
 * Воспроизведение › Автовыбор раздачи (8.10, settings-autopick.html). Chips toggle on OK; rows open
 * their editor on OK. Translation is chosen by kind, not by studio (owner 2026-11-24). Every value is shared with the user's other devices (8.12).
 */
@Composable
internal fun AutoPickPage(p: AutoPickPreferences, container: AppContainer, save: (Map<SettingDefinition, String>) -> Unit,
                          focus: FocusRequester) {
    val text = rememberProfileText()
    var editing by remember { mutableStateOf<String?>(null) }
    val hdrNote by produceState<String?>(null, text) {
        val tv = container.tvCapabilities.await()
        value = when {
            tv == null -> text(R.string.autopick_hdr_unknown)
            tv.dynamicRanges.isEmpty() -> text(R.string.autopick_hdr_none)
            else -> text(R.string.autopick_hdr_tv, tv.dynamicRanges.map { when (it) {
                DynamicRange.DOLBY_VISION -> "Dolby Vision"; DynamicRange.HDR10_PLUS -> "HDR10+"; else -> "HDR10" } }.distinct().joinToString(", "))
        }
    }
    SettingsPage(text(R.string.playback_autopick), parent = text(R.string.settings_section_playback)) {
        SwitchRow(text(R.string.autopick_enabled),
            text(if (p.enabled) R.string.autopick_enabled_on else R.string.autopick_enabled_off),
            p.enabled, { save(mapOf(SettingKeys.AUTOPICK_ENABLED to it.toString())) }, Modifier.focusRequester(focus), icon = PlasmaIcon.Play)
        ChipGroup(text(R.string.profile_onb_quality)) {
            (VideoResolution.entries.asReversed() + listOf(null)).forEach { q ->
                FilterChip(q?.let(::qualityLabel) ?: text(R.string.profile_onb_quality_any), if (q == null) p.qualities.isEmpty() else q in p.qualities, onClick = {
                    save(mapOf(SettingKeys.AUTOPICK_QUALITY to encodeList(qualityNames(toggleQuality(p.qualities, q)))))
                })
            }
        }
        ChipGroup(text(R.string.profile_onb_voice)) {
            VoiceKind.entries.forEach { kind ->
                FilterChip(text(voiceLongName(kind)), kind in p.voices, onClick = {
                    val next = if (kind in p.voices) p.voices - kind else p.voices + kind
                    save(mapOf(SettingKeys.AUTOPICK_VOICES to encodeList(VoiceKind.entries.filter { it in next }.map { it.name })))
                })
            }
            FilterChip(text(R.string.autopick_any_voice), p.voices.isEmpty(),
                onClick = { save(mapOf(SettingKeys.AUTOPICK_VOICES to encodeList(emptyList()))) })
        }
        SettingRow(text(R.string.autopick_language),
            VOICE_LANGUAGE_TEXT[p.voiceLanguage]?.let { text(it) } ?: p.voiceLanguage, { editing = "language" }, icon = PlasmaIcon.Tune)
        SettingRow(text(R.string.autopick_hdr),
            listOfNotNull(text(if (p.allowHdr) R.string.autopick_hdr_supported else R.string.autopick_hdr_off), hdrNote).joinToString(" · "),
            { editing = "hdr" }, icon = PlasmaIcon.Display)
        SettingRow(text(R.string.autopick_seeders), text(R.string.autopick_seeders_value, p.minSeeders),
            { editing = "seeders" }, icon = PlasmaIcon.Server)
        Footnote(text(R.string.autopick_note))
    }
    when (editing) {
        "language" -> OptionSheet(text(R.string.autopick_language), { editing = null }, subtitle = text(R.string.autopick_language_subtitle)) {
            VOICE_LANGUAGE_TEXT.forEach { (code, title) ->
                OptionRow(text(title), null, p.voiceLanguage == code, { save(mapOf(SettingKeys.AUTOPICK_LANGUAGE to code)); editing = null })
            }
        }
        "hdr" -> OptionSheet(text(R.string.autopick_hdr), { editing = null }) {
            OptionRow(text(R.string.autopick_hdr_supported), hdrNote, p.allowHdr, { save(mapOf(SettingKeys.AUTOPICK_HDR to "true")); editing = null })
            OptionRow(text(R.string.autopick_hdr_off), text(R.string.autopick_hdr_off_hint), !p.allowHdr,
                { save(mapOf(SettingKeys.AUTOPICK_HDR to "false")); editing = null })
        }
        "seeders" -> OptionSheet(text(R.string.autopick_seeders), { editing = null }, subtitle = text(R.string.autopick_seeders_subtitle)) {
            listOf(1, 3, 5, 10, 20, 50).forEach { n ->
                OptionRow("$n", null, p.minSeeders == n, { save(mapOf(SettingKeys.AUTOPICK_MIN_SEEDERS to n.toString())); editing = null })
            }
        }
        else -> Unit
    }
}

@Composable
private fun ChipGroup(title: String, chips: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextSecondary)
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(Modifier.focusRow(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
            verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) { chips() }
    }
}
