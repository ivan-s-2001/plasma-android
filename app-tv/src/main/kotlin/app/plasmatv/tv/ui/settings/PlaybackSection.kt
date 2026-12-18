package app.plasmatv.tv.ui.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.SubtitleDefault
import app.plasmatv.tv.data.subtitleName
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.playback.ExternalPlayer
import app.plasmatv.tv.playback.ExternalPlayerProtocol
import app.plasmatv.tv.playback.OTHER_PLAYER
import app.plasmatv.tv.playback.installedExternalPlayers
import app.plasmatv.tv.playback.supportedPlayers
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.profile.qualityLabel
import app.plasmatv.tv.ui.profile.qualitySummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Words the one-line sum-up of the auto-pick rules is made of (a test seam: the lookups are resources on a device). */
internal class AutoPickWords(val on: String, val off: String, val anyQuality: String, val anyVoice: String,
                             val quality: (VideoResolution) -> String, val voice: (VoiceKind) -> String)

/** «Включён · 1080p · Дубляж, ПМ»: the state, then the quality and the first three kinds in priority order, the rest counted. */
internal fun autoPickSummary(p: AutoPickPreferences, words: AutoPickWords): String {
    if (!p.enabled) return words.off
    val kinds = VoiceKind.entries.filter { it in p.voices }
    val voices = if (kinds.isEmpty()) words.anyVoice else kinds.take(3).joinToString(", ", transform = words.voice) +
        if (kinds.size > 3) " +${kinds.size - 3}" else ""
    return listOf(words.on, qualitySummary(p.qualities, words.anyQuality, words.quality), voices).joinToString(" · ")
}

/** Until the person chooses, playback does what the onboarding shows as chosen: Russian subtitles when the audio is not Russian. */
internal fun effectiveSubtitles(stored: SubtitleDefault?): SubtitleDefault = stored ?: SubtitleDefault.IF_AUDIO_DIFFERS

@StringRes
internal fun voiceShortName(kind: VoiceKind): Int = when (kind) {
    VoiceKind.DUB -> R.string.profile_onb_voice_dub
    VoiceKind.MVO -> R.string.profile_onb_voice_mvo
    VoiceKind.DVO -> R.string.voice_short_dvo
    VoiceKind.VO -> R.string.voice_short_vo
    VoiceKind.AVO -> R.string.profile_onb_voice_avo
    VoiceKind.AMATEUR -> R.string.voice_short_amateur
    VoiceKind.ORIGINAL -> R.string.voice_short_original
}

/** The «Автовыбор» page opened from the «Воспроизведение» row, and the focus Back owes to that row. */
internal data class AutoPickNav(val open: Boolean = false, val focusRow: Boolean = false) {
    fun show() = copy(open = true)
    /** «Назад» closes the page and the focus returns to the row it was opened from. */
    fun back() = AutoPickNav(open = false, focusRow = true)
    fun focused() = copy(focusRow = false)
    /** Moving to another section forgets the page and the debt. */
    fun otherSection() = AutoPickNav()

    companion object {
        val Saver = androidx.compose.runtime.saveable.listSaver<AutoPickNav, Boolean>(
            save = { listOf(it.open, it.focusRow) },
            restore = { AutoPickNav(it[0], it[1]) },
        )
    }
}

/** What the «Назад» key does to the navigation while the auto-pick page is open. */
internal fun backFromAutoPick(nav: AutoPickNav): AutoPickNav = nav.back()

/**
 * «Воспроизведение» (`settings-player.html`): the auto-pick rules open their own page («Воспроизведение › Автовыбор
 * раздачи»), then the player, the screen frame rate, subtitles and the buffer. «Звук на ресивер», «HDR» outside the
 * auto-pick rules are deferred.
 */
