package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/** D-pad focus leaves the input read-only until OK. Both supported IME actions submit the query. */
@Composable
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    keyboardActionLabel: String? = null,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(PlasmaShape.Md)
    val textStyle = MaterialTheme.typography.titleMedium
    LaunchedEffect(editing) {
        if (editing) keyboard?.show()
    }
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth().height(PlasmaSize.SearchField)
            .onFocusChanged {
                if (focused && !it.isFocused && editing) {
                    keyboard?.hide()
                    onEditingChange(false)
                }
                focused = it.isFocused
            }
            .onPreviewKeyEvent { event ->
                when {
                    event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter -> {
                        if (event.type == KeyEventType.KeyUp) {
                            if (editing) onSubmit() else onEditingChange(true)
                        }
                        true
                    }
                    editing -> false
                    else -> {
                        val direction = when (event.key) {
                            Key.DirectionLeft -> FocusDirection.Left
                            Key.DirectionRight -> FocusDirection.Right
                            Key.DirectionUp -> FocusDirection.Up
                            Key.DirectionDown -> FocusDirection.Down
                            else -> return@onPreviewKeyEvent false
                        }
                        if (event.type == KeyEventType.KeyDown) focusManager.moveFocus(direction)
                        true
                    }
                }
            }
            .semantics {
                contentDescription = placeholder
                if (!editing) onClick(keyboardActionLabel) {
                    onEditingChange(true)
                    true
                }
            },
        readOnly = !editing,
        singleLine = true,
        textStyle = textStyle.copy(color = PlasmaColors.TextPrimary),
        cursorBrush = SolidColor(PlasmaColors.Plasma),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSubmit() }, onDone = { onSubmit() }),
        decorationBox = { input ->
            Row(
                Modifier.fillMaxSize().background(PlasmaColors.Surface2, shape)
                    .then(if (editing || focused) Modifier.border(PlasmaSize.FocusWidth, PlasmaColors.Focus, shape) else Modifier)
                    .padding(horizontal = PlasmaSpace.x4),
                horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlasmaIconImage(PlasmaIcon.Find, tint = PlasmaColors.TextSecondary)
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text(placeholder, color = PlasmaColors.TextTertiary, style = textStyle,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    input()
                }
            }
        },
    )
}
