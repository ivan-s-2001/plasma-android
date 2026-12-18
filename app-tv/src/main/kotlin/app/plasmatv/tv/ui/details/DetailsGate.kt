package app.plasmatv.tv.ui.details

import app.plasmatv.tv.ui.LoadState

/**
 * The card is drawn only once the history of the title is read too (A59-P1-FIX 8): «Осталось …» with its bar sits above
 * the description, so a card drawn before the read would push the text down when the position arrives. The read is local
 * and short; until it ends the card shows its skeleton. A failure of the details is shown at once.
 */
fun <T> detailsShown(details: LoadState<T>, historyReady: Boolean): LoadState<T> =
    if (details is LoadState.Content && !historyReady) LoadState.Loading else details
