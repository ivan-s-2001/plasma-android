package app.plasmatv.tv.ui

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.SourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Щель 4 исследования (DETAILS-REACTIVE-LAST): обмен, пришедший на открытой карточке, обновляет
 * «Продолжить» сам — реактивный поток вместо однократного чтения при входе на экран (RESUMED-коллектор
 * убран из [app.plasmatv.tv.ui.details.DetailsScreen]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailsReactiveLastTest {
    private fun movie(n: Long) = MediaId.tmdb(MediaType.MOVIE, n)
    private fun entry(media: MediaId, at: Long) =
        ContinueEntry(media, null, SourceKey("s"), "f", 1000, 5000, at, null)
    private fun details(media: MediaId) = MediaDetails(
        MediaSummary(media, "t", null, null, null, emptyList(), null, Artwork(null, null)),
        null, null, null, null, emptyList(), emptyList(),
    )

    @Test fun `a viewing landing while the card is open updates «Продолжить» without a screen restart`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val lastViewing = MutableStateFlow<ContinueEntry?>(null)
            val vm = DetailsViewModel(
                id = movie(1),
                history = null,
                lastViewingFlow = lastViewing,
                autoPick = flowOf(false),
                loadDetails = { details(movie(1)) },
                loadEpisodes = { emptyList() },
            )
            runCurrent()
            assertNull(vm.lastViewing.value)
            // Обмен принёс просмотр на открытой карточке.
            lastViewing.value = entry(movie(1), 2000)
            runCurrent()
            assertEquals(entry(movie(1), 2000), vm.lastViewing.value)
            // Второй просмотр с другого устройства — карточка обновляется снова, без перезахода.
            lastViewing.value = entry(movie(1), 3000)
            runCurrent()
            assertEquals(entry(movie(1), 3000), vm.lastViewing.value)
            assertEquals(true, vm.historyReady.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}