package app.plasmatv.tv.ui.sources

import app.plasmatv.tv.R
import app.plasmatv.tv.ui.components.appliedFooter
import app.plasmatv.tv.ui.profile.rememberProfileText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.*

@Composable
internal fun ReleaseFilterPanel(
    filter: ReleaseFilters,
    choices: Map<ReleaseFilterField, List<String>>,
    resultCount: Int?,
    onChange: (ReleaseFilters) -> Unit,
    onClose: () -> Unit,
) {
    val text = rememberProfileText()
    var nested by remember { mutableStateOf<ReleaseFilterField?>(null) }
    var returnTo by remember { mutableStateOf<ReleaseFilterField?>(null) }
    val rowFocus = remember { ReleaseFilterField.entries.associateWith { FocusRequester() } }
    val chosen = remember { FocusRequester() }
    val back = {
        val field = nested
        if (field == null) onClose() else {
            returnTo = field
            nested = null
        }
    }
    LaunchedEffect(nested, returnTo) {
        withFrameNanos { }
        if (nested != null) chosen.requestFocus()
        else returnTo?.let {
            rowFocus.getValue(it).requestFocus()
            returnTo = null
        }
    }
    OptionSheet(
        title = nested?.let { text(it.label) } ?: text(R.string.rel_filters_title),
        onDismiss = back,
        footer = appliedFooter(text(R.string.filter_applied_now), resultCount?.let { text(R.string.filter_found_count, it) }),
        headerAction = if (nested == null && filter.values.isNotEmpty()) ({
            GhostButton(onClick = { onChange(ReleaseFilters()) }) { Text(text(R.string.rel_reset)) }
        }) else null,
    ) {
        val field = nested
        when {
            field == null -> ReleaseFilterField.entries.forEach { option ->
                val selected = filter[option]
                val enabled = option.text || selected != null || !choices[option].isNullOrEmpty()
                SettingRow(text(option.label), selected?.let { option.display(it, text) } ?: if (enabled) text(R.string.rel_f_any) else text(R.string.rel_f_nodata),
                    { nested = option }, Modifier.focusRequester(rowFocus.getValue(option)), enabled = enabled)
            }
            field.text -> ReleaseFilterText(filter[field].orEmpty(), chosen) { value ->
                onChange(filter.with(field, value))
                back()
            }
            else -> {
                val selected = filter[field]
                val values = listOf<String?>(null) + (choices[field].orEmpty() + listOfNotNull(selected)).distinct()
                values.forEach { value ->
                    SettingRow(value?.let { field.display(it, text) } ?: text(R.string.rel_f_any), null, {
                        onChange(filter.with(field, value))
                        back()
                    }, modifier = if (value == selected) Modifier.focusRequester(chosen) else Modifier,
                        trailing = { if (value == selected) PlasmaIconImage(PlasmaIcon.Check) })
                }
            }
        }
    }
}

@Composable
private fun ReleaseFilterText(initial: String, focus: FocusRequester, onApply: (String) -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    val keyboard = LocalSoftwareKeyboardController.current
    val applyFocus = remember { FocusRequester() }
    val apply = { keyboard?.hide(); onApply(draft) }
    BasicTextField(
        value = draft,
        onValueChange = { draft = it.take(160) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = PlasmaColors.TextPrimary),
        cursorBrush = SolidColor(PlasmaColors.Plasma),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { apply() }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { key ->
            if (key.key == Key.DirectionDown && key.type == KeyEventType.KeyDown) {
                keyboard?.hide()
                applyFocus.requestFocus()
            } else false
        }.background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Sm)).padding(PlasmaSpace.x4),
        decorationBox = { editor ->
            Box {
                if (draft.isBlank()) Text(rememberProfileText()(R.string.rel_enter_text), color = PlasmaColors.TextTertiary)
                editor()
            }
        },
    )
    Button(onClick = apply, modifier = Modifier.focusRequester(applyFocus)) { Text(rememberProfileText()(R.string.rel_apply)) }
}
