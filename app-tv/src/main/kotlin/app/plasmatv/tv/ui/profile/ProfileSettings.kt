package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.tv.data.profile.ProfileRepository
import app.plasmatv.tv.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The «Профили» section. Editing opens a page of the shell ([onEdit] with the profile id or null for
 * a new one), so the menu stays on the left (A59-P4 3); [returning] restores the focus on the tile.
 */
@Composable
internal fun ProfileSettings(container: AppContainer, first: FocusRequester,
                             onEdit: (profileId: String?, add: Boolean) -> Unit,
                             lastAnchor: String?, onAnchorChanged: (String?) -> Unit,
                             returning: Boolean, onReturned: () -> Unit) {
    val copy = rememberProfileText()
    val profiles by container.profiles.profiles.collectAsState(initial = emptyList())
    val current by container.currentProfile.id.collectAsState()
    val startup by container.profiles.startup.collectAsState()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf(false) }
    val anchors = remember { mutableMapOf<String, FocusRequester>() }
    val add = remember { FocusRequester() }

    LaunchedEffect(returning) {
        if (!returning) return@LaunchedEffect
        withFrameNanos { }
        val anchor = lastAnchor?.takeIf { key -> profiles.any { it.id.value == key } }?.let { anchors[it] } ?: add
        if (!runCatching { anchor.requestFocus() }.getOrDefault(false)) runCatching { first.requestFocus() }
        onReturned()
    }
    fun save(openLast: Boolean? = null, openSingle: Boolean? = null) = scope.launch {
        try { container.profiles.setStartup(openLast, openSingle); error = false }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
    }

    SettingsPage(copy(R.string.profile_profiles)) {
        SettingsTileRow { tile ->
            itemsIndexed(profiles, key = { _, profile -> profile.id.value }) { index, profile ->
                val focus = remember { FocusRequester() }
                DisposableEffect(profile.id) {
                    anchors[profile.id.value] = focus
                    onDispose { anchors.remove(profile.id.value) }
                }
                val caption = when (profileTileCaption(profile.id == current, profile.hasPin)) {
                    ProfileTileCaption.Current -> copy(R.string.profile_current)
                    ProfileTileCaption.Pin -> copy(R.string.profile_pin_caption)
                    ProfileTileCaption.Edit -> copy(R.string.profile_edit)
                }
                // Три равные плитки ряда (settings-profiles.html, REV-A59-P3-2 F3): плитка не растёт от имени.
                ProfileTile(profile.name, caption, { onAnchorChanged(profile.id.value); onEdit(profile.id.value, false) },
                    Modifier.width(tile).focusRequester(focus)
                        .then(if (index == 0) Modifier.focusRequester(first) else Modifier)) {
                    ProfileAvatar(profile.name, profile.color, PlasmaSize.ProfileTileAvatar, profile.hasPin)
                }
            }
        }
        if (canAddProfile(profiles.size)) SettingRow(copy(R.string.profile_add_profile),
            copy(R.string.profile_add_profile_hint, ProfileRepository.LIMIT), { onAnchorChanged(null); onEdit(null, true) },
            Modifier.focusRequester(add).then(if (profiles.isEmpty()) Modifier.focusRequester(first) else Modifier),
            icon = PlasmaIcon.Add)
        val lastName = lastProfileName(profiles, startup.last, current)
        SwitchRow(copy(R.string.profile_open_last),
            lastName?.let { copy(R.string.profile_open_last_hint_named, it) } ?: copy(R.string.profile_open_last_hint),
            startup.openLast, { save(openLast = it) }, icon = PlasmaIcon.History)
        SwitchRow(copy(R.string.profile_open_single), copy(R.string.profile_open_single_hint),
            startup.openSingle, { save(openSingle = it) }, icon = PlasmaIcon.Person)
        Footnote(copy(R.string.profile_profiles_hint))
    }
    if (error) Text(copy(R.string.profile_startup_failed), color = PlasmaColors.Danger)
}
