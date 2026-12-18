package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.R
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.design.*

private val STEP_TEXT = 11.sp

/**
 * Frame of every first-start step (8.13, mockups onb-*): logo, step counter, title, one or two lines
 * of explanation, content and the buttons at the bottom right. Positions are fixed, so a status or an
 * error never moves what is under the focus.
 */
@Composable
internal fun OnboardingScaffold(step: Int, total: Int, title: String, description: String,
                                modifier: Modifier = Modifier, error: String? = null,
                                footer: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val copy = rememberProfileText()
    Box(Modifier.fillMaxSize().then(modifier)) {
        Image(painterResource(app.plasmatv.design.R.drawable.plasma_logo_horizontal), "Plasma TV",
            Modifier.padding(start = PlasmaOnboarding.Margin, top = PlasmaOnboarding.LogoTop)
                .size(PlasmaOnboarding.LogoWidth, PlasmaOnboarding.LogoHeight), contentScale = ContentScale.Fit)
        Row(Modifier.align(Alignment.TopEnd).padding(top = PlasmaOnboarding.StepTop, end = PlasmaOnboarding.Margin)
            .height(PlasmaOnboarding.StepHeight),
            horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.SegmentGap), verticalAlignment = Alignment.CenterVertically) {
            Text(copy(R.string.profile_step, step, total), Modifier.padding(end = PlasmaOnboarding.StepTextGap)
                .wrapContentHeight(unbounded = true),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = STEP_TEXT), color = PlasmaColors.TextTertiary)
            repeat(total) {
                Box(Modifier.size(PlasmaOnboarding.SegmentWidth, PlasmaOnboarding.SegmentHeight)
                    .background(if (it < step) PlasmaColors.Plasma else PlasmaColors.Surface4,
                        RoundedCornerShape(PlasmaOnboarding.SegmentRadius)))
            }
        }
        Column(Modifier.padding(start = PlasmaOnboarding.Margin, end = PlasmaOnboarding.Margin, top = PlasmaOnboarding.TitleTop)) {
            // displayM is taller than in the mockups: lift the title alone, the description keeps its place.
            Text(title, Modifier.offset(y = -PlasmaOnboarding.TitleLift), style = MaterialTheme.typography.displayMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(description, Modifier.widthIn(max = PlasmaOnboarding.DescriptionWidth),
                style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary, maxLines = 2)
        }
        Column(Modifier.fillMaxWidth().padding(start = PlasmaOnboarding.Margin, end = PlasmaOnboarding.Margin,
            top = PlasmaOnboarding.ContentTop), content = content)
        error?.let {
            Box(Modifier.padding(start = PlasmaOnboarding.Margin, top = PlasmaOnboarding.FooterTop)
                .width(PlasmaOnboarding.ErrorWidth).height(PlasmaSize.Button), contentAlignment = Alignment.CenterStart) {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Danger, maxLines = 2)
            }
        }
        Row(Modifier.align(Alignment.TopEnd).padding(top = PlasmaOnboarding.FooterTop, end = PlasmaOnboarding.Margin)
            .focusGroup(), horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.FooterGap),
            verticalAlignment = Alignment.CenterVertically, content = footer)
    }
}

@Composable
internal fun BackButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    // The leftmost button of the footer: Left must not jump up into the content.
    GhostButton({ if (enabled) onClick() }, modifier.focusProperties { left = FocusRequester.Cancel }) {
        Text(rememberProfileText()(R.string.profile_back))
    }
}

/** Rightmost primary button: «Далее» with a chevron after the text, or «Начать смотреть» with «play». */
@Composable
internal fun NextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                        start: Boolean = false) {
    // Right has nowhere to go from the last button; without this the focus jumped up into the content.
    Button(onClick, modifier.focusProperties { right = FocusRequester.Cancel }, enabled = enabled,
        contentPadding = PaddingValues(start = if (start) PlasmaSpace.x4 else PlasmaSpace.x5,
            end = if (start) PlasmaSpace.x5 else PlasmaSpace.x3)) {
        if (start) {
            Icon(Icons.Filled.PlayArrow, null, Modifier.size(PlasmaSize.Icon))
            Spacer(Modifier.width(PlasmaSpace.x2))
        }
        Text(text)
        if (!start) {
            Spacer(Modifier.width(PlasmaSpace.x1))
            PlasmaIconImage(PlasmaIcon.Chevron, size = PlasmaSize.RailIcon)
        }
    }
}

