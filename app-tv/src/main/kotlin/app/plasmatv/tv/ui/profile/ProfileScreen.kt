package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.R
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.style.TextAlign
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.tv.material3.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.profile.*
import app.plasmatv.design.*
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.profile.PinResult
import app.plasmatv.tv.data.profile.ProfileRepository
import app.plasmatv.tv.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

@Composable
internal fun ProfileAvatar(name: String, color: ProfileColor, size: Dp, locked: Boolean = false,
                           editing: Boolean = false) {
    Box(Modifier.size(size).background(Color(color.argb), CircleShape), contentAlignment = Alignment.Center) {
        val initial = name.trim().takeIf { it.isNotEmpty() }?.let {
            val code = it.codePoints().filter(Character::isLetter).findFirst().orElse(it.codePointAt(0))
            String(Character.toChars(code)).uppercase()
        } ?: "+"
        Text(initial, color = PlasmaColors.Bg, fontWeight = FontWeight.Bold, fontSize = (size.value * .46f).sp,
            maxLines = 1)
        if (editing) Box(Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = .55f), CircleShape),
            contentAlignment = Alignment.Center) { Icon(Icons.Filled.Edit, null, Modifier.size(PlasmaSize.EditIcon)) }
        if (locked) Box(Modifier.align(Alignment.BottomEnd).size(size * .25f)
            .background(PlasmaColors.Surface2, CircleShape).border(PlasmaSize.MenuBorder, PlasmaColors.Bg, CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Lock, "PIN", Modifier.size(size * .15f))
        }
    }
}

private sealed interface ProfilePage {
    data object Picker : ProfilePage
    data object Manage : ProfilePage
    data class Verify(val profile: Profile, val edit: Boolean) : ProfilePage
    data class Edit(val profile: Profile?, val managing: Boolean) : ProfilePage
}

/** Owns profile routes while the background shell retains its navigation and focus on cancel. */
@Composable
internal fun ProfileScreen(container: AppContainer, root: Boolean, manage: Boolean = false,
                           restored: Boolean = false, direct: Profile? = null, add: Boolean = false,
                           onboardingProgress: Pair<Int, Int> = 3 to 4, onCancel: () -> Unit, onSelected: () -> Unit) {
    val copy = rememberProfileText()
    val observedProfiles by container.profiles.profiles.collectAsState(initial = null)
    val profiles = observedProfiles
    if (profiles == null) {
        ProfileBackground {}
        return
    }
    val startup by container.profiles.startup.collectAsState()
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<ProfilePage>(when {
        direct?.hasPin == true -> ProfilePage.Verify(direct, edit = true)
        direct != null || add -> ProfilePage.Edit(direct, managing = true)
        manage -> ProfilePage.Manage
        else -> ProfilePage.Picker
    }) }
    var lastFocus by remember { mutableStateOf(startup.last) }
    var authorization by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun back() {
        error = null
        authorization = ""
        if (direct != null || add) { onCancel(); return }
        page = when (val current = page) {
            ProfilePage.Manage -> if (manage) { onCancel(); current } else ProfilePage.Picker
            is ProfilePage.Edit -> if (current.managing) ProfilePage.Manage else ProfilePage.Picker
            is ProfilePage.Verify -> if (current.edit) ProfilePage.Manage else ProfilePage.Picker
            ProfilePage.Picker -> { onCancel(); current }
        }
    }

    fun open(profile: Profile) {
        lastFocus = profile.id
        if (page == ProfilePage.Manage) {
            page = if (profile.hasPin) ProfilePage.Verify(profile, edit = true) else ProfilePage.Edit(profile, managing = true)
        } else if (profile.hasPin) {
            page = ProfilePage.Verify(profile, edit = false)
        } else if (!busy) {
            scope.launch {
                busy = true
                try {
                    if (container.activateProfile(profile.id) == PinResult.Accepted) onSelected()
                    else error = copy(R.string.profile_list_changed)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = copy(R.string.profile_open_failed) }
                finally { busy = false }
            }
        }
    }

    BackHandler(!busy && (page != ProfilePage.Picker || !root)) { back() }
    ProfileBackground(firstStart = restored) {
        when (val current = page) {
            ProfilePage.Picker, ProfilePage.Manage -> ProfilePicker(
                profiles, lastFocus ?: startup.last, startup.last,
                managing = current == ProfilePage.Manage, restored = restored, onboardingProgress = onboardingProgress,
                onChoose = ::open, onAdd = { page = ProfilePage.Edit(null, current == ProfilePage.Manage) },
                onSecondary = when {
                    current == ProfilePage.Manage -> ::back
                    restored -> ::back
                    else -> { { page = ProfilePage.Manage } }
                },
            )
            is ProfilePage.Verify -> PinScreen(current.profile, copy(R.string.profile_pin_prompt), recover = true) { code ->
                val result = if (current.edit) container.profiles.verify(current.profile.id, code)
                    else container.activateProfile(current.profile.id, code)
                if (result == PinResult.Accepted) {
                    if (current.edit) {
                        authorization = code
                        page = ProfilePage.Edit(current.profile, true)
                    } else onSelected()
                }
                result
            }
            is ProfilePage.Edit -> ProfileForm(container, current.profile, profiles, authorization,
                // On the first start a new profile begins with the language of step 1.
                newLanguage = if (restored) LocalUiLanguage.current else "ru-RU",
                onCancel = ::back, onSaved = { id ->
                    lastFocus = id
                    if (current.managing) back() else {
                        authorization = ""
                        page = ProfilePage.Picker
                        if (restored) {
                            val created = container.profiles.profiles.first().first { it.id == id }
                            if (created.hasPin) page = ProfilePage.Verify(created, edit = false)
                            else if (container.activateProfile(id) == PinResult.Accepted) onSelected()
                        }
                    }
                })
        }
        error?.let { Text(it, Modifier.align(Alignment.BottomCenter).padding(bottom = PlasmaSpace.FormGap), color = PlasmaColors.Danger) }
    }
}

