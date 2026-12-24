package app.plasmatv.tv.ui.sources

import app.plasmatv.tv.ui.TestStrings
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.tv.playback.TorrentSessionHolder
import app.plasmatv.tv.ui.AutoRun
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.navigation.*
import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/** The launch table of «Назад» (docs/25-navigation.md) over the real selection and navigator. */
@OptIn(ExperimentalCoroutinesApi::class)
class SourcesBackTest {
    private val id = MediaId.tmdb(MediaType.SERIES, 1399)
    private val card = Details(id)
    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private val source = SourceCandidate(
        ProviderId("test"), hash.hex, "Sintel", listOf("Blender"),
        TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, null, null, null,
        Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null,
    )
    private val video = TorrentFile(TorrentFileId(1), "S01E01.mkv", 1000)
    private val running = AutoRun.Running(listOf(source), 0)

    private inner class Session : TorrentSession {
        override val infoHash = hash
        val metadata = CompletableDeferred(TorrentMetadata(hash, "Test", listOf(video, TorrentFile(TorrentFileId(2), "S01E02.mkv", 1000))))
        var pendingMetadata: CompletableDeferred<TorrentMetadata>? = null
        var closed = 0
        override suspend fun awaitMetadata(timeout: Duration) = (pendingMetadata ?: metadata).await()
        override suspend fun prepare(fileId: TorrentFileId) = StreamHandle("http://example.test/stream", 1000, null)
        override suspend fun stats() = TorrentStats(TorrentState.WORKING, null, null, null, null, null)
        override suspend fun close() { closed++ }
    }

    /** One releases screen on a back stack, doing exactly what SourcesScreen forwards to [perform]. */
    private inner class Screen(scope: TestScope, val stack: MutableList<Route>) {
        val nav = Navigator(stack)
        val session = Session()
        val selection = TorrentSelection(scope, TorrentSessionHolder(scope.backgroundScope), StandardTestDispatcher(scope.testScheduler)) {
            object : TorrentEngine {
                override suspend fun probe() = "MatriX.test"
                override suspend fun open(locator: TorrentLocator): TorrentSession = session
            }
        }
        var releaseListShown = 0
        var closed = 0
        var files: TorrentSelectionState.Files? = null
        val state get() = selection.state.value

        /** «Смотреть» without a confident file, or a hand-picked release: the file list. */
        fun openFiles() = selection.select(source, chooseFile = { null })
        fun play() = selection.select(source, video.id)

        fun perform(back: SourcesBack, auto: AutoRun? = null) = back.perform(selection, files,
            showAllSources = if (auto == null) null else ({ releaseListShown++; selection.clear() }),
            closeScreen = { closed++; nav.back() }, leavePlayer = nav::returnFromPlayer)

        fun back(launch: PlayerLaunch, auto: AutoRun? = null) = perform(sourcesBack(state, auto, false, launch), auto)
    }

    private fun TestScope.screen(vararg stack: Route) = Screen(this, stack.toMutableList())

    private fun Screen.assertLeftTo(top: Route) {
        assertEquals(top, nav.top)
        assertEquals(TorrentSelectionState.Idle, state)
        assertEquals(1, session.closed)
    }

    @Test fun `card watch returns to the card`() = runTest {
        val route = Sources.watch(card, EpisodeRef(id, 1, 1))
        val screen = screen(Home, card, route)
        screen.play(); runCurrent()
        assertTrue(screen.state is TorrentSelectionState.Ready)
        screen.back(PlayerLaunch(route.playerOrigin), running); runCurrent()
        screen.assertLeftTo(card)
    }

    @Test fun `card continue returns to the card`() = runTest {
        val route = Sources.resume(id, card)
        val screen = screen(Home, card, route)
        screen.play(); runCurrent()
        screen.back(PlayerLaunch(route.playerOrigin)); runCurrent()
        screen.assertLeftTo(card)
    }

    @Test fun `continue watching row and its next episode return home`() = runTest {
        for (route in listOf(Sources.resume(id, Home), Sources.upNext(EpisodeRef(id, 1, 2)))) {
            val screen = screen(Home, route)
            screen.play(); runCurrent()
            screen.back(PlayerLaunch(route.playerOrigin), running.takeIf { route.auto }); runCurrent()
            screen.assertLeftTo(Home)
        }
    }