@Composable
internal fun RadioMark(selected: Boolean) {
    Box(Modifier.size(PlasmaOnboarding.Radio)
        .border(PlasmaOnboarding.RadioStroke, if (selected) PlasmaColors.Plasma else PlasmaColors.StrokeStrong, CircleShape),
        contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(PlasmaOnboarding.RadioDot).background(PlasmaColors.Plasma, CircleShape))
    }
}

/**
 * Large choice (8.13): leading mark, title with an optional badge and a hint. A disabled card
 * is shown but never takes the focus. A busy card ([busy]) stays a focusable button — the focus is
 * preserved — but is visibly marked: a repeated press while a write is in flight is rejected with
 * this clear state instead of being dropped silently (ONB-FIX-2 п.4, REV-ONB-2 F4).
 */
@Composable
internal fun ChoiceCard(title: String, hint: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                        selected: Boolean = false, enabled: Boolean = true, busy: Boolean = false,
                        badge: String? = null, height: androidx.compose.ui.unit.Dp = PlasmaOnboarding.ChoiceHeight,
                        leading: @Composable () -> Unit) {
    val shape = RoundedCornerShape(PlasmaShape.Panel)
    val rest = if (selected) PlasmaColors.PlasmaContainer else PlasmaColors.Surface1.copy(alpha = PlasmaScrim.Shade)
    // busy keeps the card focusable (focus preserved) but fades the text to the busy mark.
    val contentColor = if (busy) PlasmaColors.TextTertiary else PlasmaColors.TextPrimary
    val body: @Composable () -> Unit = {
        // The TV button keeps its content at the top; the row centres it in the fixed height.
        Row(Modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
            verticalAlignment = Alignment.CenterVertically) {
            leading()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaOnboarding.ChoiceTextGap)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    badge?.let { Badge(it) }
                }
                Text(hint, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (enabled && !busy) PlasmaColors.TextSecondary else PlasmaColors.TextTertiary)
            }
        }
    }
    if (!enabled) {
        // Not a disabled TV button: it fades the whole card on top of textTertiary (6.1, rule 5).
        Box(modifier.height(height).background(rest, shape).semantics(mergeDescendants = true) { disabled() }
            .padding(horizontal = PlasmaSpace.x4)) {
            CompositionLocalProvider(LocalContentColor provides PlasmaColors.TextTertiary, content = body)
        }
        return
    }
    androidx.tv.material3.Button(onClick = onClick,
        modifier = modifier.height(height).plasmaFocus(shape, 1f).semantics { this.selected = selected },
        shape = ButtonDefaults.shape(shape), contentPadding = PaddingValues(horizontal = PlasmaSpace.x4),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = rest, contentColor = contentColor,
            focusedContainerColor = PlasmaColors.Surface3, focusedContentColor = contentColor)) { body() }
}

@Composable
private fun Badge(text: String) {
    Box(Modifier.height(PlasmaOnboarding.BadgeHeight)
        .background(PlasmaColors.Surface4, RoundedCornerShape(PlasmaOnboarding.BadgeRadius))
        .padding(horizontal = PlasmaOnboarding.BadgePadding), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = PlasmaColors.TextSecondary, maxLines = 1)
    }
}