@Composable
internal fun ProfileBackground(firstStart: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val background = remember {
        Brush.radialGradient(listOf(PlasmaBackdrop.ProfileGlow, PlasmaColors.Bg), radius = 780f)
    }
    Box(Modifier.fillMaxSize()) {
        val layer = Modifier.matchParentSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        Box(if (firstStart) layer.background(PlasmaColors.Bg).drawBehind {
            spot(Offset(size.width * .85f, 0f), size.width * .6f, size.height * .7f, .6f, PlasmaBackdrop.SpotTop)
            spot(Offset(0f, size.height), size.width * .4f, size.height * .5f, .7f, PlasmaBackdrop.SpotBottom)
        } else layer.background(background))
        content()
    }
}

/** CSS `radial-gradient(ellipse rx ry at center, color, transparent fade)` of the onb-* mockups. */
private fun DrawScope.spot(center: Offset, rx: Float, ry: Float, fade: Float, color: Color) {
    scale(1f, ry / rx, center) {
        drawCircle(Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, rx * fade), rx * fade, center)
    }
}

@Composable
private fun ProfilePicker(profiles: List<Profile>, focus: ProfileId?, last: ProfileId?, managing: Boolean,
                          restored: Boolean, onboardingProgress: Pair<Int, Int>,
                          onChoose: (Profile) -> Unit, onAdd: () -> Unit, onSecondary: () -> Unit) {
    val copy = rememberProfileText()
    val default = profiles.firstOrNull { it.id == focus } ?: profiles.firstOrNull()
    val entry = remember { FocusRequester() }
    val scroll = rememberLazyListState(profiles.indexOf(default).coerceAtLeast(0).let { (it - 3).coerceAtLeast(0) })
    val secondary = remember { FocusRequester() }
    LaunchedEffect(default?.id, managing) {
        if (default != null) scroll.scrollToItem((profiles.indexOf(default) - 3).coerceAtLeast(0))
        withFrameNanos { }
        if (!runCatching { entry.requestFocus() }.getOrDefault(false)) secondary.requestFocus()
    }
    if (restored) {
        // The same picker works for both optional sync and interrupted local setup.
        OnboardingScaffold(onboardingProgress.first, onboardingProgress.second, copy(R.string.profile_picker_title),
            copy.count(R.plurals.profile_onb_profiles_found, profiles.size),
            footer = { BackButton(onSecondary, enabled = true, Modifier.focusRequester(secondary)) }) {
            // The side inset keeps the enlarged first tile inside the clip; the offset puts it back on the margin.
            LazyRow(state = scroll, modifier = Modifier.offset(x = -PlasmaSpace.x2),
                contentPadding = PaddingValues(horizontal = PlasmaSpace.x2, vertical = PlasmaOnboarding.TileTop),
                horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.TileGap)) {
                items(profiles, key = { it.id.value }) { profile ->
                    ProfileTile(profile, profile.name, false,
                        if (profile.id == default?.id) Modifier.focusRequester(entry) else Modifier,
                        firstStart = true) { onChoose(profile) }
                }
                if (profiles.size < ProfileRepository.LIMIT) item("add") {
                    ProfileTile(null, copy(R.string.profile_new_profile), false,
                        if (default == null) Modifier.focusRequester(entry) else Modifier,
                        firstStart = true, onClick = onAdd)
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(vertical = PlasmaSpace.x8), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(app.plasmatv.design.R.drawable.plasma_logo_horizontal), "Plasma TV",
            Modifier.width(PlasmaOnboarding.PickerLogoWidth).height(PlasmaOnboarding.PickerLogoHeight))
        // Заголовок остаётся на прежнем месте; кнопку управления опускаем отдельно к уровню макета (F4).
        Spacer(Modifier.weight(2f))
        Text(if (managing) copy(R.string.profile_manager_title) else copy(R.string.profile_picker_title), style = MaterialTheme.typography.displayMedium)
        Spacer(Modifier.height(PlasmaSpace.x2))
        val previous = profiles.firstOrNull { it.id == last }
        val subtitle = when {
            managing -> copy(R.string.profile_manager_hint)
            previous != null -> copy(R.string.profile_last, previous.name)
            else -> null
        }
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary) }
        Spacer(Modifier.height(PlasmaSpace.x10))
        LazyRow(state = scroll, modifier = Modifier.widthIn(max = PlasmaSize.PickerRowMax),
            contentPadding = PaddingValues(PlasmaSpace.x3), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.TileGap, Alignment.CenterHorizontally)) {
            items(profiles, key = { it.id.value }) { profile ->
                ProfileTile(profile, profile.name, managing,
                    if (profile.id == default?.id) Modifier.focusRequester(entry) else Modifier) { onChoose(profile) }
            }
            if (profiles.size < ProfileRepository.LIMIT) item("add") {
                ProfileTile(null, copy(R.string.profile_add), false,
                    if (default == null) Modifier.focusRequester(entry) else Modifier, onClick = onAdd)
            }
        }
        Spacer(Modifier.height(PlasmaSpace.x16))
        OutlinedButton(onSecondary, Modifier.focusRequester(secondary)) {
            // Карандаш у «Управлять профилями» (макет profile-pick.html).
            if (!managing) {
                PlasmaIconImage(PlasmaIcon.Edit)
                Spacer(Modifier.width(PlasmaSpace.x2))
            }
            Text(if (managing) copy(R.string.profile_done) else copy(R.string.profile_manager_title))
        }
        Spacer(Modifier.weight(3f))
    }
}