@Composable
internal fun PlaybackSection(container: AppContainer, s: AppSettings, first: FocusRequester,
                             save: (Map<SettingDefinition, String>) -> Unit, onOpenAutoPick: () -> Unit,
                             returnToAutoPick: Boolean, onReturned: () -> Unit, onError: () -> Unit) {
    val text = rememberProfileText()
    val row = remember { FocusRequester() }
    LaunchedEffect(returnToAutoPick) {
        if (returnToAutoPick) { withFrameNanos { }; runCatching { row.requestFocus() }; onReturned() }
    }
    SettingsPage(text(R.string.settings_section_playback)) {
        val words = AutoPickWords(text(R.string.playback_autopick_on), text(R.string.playback_autopick_off),
            text(R.string.playback_autopick_any_quality), text(R.string.playback_autopick_any_voice),
            quality = ::qualityLabel, voice = { text(voiceShortName(it)) })
        SettingRow(text(R.string.playback_autopick), autoPickSummary(s.autoPick, words), onOpenAutoPick,
            Modifier.focusRequester(row).focusRequester(first), icon = PlasmaIcon.Play)
        PlayerSetting(s.playerPackage) { save(mapOf(SettingKeys.PLAYER_PACKAGE to it.orEmpty())) }
        SwitchRow(text(R.string.playback_frame_rate), text(R.string.playback_frame_rate_hint), s.frameRateAuto,
            { save(mapOf(SettingKeys.FRAME_RATE_AUTO to it.toString())) }, icon = PlasmaIcon.Display)
        SwitchRow(text(R.string.playback_next_episode), text(R.string.playback_next_episode_hint), s.nextEpisodeAutoPlay,
            { save(mapOf(SettingKeys.NEXT_EPISODE_AUTO_PLAY to it.toString())) }, icon = PlasmaIcon.Play)
        SubtitlesRow(s.subtitleDefault) { save(mapOf(SettingKeys.SUBTITLE_DEFAULT to it.name)) }
        BufferSection(s.buffer, s.playerPackage != null, { change ->
            // In the app scope: leaving the screen must not lose the last press.
            container.appScope.launch {
                try { container.settings.updatePlayerBuffer(change) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { onError() }
            }
        })
        Footnote(text(R.string.playback_compat_note))
    }
}

@Composable
private fun SubtitlesRow(stored: SubtitleDefault?, onChange: (SubtitleDefault) -> Unit) {
    val text = rememberProfileText()
    var choosing by remember { mutableStateOf(false) }
    val current = effectiveSubtitles(stored)
    SettingRow(text(R.string.playback_subtitles), text(subtitleName(current)), { choosing = true }, icon = PlasmaIcon.Info)
    if (choosing) OptionSheet(text(R.string.playback_subtitles), { choosing = false },
        subtitle = text(R.string.playback_subtitles_subtitle)) {
        SubtitleDefault.entries.forEach { option ->
            OptionRow(text(subtitleName(option)), null, option == current, { onChange(option); choosing = false })
        }
    }
}

/** «Встроенный» or «Внешний»; the external app is a separate row, asked once on switching to «Внешний». */
@Composable
private fun PlayerSetting(selected: String?, onSelect: (String?) -> Unit) {
    val text = rememberProfileText()
    val context = LocalContext.current
    var editing by remember { mutableStateOf<PlayerSheet?>(null) }
    val players by produceState<List<ExternalPlayer>?>(null, context, editing) { value = installedExternalPlayers(context) }
    val protocol = selected?.let(ExternalPlayerProtocol::forPackage)
    SettingRow(text(R.string.player_title), text(if (selected == null) R.string.player_builtin else R.string.player_external),
        { editing = PlayerSheet.KIND }, icon = PlasmaIcon.Play)
    if (selected != null) {
        val entry = supportedPlayers.firstOrNull { selected in it.packages }
        val app = when {
            protocol == null -> text(R.string.player_other)
            players == null -> "…"
            players?.any { it.packageName == selected } == true -> entry?.title ?: selected
            else -> text(R.string.player_app_missing, entry?.title ?: selected)
        }
        SettingRow(text(R.string.player_external_app), app, { editing = PlayerSheet.APP }, icon = PlasmaIcon.Open)
        if (protocol == null) StatusCard(StatusLevel.Warning, text(R.string.player_unsaved_title), text(R.string.player_unsaved_body))
    }
    when (editing) {
        PlayerSheet.KIND -> OptionSheet(text(R.string.player_title), { editing = null }) {
            OptionRow(text(R.string.player_builtin), null, selected == null, { onSelect(null); editing = null })
            // Nothing is saved until the app is chosen: Back keeps the built-in player.
            OptionRow(text(R.string.player_external), null, selected != null, { editing = PlayerSheet.APP.takeIf { selected == null } })
        }
        // Shown with the list ready, so that initial focus does not jump to «Другой».
        PlayerSheet.APP -> players?.let { available ->
            OptionSheet(text(R.string.player_external_app), { editing = null }) {
                fun choose(packageName: String) {
                    onSelect(packageName)
                    editing = null
                }
                // Every supported player is listed; the installed ones come first.
                supportedPlayers.map { entry -> entry to available.filter { it.packageName in entry.packages } }
                    .sortedBy { (_, installed) -> installed.isEmpty() }
                    .forEach { (entry, installed) ->
                        if (installed.isEmpty()) key(entry.title) {
                            OptionRow(entry.title, text(R.string.player_not_installed), false, {}, enabled = false)
                        } else installed.forEach { player ->
                            key(player.packageName) {
                                // Several builds of one player are told apart by the names they give themselves.
                                OptionRow(if (installed.size == 1) entry.title else player.label, null,
                                    selected == player.packageName, { choose(player.packageName) })
                            }
                        }
                    }
                OptionRow(text(R.string.player_other), text(R.string.player_other_hint), selected != null && protocol == null,
                    { choose(OTHER_PLAYER) })
            }
        }
        null -> Unit
    }
}

private enum class PlayerSheet { KIND, APP }