    @Test fun `hand picked release returns to the releases`() = runTest {
        val route = Sources.watch(card, null, auto = false)
        val screen = screen(Home, card, route)
        screen.play(); runCurrent()
        screen.back(PlayerLaunch(route.playerOrigin, pickedRelease = true)); runCurrent()
        screen.assertLeftTo(route)
    }

    @Test fun `file list returns to itself and then to the releases`() = runTest {
        val route = Sources(id)
        val screen = screen(Home, card, route)
        screen.openFiles(); runCurrent()
        val files = screen.state as TorrentSelectionState.Files
        screen.files = files
        screen.selection.prepare(video.id); runCurrent()
        screen.back(PlayerLaunch(route.playerOrigin, fromFiles = true, pickedRelease = true)); runCurrent()
        assertEquals(route, screen.nav.top)
        assertEquals(files, screen.state)
        assertEquals(1, screen.session.closed)
        screen.back(PlayerLaunch(route.playerOrigin, pickedRelease = true)); runCurrent()
        assertEquals(route, screen.nav.top)
        assertEquals(TorrentSelectionState.Idle, screen.state)
    }

    @Test fun `watch next link leaves the app after the card`() = runTest {
        val stack = mutableListOf<Route>()
        Navigator(stack).openFromLink(card, cold = true)
        val linked = stack.last() as Details
        val route = Sources.resume(id, linked)
        stack.add(route)
        val screen = Screen(this, stack)
        screen.play(); runCurrent()
        screen.back(PlayerLaunch(route.playerOrigin)); runCurrent()
        screen.assertLeftTo(linked)
        assertTrue(screen.nav.exitsApp)
    }

    @Test fun `switches inside the player keep the launch screen`() {
        val route = Sources.upNext(EpisodeRef(id, 1, 2))
        val ready = TorrentSelectionState.Ready(
            TorrentSelectionState.Files(source, TorrentMetadata(hash, "Other", listOf(video))), video,
            StreamHandle("http://example.test/stream", 1000, null))
        assertEquals(SourcesBack.LeavePlayer(PlayerOrigin.Screen(Home)),
            sourcesBack(ready, running.copy(index = 0), false, PlayerLaunch(route.playerOrigin)))
    }

    @Test fun `back from the auto picked file list returns to the card, never an empty screen`() = runTest {
        val route = Sources.watch(card, EpisodeRef(id, 1, 1))
        val screen = screen(Home, card, route)
        screen.openFiles(); runCurrent()
        assertTrue(screen.state is TorrentSelectionState.Files)
        screen.back(PlayerLaunch(route.playerOrigin), running); runCurrent()
        screen.assertLeftTo(card)
        assertEquals(0, screen.releaseListShown)
    }

    @Test fun `back from files after an auto picked file still reaches the card`() = runTest {
        val route = Sources.watch(card, EpisodeRef(id, 1, 1))
        val screen = screen(Home, card, route)
        screen.openFiles(); runCurrent()
        screen.files = screen.state as TorrentSelectionState.Files
        screen.selection.prepare(video.id); runCurrent()
        screen.back(PlayerLaunch(route.playerOrigin, fromFiles = true), running); runCurrent()
        assertEquals(screen.files, screen.state)
        screen.back(PlayerLaunch(route.playerOrigin), running); runCurrent()
        screen.assertLeftTo(card)
    }

    @Test fun `recreated activity returns the auto played stream to its launch screen`() = runTest {
        val route = Sources.watch(card, EpisodeRef(id, 1, 1))
        val screen = screen(Home, card, route)
        screen.play(); runCurrent()
        screen.selection.exitPlayback() // The disposed player closes its session.
        runCurrent()
        assertEquals(TorrentSelectionState.Idle, screen.state)
        screen.perform(lostStream(false, PlayerLaunch(route.playerOrigin)), running); runCurrent()
        screen.assertLeftTo(card)
    }