/** Inline name field (8.13, 3b). Focus alone keeps it read-only; OK opens the system keyboard. */
@Composable
internal fun NameField(value: String, onValue: (String) -> Unit, label: String, modifier: Modifier = Modifier,
                       onDown: () -> Unit) {
    val copy = rememberProfileText()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(PlasmaShape.Sm)
    LaunchedEffect(editing) { if (editing) keyboard?.show() }
    fun done() { editing = false; keyboard?.hide() }
    val openKeyboard = copy(R.string.profile_onb_open_keyboard)
    BasicTextField(value = value, onValueChange = onValue, singleLine = true, readOnly = !editing,
        textStyle = MaterialTheme.typography.titleMedium.copy(color = PlasmaColors.TextPrimary),
        cursorBrush = SolidColor(PlasmaColors.Plasma),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { done() }),
        modifier = modifier.size(PlasmaOnboarding.FieldWidth, PlasmaOnboarding.FieldHeight)
            .onFocusChanged {
                if (!it.isFocused && editing) done()
                focused = it.isFocused
            }
            .onPreviewKeyEvent { event ->
                val down = event.type == KeyEventType.KeyDown
                when {
                    // An open keyboard takes OK itself: a press that arrives here always asks for the keyboard,
                    // also after «Назад» hid it.
                    event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter -> {
                        if (event.type == KeyEventType.KeyUp) { if (editing) keyboard?.show() else editing = true }
                        true
                    }
                    event.key == Key.DirectionDown -> { if (down) { done(); onDown() }; true }
                    event.key == Key.DirectionUp -> { if (down) { done(); focusManager.moveFocus(FocusDirection.Up) }; true }
                    !editing && (event.key == Key.DirectionLeft || event.key == Key.DirectionRight) -> true
                    else -> false
                }
            }
            .semantics {
                contentDescription = label
                if (!editing) onClick(openKeyboard) { editing = true; true }
            },
        decorationBox = { input ->
            Box(Modifier.fillMaxSize().background(PlasmaColors.Surface2, shape)
                .then(if (focused) Modifier.border(PlasmaSize.FocusWidth, PlasmaColors.Focus, shape) else Modifier)
                .padding(horizontal = PlasmaSpace.x3), contentAlignment = Alignment.CenterStart) { input() }
        })
}

/** Eight profile colors (44 dp). Entering the row from above or below lands on the chosen one. */
@Composable
internal fun OnboardingColors(color: ProfileColor, entry: FocusRequester, choose: (ProfileColor) -> Unit) {
    val copy = rememberProfileText()
    Row(Modifier.padding(PlasmaOnboarding.ColorInset).focusProperties { onEnter = { entry.requestFocus() } }.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.ColorGap)) {
        ProfileColor.entries.forEach { option ->
            val fill = Color(option.argb)
            androidx.tv.material3.Button(onClick = { choose(option) },
                modifier = Modifier.size(PlasmaOnboarding.ColorSize)
                    .then(if (option == color) Modifier.focusRequester(entry) else Modifier)
                    .plasmaFocus(CircleShape, 1f).semantics { selected = option == color; contentDescription = colorName(option) { id -> copy(id) } },
                shape = ButtonDefaults.shape(CircleShape), scale = ButtonDefaults.scale(focusedScale = 1f),
                contentPadding = PaddingValues(),
                colors = ButtonDefaults.colors(containerColor = fill, focusedContainerColor = fill, pressedContainerColor = fill,
                    contentColor = PlasmaColors.Bg, focusedContentColor = PlasmaColors.Bg)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (color == option) PlasmaIconImage(PlasmaIcon.Check)
                }
            }
        }
    }
}

/**
 * The 36 dp filter chip with the padding of mockup onb-5-prefs. A clickable surface, not a TV button:
 * the button keeps a 58 dp minimum width, and «4K» is 47 dp.
 */
@Composable
internal fun OnboardingChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Surface(onClick = onClick,
        modifier = modifier.height(PlasmaSize.Chip).plasmaFocus(shape, 1.04f).semantics { this.selected = selected },
        shape = ClickableSurfaceDefaults.shape(shape), scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) PlasmaColors.PlasmaContainer else PlasmaColors.Surface3,
            contentColor = if (selected) PlasmaColors.PlasmaText else PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus,
            pressedContainerColor = PlasmaColors.Focus, pressedContentColor = PlasmaColors.OnFocus)) {
        Box(Modifier.fillMaxHeight().padding(start = PlasmaSpace.x4, end = PlasmaSpace.x3), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** Row of the torrent panel: icon, name, address and a check mark on the server in use. */
@Composable
internal fun ServerChoiceRow(icon: PlasmaIcon, title: String, detail: String, selected: Boolean, onClick: () -> Unit,
                             modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(PlasmaOnboarding.ServerRowRadius)
    androidx.tv.material3.Button(onClick = onClick,
        // Nothing to the right of the panel: Right must not drop to the footer.
        modifier = modifier.fillMaxWidth().height(PlasmaOnboarding.ServerRow).focusProperties { right = FocusRequester.Cancel }
            .semantics { this.selected = selected },
        shape = ButtonDefaults.shape(shape), contentPadding = PaddingValues(horizontal = PlasmaSpace.x3),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = PlasmaColors.Surface2, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        Row(Modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
            verticalAlignment = Alignment.CenterVertically) {
            PlasmaIconImage(icon, size = PlasmaOnboarding.ServerIcon)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = LocalContentColor.current.copy(alpha = .75f))
            }
            Box(Modifier.size(PlasmaSize.RailIcon)) { if (selected) PlasmaIconImage(PlasmaIcon.Check, size = PlasmaSize.RailIcon) }
        }
    }
}