@Composable
private fun ProfileTile(profile: Profile?, label: String, managing: Boolean, modifier: Modifier,
                        /** Tile of mockup onb-2c-who: wider, centred, the name in up to two lines. */
                        firstStart: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    androidx.tv.material3.Button(onClick, modifier.onFocusChanged { focused = it.isFocused }
        .width(if (firstStart) PlasmaOnboarding.TileWidth else PlasmaOnboarding.PickerTile),
        shape = ButtonDefaults.shape(RectangleShape), scale = ButtonDefaults.scale(focusedScale = 1.08f),
        contentPadding = PaddingValues(PlasmaSpace.Zero),
        colors = ButtonDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent,
            pressedContainerColor = Color.Transparent)) {
        Column(if (firstStart) Modifier.fillMaxWidth() else Modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(PlasmaSize.ContinueHeight).then(if (focused) Modifier.border(PlasmaSize.FocusWidth, PlasmaColors.Focus, CircleShape) else Modifier),
                contentAlignment = Alignment.Center) {
                if (profile != null) ProfileAvatar(profile.name, profile.color, PlasmaSize.PickerAvatar, profile.hasPin, managing)
                else Text("+", Modifier.size(PlasmaSize.PickerAvatar).drawWithCache {
                    val stroke = Stroke(width = PlasmaSize.AddDashStroke.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(PlasmaSize.AddDashOn.toPx(), PlasmaSize.AddDashOff.toPx())))
                    onDrawBehind { drawCircle(PlasmaColors.Surface4, radius = size.minDimension / 2 - stroke.width / 2, style = stroke) }
                }.wrapContentSize(),
                    style = MaterialTheme.typography.displaySmall, color = PlasmaColors.TextSecondary)
            }
            Text(label, Modifier.padding(top = if (firstStart) PlasmaSpace.x1 else PlasmaSpace.Zero),
                style = MaterialTheme.typography.titleMedium,
                color = if (focused) PlasmaColors.TextPrimary else PlasmaColors.TextSecondary,
                maxLines = if (firstStart) 2 else 1,
                textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PinScreen(profile: Profile, prompt: String, recover: Boolean, onPin: suspend (String) -> PinResult) {
    val copy = rememberProfileText()
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    var digits by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<PinResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var failures by remember { mutableIntStateOf(0) }
    val shift = remember { Animatable(0f) }
    val reduced = LocalReducedMotion.current
    LaunchedEffect(failures) {
        if (failures > 0 && !reduced) shift.animateTo(0f, keyframes {
            durationMillis = 180
            -7f at 45; 7f at 90; -3f at 135
        })
    }
    LaunchedEffect(help) { if (!help) { withFrameNanos { }; first.requestFocus() } }
    fun digit(value: String) {
        if (busy) return
        result = null
        digits = (digits + value).take(4)
        if (digits.length != 4) return
        busy = true
        scope.launch {
            try {
                result = onPin(digits)
                if (result == PinResult.Incorrect || result == PinResult.Locked) failures++
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { result = PinResult.Changed }
            finally { digits = ""; busy = false }
        }
    }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent {
        val code = it.nativeKeyEvent.keyCode
        val number = when (code) {
            in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> code - android.view.KeyEvent.KEYCODE_0
            in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 -> code - android.view.KeyEvent.KEYCODE_NUMPAD_0
            else -> null
        }
        when {
            number != null -> { if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) digit(number.toString()); true }
            it.key == Key.Backspace -> { if (it.type == KeyEventType.KeyDown && !busy) digits = digits.dropLast(1); true }
            else -> false
        }
    }, contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSize.PinGap)) {
            Column(Modifier.width(PlasmaSize.PinColumn), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                ProfileAvatar(profile.name, profile.color, PlasmaSize.PinAvatar, profile.hasPin)
                Text(profile.name, style = MaterialTheme.typography.displaySmall)
                Text(prompt, style = MaterialTheme.typography.titleMedium)
                Row(Modifier.graphicsLayer { translationX = shift.value.dp.toPx() }, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.RowPadding)) {
                    repeat(4) { index ->
                        val border = when {
                            result == PinResult.Incorrect || result == PinResult.Locked -> PlasmaColors.Danger
                            index == digits.length -> PlasmaColors.Focus
                            else -> PlasmaColors.Surface2
                        }
                        Box(Modifier.size(PlasmaSize.PinDigit, PlasmaSize.PinDigitHeight).background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Sm))
                            .border(PlasmaSize.FocusWidth, border, RoundedCornerShape(PlasmaShape.Sm)), contentAlignment = Alignment.Center) {
                            if (index < digits.length) Text("●")
                        }
                    }
                }
                Text(when (result) {
                    PinResult.Incorrect -> copy(R.string.profile_pin_failed)
                    PinResult.Locked -> copy(R.string.profile_pin_wait)
                    PinResult.Changed -> copy(R.string.profile_pin_profile_changed)
                    else -> copy(R.string.profile_pin_remote_hint)
                }, color = if (result == null) PlasmaColors.TextSecondary else PlasmaColors.Danger)
                if (recover) GhostButton({ help = true }) { Text(copy(R.string.profile_pin_forgot)) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                listOf(listOf("1","2","3"), listOf("4","5","6"), listOf("7","8","9"), listOf("","0","⌫")).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                        row.forEach { value ->
                            if (value.isEmpty()) Spacer(Modifier.size(PlasmaSize.PinKey, PlasmaSize.PinKeyHeight))
                            else OutlinedButton({ if (value == "⌫") { if (!busy) digits = digits.dropLast(1) } else digit(value) },
                                Modifier.size(PlasmaSize.PinKey, PlasmaSize.PinKeyHeight).then(if (value == "1") Modifier.focusRequester(first) else Modifier)) { Text(value) }
                        }
                    }
                }
            }
        }
        if (help) OptionSheet(copy(R.string.profile_pin_forgot), { help = false }, closeLabel = copy(R.string.profile_understood)) {
            Text(copy(R.string.profile_pin_help))
        }
    }
}