    @Test fun `recreated activity shows the releases when the stream came from files`() = runTest {
        val route = Sources.watch(card, EpisodeRef(id, 1, 1))
        val screen = screen(Home, card, route)
        val back = lostStream(false, PlayerLaunch(route.playerOrigin, fromFiles = true))
        assertEquals(SourcesBack.ReleaseList, back)
        screen.perform(back, running)
        assertEquals(1, screen.releaseListShown)
        assertEquals(route, screen.nav.top)
    }

    @Test fun `external player keeps closing the screen when its release is gone`() {
        assertEquals(SourcesBack.CloseScreen, lostStream(true, PlayerLaunch(PlayerOrigin.Screen(card))))
    }

    @Test fun `to releases during preparation shows the list and keeps the screen`() = runTest {
        val route = Sources.resume(id, Home)
        val screen = screen(Home, route)
        screen.session.pendingMetadata = CompletableDeferred()
        screen.play(); runCurrent()
        assertTrue(screen.state is TorrentSelectionState.Opening)
        screen.perform(SourcesBack.ReleaseList); runCurrent()
        screen.assertLeftTo(route)
        assertEquals(0, screen.closed)
    }

    @Test fun `to releases in the auto flow shows all sources`() = runTest {
        val route = Sources.watch(card, null)
        val screen = screen(Home, card, route)
        screen.session.pendingMetadata = CompletableDeferred()
        screen.play(); runCurrent()
        screen.perform(SourcesBack.ReleaseList, running); runCurrent()
        assertEquals(1, screen.releaseListShown)
        screen.assertLeftTo(route)
    }

    @Test fun `back during preparation cancels and returns to the launch screen`() = runTest {
        val route = Sources.resume(id, Home)
        val screen = screen(Home, route)
        screen.session.pendingMetadata = CompletableDeferred()
        screen.play(); runCurrent()
        screen.back(PlayerLaunch(route.playerOrigin)); runCurrent()
        screen.assertLeftTo(Home)
    }

    @Test fun `hint names the place back really leads to`() {
        val opening = TorrentSelectionState.Opening(source)
        val files = TorrentSelectionState.Files(source, TorrentMetadata(hash, "Test",
            listOf(video, TorrentFile(TorrentFileId(2), "S01E02.mkv", 1000))))
        val preparing = TorrentSelectionState.Preparing(files, video, skippedFileList = true)
        fun hint(origin: PlayerOrigin, selection: TorrentSelectionState = opening, auto: AutoRun? = null, external: Boolean = false) =
            cancelHint(selection, auto, external, PlayerLaunch(origin), TestStrings.ru).removePrefix("Назад — отменить и ")

        assertEquals("вернуться на главную", hint(PlayerOrigin.Screen(Home)))
        assertEquals("вернуться к карточке", hint(PlayerOrigin.Screen(card)))
        assertEquals("вернуться в каталог", hint(PlayerOrigin.Screen(Catalog)))
        assertEquals("вернуться к поиску", hint(PlayerOrigin.Screen(Search)))
        assertEquals("вернуться в избранное", hint(PlayerOrigin.Screen(Favorites)))
        assertEquals("вернуться в историю", hint(PlayerOrigin.Screen(History)))
        assertEquals("вернуться к раздачам", hint(PlayerOrigin.Releases))
        assertEquals("вернуться к файлам", hint(PlayerOrigin.Files))
        // Another app: Back steps inside the screen, whatever screen the launch came from.
        assertEquals("вернуться к раздачам", hint(PlayerOrigin.Screen(History), external = true))
        assertEquals("вернуться к файлам", hint(PlayerOrigin.Screen(History), preparing, external = true))
        assertEquals("вернуться к карточке", hint(PlayerOrigin.Screen(card), auto = running, external = true))
        // «Подбираем раздачу…»: Back closes the screen.
        assertEquals("вернуться на главную", hint(PlayerOrigin.Screen(Home), TorrentSelectionState.Idle, AutoRun.Waiting))
    }

    @Test fun `leaving to a screen origin suppresses the releases list while releases and files keep it`() {
        assertTrue(PlayerOrigin.Screen(card).leavesSourcesScreen())
        assertTrue(PlayerOrigin.Screen(Home).leavesSourcesScreen())
        assertFalse(PlayerOrigin.Releases.leavesSourcesScreen())
        assertFalse(PlayerOrigin.Files.leavesSourcesScreen())
    }
}
