package app.plasmatv.tv.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.tv.material3.*
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.BufferField
import app.plasmatv.tv.data.BufferLimit
import app.plasmatv.tv.data.BufferStep
import app.plasmatv.tv.data.PlayerBuffer
import app.plasmatv.tv.ui.profile.rememberProfileText
import kotlinx.coroutines.launch

/**
 * «Воспроизведение → Буфер» (18-design-system.md 8.5, settings-player.html). On a value row left and right
 * change the value; Back returns to the section list. A refused step explains itself on the row.
 * [update] applies a change to the stored value.
 */
@Composable
internal fun BufferSection(buffer: PlayerBuffer, externalPlayer: Boolean, update: ((PlayerBuffer) -> PlayerBuffer) -> Unit,
                           maxTargetMb: Int = remember { PlayerBuffer.maxTargetMb() }) {
    val text = rememberProfileText()
    // Rows of the group stand closer than the blocks of the section (settings-player.html).
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        SettingGroupLabel(text(R.string.buffer_group))
        SwitchRow(text(R.string.buffer_custom), text(if (buffer.custom) R.string.buffer_custom_on else R.string.buffer_custom_off),
            buffer.custom, { on -> update { it.copy(custom = on) } }, icon = PlasmaIcon.History)
        if (externalPlayer) Footnote(text(R.string.buffer_external_player))
        if (buffer.custom) {
            BufferField.entries.forEach { field ->
                val (title, icon) = when (field) {
                    BufferField.MIN -> R.string.buffer_min to PlasmaIcon.Download
                    BufferField.MAX -> R.string.buffer_max to PlasmaIcon.Cache
                    BufferField.START -> R.string.buffer_start to PlasmaIcon.Start
                    BufferField.REBUFFER -> R.string.buffer_rebuffer to PlasmaIcon.Forward
                    BufferField.BACK -> R.string.buffer_back to PlasmaIcon.History
                    BufferField.TARGET -> R.string.buffer_target to PlasmaIcon.Server
                }
                val detail = when (field) {
                    BufferField.MIN -> text(R.string.buffer_min_detail, PlayerBuffer().minSec)
                    BufferField.MAX -> text(R.string.buffer_max_detail, PlayerBuffer().maxSec)
                    BufferField.START -> text(R.string.buffer_start_detail, PlayerBuffer().startSec)
                    BufferField.REBUFFER -> text(R.string.buffer_rebuffer_detail, PlayerBuffer().rebufferSec)
                    BufferField.BACK -> text(R.string.buffer_back_detail, PlayerBuffer().backSec)
                    BufferField.TARGET -> text(R.string.buffer_target_detail)
                }
                val value = when {
                    field != BufferField.TARGET -> text(R.string.buffer_seconds, buffer[field])
                    buffer.targetMb == 0 -> text(R.string.buffer_auto)
                    else -> text(R.string.buffer_megabytes, buffer.targetMb.coerceAtMost(maxTargetMb))
                }
                // The explanation goes away with the next change anywhere in the group or when the row is left.
                var refused by remember(buffer) { mutableStateOf<BufferLimit?>(null) }
                val problem = refused?.let { limit -> when (limit) {
                    BufferLimit.MIN_ABOVE_MAX -> text(R.string.buffer_limit_min_above_max, buffer.maxSec)
                    BufferLimit.MIN_BELOW_START -> text(R.string.buffer_limit_min_below_start, buffer.startSec)
                    BufferLimit.MIN_BELOW_REBUFFER -> text(R.string.buffer_limit_min_below_rebuffer, buffer.rebufferSec)
                    BufferLimit.MAX_BELOW_MIN -> text(R.string.buffer_limit_max_below_min, buffer.minSec)
                    BufferLimit.START_ABOVE_MIN, BufferLimit.REBUFFER_ABOVE_MIN -> text(R.string.buffer_limit_above_min, buffer.minSec)
                } }
                fun press(direction: Int) {
                    when (val step = buffer.step(field, direction, maxTargetMb)) {
                        is BufferStep.Refused -> refused = step.limit
                        // Applied to the stored value: a quick second press does not repeat the first one.
                        is BufferStep.Changed -> update { (it.step(field, direction, maxTargetMb) as? BufferStep.Changed)?.buffer ?: it }
                        BufferStep.AtBorder -> Unit
                    }
                }
                val row: @Composable () -> Unit = { SettingRow(text(title), problem ?: detail, {},
                    Modifier.onFocusChanged { if (!it.hasFocus) refused = null }.onPreviewKeyEvent { event ->
                        val direction = when (event.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
                        if (direction == 0) false else {
                            if (event.type == KeyEventType.KeyDown) press(direction)
                            true
                        }
                    }, icon = if (problem != null) PlasmaIcon.Info else icon) {
                    Text(value, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                } }
                if (field != BufferField.entries.last()) row() else LastBufferRow(text(R.string.buffer_footnote), row)
            }
        }
    }
}

/** The last row brings the explanation below it on screen too: focus relocation alone stops at the row. */
@Composable
private fun LastBufferRow(footnote: String, row: @Composable () -> Unit) {
    val whole = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    Column(Modifier.bringIntoViewRequester(whole)
        .onFocusChanged { if (it.hasFocus) scope.launch { withFrameNanos { }; whole.bringIntoView() } },
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        row()
        Footnote(footnote)
    }
}