@Composable
private fun ProfileForm(container: AppContainer, profile: Profile?, profiles: List<Profile>,
                        authorization: String, newLanguage: String, onCancel: () -> Unit,
                        onSaved: suspend (ProfileId) -> Unit) {
    val copy = rememberProfileText()
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    val colorEntry = remember { FocusRequester() }
    val pinFocus = remember { FocusRequester() }
    val deleteFocus = remember { FocusRequester() }
    var name by remember { mutableStateOf(profile?.name.orEmpty()) }
    var color by remember { mutableStateOf(profile?.color ?: availableColor(profiles)) }
    var language by remember { mutableStateOf(newLanguage) }
    var languageOpen by remember { mutableStateOf(false) }
    var settingPin by remember { mutableStateOf(false) }
    var pinDraft by remember { mutableStateOf<String?>(null) }
    var replacement by remember { mutableStateOf<String?>(null) }
    var keepPin by remember { mutableStateOf(true) }
    var deleting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(profile?.id) {
        if (profile != null) language = container.settings.language(profile.id)
    }
    var pinEditorVisited by remember { mutableStateOf(false) }
    LaunchedEffect(settingPin) {
        if (settingPin) pinEditorVisited = true
        else {
            withFrameNanos { }
            if (pinEditorVisited) pinFocus.requestFocus() else first.requestFocus()
        }
    }
    BackHandler(settingPin) { settingPin = false; pinDraft = null }
    if (settingPin) {
        val pinProfile = Profile(profile?.id ?: remember { ProfileId.new() }, name.trim().ifEmpty { copy(R.string.profile_settings_default_title) }, color, false, 0)
        PinScreen(pinProfile, if (pinDraft == null) copy(R.string.profile_pin_create) else copy(R.string.profile_pin_repeat), recover = false) { code ->
            when {
                pinDraft == null -> { pinDraft = code; PinResult.Accepted }
                pinDraft != code -> PinResult.Incorrect
                else -> {
                    replacement = code
                    keepPin = false
                    pinDraft = null
                    settingPin = false
                    PinResult.Accepted
                }
            }
        }
        return
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = copy(R.string.profile_edit_failed) }
            finally { busy = false }
        }
    }

    // 8.20, profile-edit.html: поля от 112 dp — на странице шелла меню остаётся слева (A59-P4 3).
    Column(Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd,
        top = PlasmaSpace.SafeTop, bottom = PlasmaSpace.SafeTop),
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.FormGap)) {
        Text(if (profile == null) copy(R.string.profile_new_profile) else copy(R.string.profile_edit_profile), style = MaterialTheme.typography.headlineLarge)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.ColumnGap), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(PlasmaSize.SettingValueMax), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                ProfileAvatar(name, color, PlasmaOnboarding.Avatar)
                Text(copy(R.string.profile_preview), color = PlasmaColors.TextSecondary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                // Имя — поле ввода (макет — label с курсором), не строка с редактором (8.20).
                Text(copy(R.string.profile_name), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
                NameField(name, { name = it }, copy(R.string.profile_name), Modifier.focusRequester(first),
                    onDown = { colorEntry.requestFocus() })
                Text(copy(R.string.profile_color), color = PlasmaColors.TextSecondary)
                ColorPicker(color, colorEntry) { color = it }
                SettingRow(copy(R.string.profile_language),
                    "${languages.getValue(language)} · ${copy(R.string.profile_language_own)}", { languageOpen = true },
                    icon = PlasmaIcon.Display)
                val hasPin = if (keepPin) profile?.hasPin == true else replacement != null
                SwitchRow(copy(R.string.profile_pin_label), copy(R.string.profile_pin_enabled), hasPin, { enabled ->
                    if (enabled) settingPin = true else { replacement = null; keepPin = false }
                }, modifier = Modifier.focusRequester(pinFocus), icon = PlasmaIcon.Lock)
                if (hasPin) GhostButton({ settingPin = true }) { Text(copy(R.string.profile_pin_change)) }
                error?.let { Text(it, color = PlasmaColors.Danger) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = {
                val trimmed = name.trim()
                if (!validProfileName(trimmed)) { error = copy(R.string.profile_onb_name_length); return@Button }
                run {
                    val id = if (profile == null) container.profiles.create(trimmed, color, replacement)
                    else {
                        val result = container.profiles.edit(profile.id, trimmed, color, authorization, keepPin, replacement)
                        if (result != PinResult.Accepted) { error = copy(R.string.profile_edit_changed); return@run }
                        profile.id
                    }
                    if (container.settings.language(id) != language) container.settings.setLanguage(id, language)
                    onSaved(id)
                }
            }, enabled = !busy) {
                PlasmaIconImage(PlasmaIcon.Check)
                Spacer(Modifier.width(PlasmaSpace.x2))
                Text(copy(R.string.profile_save))
            }
            OutlinedButton(onCancel) { Text(copy(R.string.profile_cancel)) }
            Spacer(Modifier.weight(1f))
            if (profile != null && profiles.size > 1) GhostButton({ deleting = true }, Modifier.focusRequester(deleteFocus)) {
                PlasmaIconImage(PlasmaIcon.Trash)
                Spacer(Modifier.width(PlasmaSpace.x2))
                Text(copy(R.string.profile_delete_profile), color = PlasmaColors.Danger)
            }
        }
    }

    if (languageOpen) OptionSheet(copy(R.string.profile_language), { languageOpen = false }) {
        languages.forEach { (code, label) -> OptionRow(label, null, code == language, { language = code; languageOpen = false }) }
    }
    if (deleting && profile != null) {
        RegisterModal()
        Dialog(onDismissRequest = { if (!busy) { deleting = false; deleteFocus.requestFocus() } },
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val cancel = remember { FocusRequester() }
            Column(Modifier.width(PlasmaSize.DeleteDialog).background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Lg)).padding(PlasmaSpace.SafeTop),
                verticalArrangement = Arrangement.spacedBy(PlasmaOnboarding.PanelPadding)) {
                ProfileAvatar(profile.name, profile.color, PlasmaSize.DialogAvatar)
                Text(copy(R.string.profile_confirm_title, profile.name), style = MaterialTheme.typography.titleLarge)
                Text(copy(R.string.profile_confirm_delete),
                    color = PlasmaColors.TextSecondary)
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                    OutlinedButton({ deleting = false; deleteFocus.requestFocus() }, Modifier.focusRequester(cancel)) { Text(copy(R.string.profile_cancel)) }
                    Button(onClick = { run {
                        if (container.profiles.delete(profile.id, authorization) == PinResult.Accepted) onCancel()
                        else { deleting = false; error = copy(R.string.profile_delete_failed) }
                    } }, enabled = !busy) { Text(copy(R.string.profile_remove), color = PlasmaColors.Danger) }
                }
            }
            LaunchedEffect(Unit) { withFrameNanos { }; cancel.requestFocus() }
        }
    }
}

