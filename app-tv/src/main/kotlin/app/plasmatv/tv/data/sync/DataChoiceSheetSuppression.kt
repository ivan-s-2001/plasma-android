package app.plasmatv.tv.data.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * REV-SYNC P1-2в (owner decision 2026-12-10, 8b): the root dataset-switch modal does not duplicate the
 * question the settings data sheet already asks, so it is suppressed while that sheet is open. The
 * suppression MUST end together with the sheet — including when the whole screen is destroyed while the
 * sheet is open. A raw [MutableStateFlow] written only from a `LaunchedEffect(sheet)` leaks `true` when
 * the composable is disposed mid-sheet (the effect never re-runs to write `false`). Splitting the flag
 * into [report] (sheet shown) and [dispose] (screen gone) closes the gap; the Compose wiring calls
 * [report] on sheet change and [dispose] from a `DisposableEffect`. Pure logic — unit-tested here.
 */
internal class DataChoiceSheetSuppression {
    private val mutableOpen = MutableStateFlow(false)
    /** True while the settings data sheet is open and asks the question. */
    val open = mutableOpen.asStateFlow()

    /** The sheet is shown and asks the question ([sheetIsData]); suppress the modal only then. */
    fun report(sheetIsData: Boolean) { mutableOpen.value = sheetIsData }

    /** The screen holding the sheet is gone: suppression ends even if the sheet was still open. */
    fun dispose() { mutableOpen.value = false }
}