internal data class InputField(val label: String, val initial: String, val secret: Boolean = false,
                               /** Null: password, URI for a single value, plain text for a pair. */
                               val keyboard: KeyboardType? = null)

/** Editor of one or two values in the interface language; applied only by «Применить» or the keyboard. */
@Composable
internal fun OnboardingInputDialog(title: String, fields: List<InputField>, onDismiss: () -> Unit,
                                   validate: (List<String>) -> String? = { null }, onApply: (List<String>) -> Unit) {
    val copy = rememberProfileText()
    val keyboard = LocalSoftwareKeyboardController.current
    var values by remember { mutableStateOf(fields.map { it.initial }) }
    var problem by remember { mutableStateOf<String?>(null) }
    val inputs = remember { fields.map { FocusRequester() } }
    val applyFocus = remember { FocusRequester() }
    val secure = fields.any { it.secret }
    fun apply() {
        problem = validate(values)
        if (problem != null) return
        keyboard?.hide()
        onApply(values)
    }
    RegisterModal()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)) {
        Column(Modifier.width(PlasmaSize.Dialog).background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Lg))
            .padding(PlasmaSpace.x6), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            fields.forEachIndexed { index, field ->
                if (fields.size > 1) Text(field.label, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
                val next = inputs.getOrNull(index + 1)
                val shape = RoundedCornerShape(PlasmaShape.Sm)
                var focused by remember { mutableStateOf(false) }
                BasicTextField(value = values[index], singleLine = true,
                    onValueChange = { text -> values = values.toMutableList().also { it[index] = text }; problem = null },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = PlasmaColors.TextPrimary),
                    cursorBrush = SolidColor(PlasmaColors.Plasma),
                    visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = field.keyboard ?: when { field.secret -> KeyboardType.Password; fields.size > 1 -> KeyboardType.Text; else -> KeyboardType.Uri },
                        imeAction = if (next == null) ImeAction.Done else ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { next?.requestFocus() }, onDone = { apply() }),
                    // A single-line field keeps D-pad Down for its cursor; leave it explicitly.
                    modifier = Modifier.fillMaxWidth().focusRequester(inputs[index])
                        .onFocusChanged { focused = it.isFocused }
                        .semantics { contentDescription = field.label }
                        .onPreviewKeyEvent {
                            if (it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown) {
                                if (next == null) keyboard?.hide()
                                (next ?: applyFocus).requestFocus()
                                true
                            } else false
                        }
                        .background(PlasmaColors.Surface2, shape)
                        .border(PlasmaSize.FocusWidth, when {
                            problem != null -> PlasmaColors.Danger
                            focused -> PlasmaColors.Focus
                            else -> PlasmaColors.Stroke
                        }, shape)
                        .padding(PlasmaSpace.x3))
            }
            problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Danger) }
            Row(Modifier.padding(top = PlasmaSpace.x2), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                OutlinedButton(::apply, Modifier.focusRequester(applyFocus)) { Text(copy(R.string.profile_onb_apply)) }
                GhostButton({ keyboard?.hide(); onDismiss() }) { Text(copy(R.string.profile_cancel)) }
            }
        }
        LaunchedEffect(Unit) { withFrameNanos { }; inputs.first().requestFocus() }
    }
}
