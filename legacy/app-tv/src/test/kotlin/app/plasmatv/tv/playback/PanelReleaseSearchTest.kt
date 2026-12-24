package app.plasmatv.tv.playback

import app.plasmatv.tv.ui.TestStrings
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.BuiltinSearchServers
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SearchMode
import app.plasmatv.core.model.source.SearchRuntimeState
import app.plasmatv.core.model.source.SearchState
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.source.TorrentSearchProvider
import app.plasmatv.core.model.source.TorrentSearchQuery
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.core.torrentsearch.DefaultSearchCoordinator
import app.plasmatv.core.torrentsearch.SearchEndpoint
import app.plasmatv.core.torrentsearch.SearchRuntimeStore
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.sources.releasePresentation
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PanelReleaseSearchTest {
    @Test
    fun `failed refresh keeps the displayed releases`() = runTest {
        val source = release()
        val row = PanelRelease(source, releasePresentation(source, null, TestStrings.ru), current = true, containsEpisode = null)
        val retries = Channel<Unit>(Channel.CONFLATED)
        val files = TorrentSelectionState.Files(source, TorrentMetadata(checkNotNull(source.infoHash), null, emptyList()))
        val filter = MutableStateFlow(PanelReleaseFilter(files, null, false, null, AutoPickPreferences()))
        var result: Result<PanelReleases>? = null
        backgroundScope.launch {
            panelReleases(MutableStateFlow("auto"), retries.receiveAsFlow(), filter, { _, refresh ->
                if (refresh) error("Search server unavailable")
                listOf(source)
            }, { candidates, _ ->
                assertEquals(listOf(source), candidates)
                listOf(row)
            }).collect { result = it }
        }

        runCurrent()
        assertEquals(listOf(row), result!!.getOrThrow().items)
        retries.send(Unit)
        runCurrent()
        assertEquals(listOf(row), result!!.getOrThrow().items)
        assertTrue(result!!.getOrThrow().refreshFailed)
    }

    @Test
    fun `opening after expiry shows the previous releases even if the server fails`() = runTest {
        val source = release()
        val row = PanelRelease(source, releasePresentation(source, null, TestStrings.ru), current = true, containsEpisode = null)
        val selected = MutableStateFlow<String?>("auto")
        val retries = Channel<Unit>(Channel.CONFLATED)
        val files = TorrentSelectionState.Files(source, TorrentMetadata(checkNotNull(source.infoHash), null, emptyList()))
        val filter = MutableStateFlow(PanelReleaseFilter(files, null, false, null, AutoPickPreferences()))
        val failed = CompletableDeferred<Unit>()
        val requests = mutableListOf<String?>()
        val server = BuiltinSearchServers.all.first()
        val provider = object : TorrentSearchProvider {
            override val id = source.providerId
            override suspend fun search(query: TorrentSearchQuery): List<SourceCandidate> {
                if (testScheduler.currentTime == 0L) return listOf(source)
                failed.await()
                throw TorrentSearchException(TorrentSearchError.Unreachable)
            }
        }
        val coordinator = DefaultSearchCoordinator(
            endpoints = { listOf(SearchEndpoint(server, provider) { error("Unexpected probe") }) },
            runtime = object : SearchRuntimeStore {
                override suspend fun read() = SearchRuntimeState()
                override suspend fun update(transform: (SearchRuntimeState) -> SearchRuntimeState) {}
            },
            online = { true },
            elapsedTimeMs = { testScheduler.currentTime },
            requestScope = backgroundScope,
        )
        val query = TorrentSearchQuery("Test show")
        val mode = SearchMode.Pinned(server.id)
        val prior = (coordinator.search(query, mode).last() as SearchState.Results).items
        var result: Result<PanelReleases>? = null

        advanceTimeBy(60_000)
        backgroundScope.launch {
            panelReleases(selected, retries.receiveAsFlow(), filter, { id, refresh ->
                assertEquals(false, refresh)
                requests += id
                when (val answer = coordinator.search(query, mode, refresh).last()) {
                    is SearchState.Results -> answer.items
                    is SearchState.PinnedFailed -> throw TorrentSearchException(TorrentSearchError.Unreachable)
                    else -> error("Unexpected search state: $answer")
                }
            }, { candidates, _ ->
                assertEquals(listOf(source), candidates)
                listOf(row)
            }, previous = { id -> prior.takeIf { id == "auto" } }).collect { result = it }
        }

        runCurrent()
        assertEquals(listOf("auto"), requests)
        assertEquals(PanelReleases(listOf(row), emptyAnswer = false), result!!.getOrThrow())
        failed.complete(Unit)
        runCurrent()
        assertEquals(PanelReleases(listOf(row), emptyAnswer = false, refreshFailed = true), result!!.getOrThrow())

        selected.value = "mirror"
        runCurrent()
        assertEquals(listOf("auto", "mirror"), requests)
        assertTrue(result!!.isFailure)
    }

    @Test
    fun `details and episode filter only rerank while retry refreshes once`() = runTest {
        val media = MediaId.tmdb(MediaType.SERIES, 1)
        val source = release()
        val hash = checkNotNull(source.infoHash)
        val files = TorrentSelectionState.Files(source, TorrentMetadata(hash, null, emptyList()))
        val details = MediaDetails(
            MediaSummary(media, "Test show", null, null, null, emptyList(), null, Artwork(null, null)),
            null, null, null, null, emptyList(), emptyList(),
        )
        val selected = MutableStateFlow<String?>("auto")
        val retries = Channel<Unit>(Channel.CONFLATED)
        val filter = MutableStateFlow(PanelReleaseFilter(files, null, false, null, AutoPickPreferences()))
        val requests = mutableListOf<Pair<String?, Boolean>>()
        val ranked = mutableListOf<PanelReleaseFilter>()
        var result: Result<PanelReleases>? = null
        backgroundScope.launch {
            panelReleases(selected, retries.receiveAsFlow(), filter, { server, refresh ->
                requests += server to refresh
                emptyList()
            }, { _, inputs ->
                ranked += inputs
                emptyList()
            }, previous = { error("Previous results unavailable") }).collect { result = it }
        }

        runCurrent()
        assertTrue(result!!.getOrThrow().emptyAnswer)
        filter.value = filter.value.copy(details = details)
        runCurrent()
        val episode = EpisodeRef(media, 1, 2)
        filter.value = filter.value.copy(episode = episode, filterEpisode = true)
        runCurrent()
        assertEquals(listOf("auto" to false), requests)
        assertEquals(3, ranked.size)
        assertSame(details, ranked[1].details)
        assertEquals(episode, ranked[2].episode)
        assertTrue(ranked[2].filterEpisode)

        retries.send(Unit)
        runCurrent()
        filter.value = filter.value.copy(episode = EpisodeRef(media, 2, 1))
        runCurrent()
        selected.value = "mirror"
        runCurrent()
        assertEquals(listOf("auto" to false, "auto" to true, "mirror" to false), requests)
    }

    @Test
    fun `a cancellation raised by ranking is not shown as a search failure`() = runTest {
        val source = release()
        val retries = Channel<Unit>(Channel.CONFLATED)
        val files = TorrentSelectionState.Files(source, TorrentMetadata(checkNotNull(source.infoHash), null, emptyList()))
        val filter = MutableStateFlow(PanelReleaseFilter(files, null, false, null, AutoPickPreferences()))
        val seen = mutableListOf<Result<PanelReleases>?>()
        backgroundScope.launch {
            panelReleases(MutableStateFlow("auto"), retries.receiveAsFlow(), filter, { _, _ -> listOf(source) },
                { _, _ -> throw kotlinx.coroutines.CancellationException("superseded") }).collect { seen += it }
        }
        runCurrent()
        assertTrue("only the loading state: $seen", seen.all { it == null })
    }

    @Test
    fun `a cancellation raised by the previous lookup stops the search instead of continuing`() = runTest {
        val source = release()
        val retries = Channel<Unit>(Channel.CONFLATED)
        val files = TorrentSelectionState.Files(source, TorrentMetadata(checkNotNull(source.infoHash), null, emptyList()))
        val filter = MutableStateFlow(PanelReleaseFilter(files, null, false, null, AutoPickPreferences()))
        var loads = 0
        backgroundScope.launch {
            panelReleases(MutableStateFlow("auto"), retries.receiveAsFlow(), filter, { _, _ -> loads++; listOf(source) },
                { _, _ -> emptyList() },
                previous = { throw kotlinx.coroutines.CancellationException("superseded") }).collect {}
        }
        runCurrent()
        assertEquals(0, loads)
    }

    private fun release(): SourceCandidate {
        val hash = checkNotNull(InfoHash.parse("0000000000000000000000000000000000000001"))
        return SourceCandidate(ProviderId("fixture"), "release", "Test show", emptyList(),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, null, null, null,
            Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null)
    }
}