internal val languages = linkedMapOf("ru-RU" to "Русский", "en-US" to "English")

internal fun availableColor(profiles: List<Profile>) =
    ProfileColor.entries.firstOrNull { color -> profiles.none { it.color == color } } ?: ProfileColor.lavender

internal fun validProfileName(value: String): Boolean {
    val name = value.trim()
    return name.codePointCount(0, name.length) in 1..20
}

/** Swatches of the profile colour; [entry] takes the focus from the name field (Down). */
@Composable
internal fun ColorPicker(color: ProfileColor, entry: FocusRequester, choose: (ProfileColor) -> Unit) {
    Row(Modifier.focusRow(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        ProfileColor.entries.forEachIndexed { index, option ->
            var focused by remember { mutableStateOf(false) }
            androidx.tv.material3.Button(onClick = { choose(option) },
                modifier = Modifier.size(PlasmaSize.Button).onFocusChanged { focused = it.isFocused }
                    .then(if (index == 0) Modifier.focusRequester(entry) else Modifier)
                    .then(if (focused) Modifier.border(PlasmaSize.FocusWidth, PlasmaColors.Focus, CircleShape) else Modifier),
                scale = ButtonDefaults.scale(focusedScale = 1f), contentPadding = PaddingValues(PlasmaSpace.SwatchPadding),
                colors = ButtonDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent)) {
                Box(Modifier.fillMaxSize().background(Color(option.argb), CircleShape), contentAlignment = Alignment.Center) {
                    if (color == option) Text("✓", color = PlasmaColors.Bg)
                }
            }
        }
    }
}

@Composable
internal fun ProfileOverlay(container: AppContainer, manage: Boolean, direct: Profile? = null, add: Boolean = false, onDismiss: () -> Unit) {
    RegisterModal()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ProfileScreen(container, root = false, manage = manage, direct = direct, add = add, onCancel = onDismiss, onSelected = onDismiss)
    }
}
