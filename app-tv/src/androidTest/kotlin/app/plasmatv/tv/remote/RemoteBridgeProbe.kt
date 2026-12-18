package app.plasmatv.tv.remote

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import app.plasmatv.remote.protocol.*
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.history.*
import app.plasmatv.tv.data.profile.*
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.playback.*
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.AutoRun
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.ownServer
import app.plasmatv.tv.data.prepend
import app.plasmatv.tv.data.removeOwn
import app.plasmatv.tv.ui.navigation.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Real Room, TV shell and Media3; generated media and loopback services only. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RemoteBridgeProbe : Instrumentation() {
    private val client = ClientInfo("probe", "Probe")
    private val passed = mutableListOf<String>()
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)!!
            startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val container = (targetContext.applicationContext as PlasmaApp).container
            runBlocking { withTimeout(180_000) {
                container.profileSetup.await()
                container.finishOnboarding()
                val first = container.profiles.profiles.first().firstOrNull()
                    ?: container.profiles.create("Стенд", ProfileColor.sky).let { id ->
                        container.profiles.profiles.first { list -> list.any { it.id == id } }.first { it.id == id }
                    }
                check(container.activateProfile(first.id) == PinResult.Accepted)
                val probeProfile = container.profiles.create("Проба", ProfileColor.sky)
                check(container.activateProfile(probeProfile) == PinResult.Accepted)
                try {
                    profileRace()
                    backendProfiles(container)
                    releases(container)
                    checkedBeforeTakeover(container)
                    player(container)
                    launch(container)
                    replacement(container)
                    audioOnly(container)
                } finally {
                    container.activateProfile(first.id)
                    container.profiles.delete(probeProfile, "")
                }
            } }
            result.putString("stream", "RemoteBridgeProbe OK\n" + passed.joinToString("\n"))
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", passed.joinToString("\n") + "\nFAILED: " + e.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun profileRace() = coroutineScope {
        val name = "remote-race-probe.db"
        targetContext.deleteDatabase(name)
        val db = HistoryDatabase.open(targetContext, name)
        try {
            val current = CurrentProfile()
            val repository = ProfileRepository(db, current)
            repository.initialize()
            val first = repository.create("Первый", ProfileColor.sky)
            repository.activate(first)
            val second = repository.create("Второй", ProfileColor.mint)
            val history = WatchHistory(db, Dispatchers.IO, current = current)
            val revision = repository.remoteState().revision
            val restarted = ProfileRepository(db, current)
            check(restarted.remoteState().revision != revision)
            try { restarted.withRemoteProfile(revision) { error("Old process revision accepted") }; error("Missing process guard") }
            catch (_: ProfileRepository.RevisionChanged) { }
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val writer = async(Dispatchers.Default) {
                repository.withRemoteProfile(revision) {
                    entered.complete(Unit); release.await()
                    history.setWatched("tmdb:movie:1", true)
                }
            }
            entered.await()
            val switch = async(Dispatchers.Default) { repository.activate(second) }
            delay(100)
            check(!switch.isCompleted) { "Switch passed an active remote write" }
            release.complete(Unit); writer.await(); check(switch.await() == PinResult.Accepted)
            check(history.forProfile(first).observeAll().first().second.any { it.entityKey == "tmdb:movie:1" && it.watched })
            check(history.forProfile(second).observeAll().first().second.isEmpty())
            try { repository.withRemoteProfile(revision) { error("Stale write ran") }; error("Missing stale error") }
            catch (_: ProfileRepository.RevisionChanged) { }
            passed += "Room: switch waits for write; old revision cannot write to new profile"
        } finally { db.close(); targetContext.deleteDatabase(name) }
    }

    private suspend fun execute(backend: RemoteBackend, type: String, args: CommandArgs, confirmed: Boolean? = null): CommandOutcome {
        val result = backend.execute(Command(UUID.randomUUID().toString(), type, args, confirmed, backend.snapshot().profile.revision), client)
        val wire = ProtocolCodec.encodeOutcome(type, result)
        check(ProtocolCodec.decodeOutcome(type, wire) == result)
        check(!wire.toString().contains("private.invalid"))
        check(!Regex("\\\"(pin|newPin|salt|apikey)\\\"\\s*:").containsMatchIn(wire.toString()))
        return result
    }

    private suspend fun backendProfiles(container: AppContainer) {
        check(RemoteFeatures().profileSwitching)
        val backend = RemoteBackendImpl(container, RemoteFeatures(profileSwitching = false))
        check(execute(backend, "profiles.switch", ProfilesSwitchArgs(container.currentProfile.id.value!!.value)) is CommandOutcome.Failure)
        check((execute(backend, "profiles.clearPin", ProfilesClearPinArgs(container.currentProfile.id.value!!.value), true) as CommandOutcome.Failure).error.code == ErrorCode.UNSUPPORTED)
        val beforeIds = backend.snapshot().profile.profiles.map { it.id }.toSet()
        val created = execute(backend, "profiles.create", ProfilesCreateArgs("Проба", "sky"), true) as CommandOutcome.Result
        val id = (created.result as ProfilesCreateResult).profile.profiles.single { it.id !in beforeIds }.id
        check(execute(backend, "profiles.update", ProfilesUpdateArgs(id, "Проба 2", "mint"), true) is CommandOutcome.Result)
        check(execute(backend, "profiles.delete", ProfilesDeleteArgs(id), true) is CommandOutcome.Result)
        val stale = backend.execute(Command(UUID.randomUUID().toString(), "history.markWatched",
            HistoryMarkWatchedArgs("tmdb:movie:1", watched = true), expectedProfileRevision = -1), client) as CommandOutcome.Failure
        check(stale.error.code == ErrorCode.PROFILE_CHANGED)
        val marked = execute(backend, "history.markWatched", HistoryMarkWatchedArgs("tmdb:movie:1", watched = true))
        check(marked is CommandOutcome.Result) { "markWatched: $marked" }
        check(execute(backend, "history.remove", HistoryRemoveArgs("tmdb:movie:1")) is CommandOutcome.Failure)
        check(execute(backend, "library.history", LibraryHistoryArgs()) is CommandOutcome.Result)
        check(execute(backend, "library.favorites", LibraryFavoritesArgs()) is CommandOutcome.Result)
        check(execute(backend, "library.continue", LibraryContinueArgs()) is CommandOutcome.Result)
        val original = container.currentProfile.id.value!!
        val pin = (1000..9999).random().toString()
        val pinned = container.profiles.create("ПИН проба", ProfileColor.rose, pin)
        val enabled = container.remoteBackend
        check((execute(enabled, "profiles.switch", ProfilesSwitchArgs(pinned.value, "")) as CommandOutcome.Failure).error.code == ErrorCode.PIN_INCORRECT)
        check(container.currentProfile.id.value == original)
        check(execute(enabled, "profiles.switch", ProfilesSwitchArgs(pinned.value, pin)) is CommandOutcome.Result)
        val guarded = container.profiles.create("Блокировка", ProfileColor.sky, pin)
        repeat(4) { execute(enabled, "profiles.switch", ProfilesSwitchArgs(guarded.value, "")) }
        val locked = (execute(enabled, "profiles.switch", ProfilesSwitchArgs(guarded.value, "")) as CommandOutcome.Failure).error
        check(locked.code == ErrorCode.PIN_LOCKED && locked.retryAfterMs!! in 1..30_000)
        delay(1100)
        val later = (execute(enabled, "profiles.switch", ProfilesSwitchArgs(guarded.value, pin)) as CommandOutcome.Failure).error
        check(later.code == ErrorCode.PIN_LOCKED && later.retryAfterMs!! < locked.retryAfterMs!!)
        check(container.currentProfile.id.value == pinned)
        check(execute(enabled, "profiles.clearPin", ProfilesClearPinArgs(pinned.value), true) is CommandOutcome.Result)
        check(container.profiles.verify(pinned, "") == PinResult.Accepted)
        container.activateProfile(original)
        check(container.profiles.clearPin(guarded) == PinResult.Accepted)
        check(container.profiles.delete(guarded, "") == PinResult.Accepted)
        check(execute(enabled, "profiles.delete", ProfilesDeleteArgs(pinned.value), true) is CommandOutcome.Result)
        passed += "Backend: profile CRUD, Q5 off, stale revision, library and confirmation guards"
        passed += "Q5 production default enabled: incorrect PIN keeps profile, valid switch, confirmed clearPin; rollback flag off tested"
    }

    private suspend fun player(container: AppContainer) = coroutineScope {
        val file = targetContext.cacheDir.resolve("remote-probe.mkv")
        context.assets.open("bridge-video.mkv").use { input -> file.outputStream().use { input.copyTo(it) } }
        val hash = InfoHash.parse("a".repeat(40))!!
        val source = SourceCandidate(ProviderId("probe"), "probe", "Проба", emptyList(), TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash),
            null, null, null, null, Instant.now(), null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null)
        val torrentFile = TorrentFile(TorrentFileId(7), "probe.mkv", file.length())
        val ready = TorrentSelectionState.Ready(TorrentSelectionState.Files(source, TorrentMetadata(hash, "Probe", listOf(torrentFile))),
            torrentFile, StreamHandle(android.net.Uri.fromFile(file).toString(), file.length(), "video/x-matroska"))
        val media = MediaId.parse("tmdb:movie:1")!!
        val controller = withContext(Dispatchers.Main.immediate) {
            PlaybackController(targetContext, ready, PlaybackTarget(media, "Проба", SourceKey.torrent(hash, torrentFile.id)),
                container.history.forPlayback(), container.subtitleFetcher, container.appScope).also { it.start() }
        }
        val statsCalls = java.util.concurrent.atomic.AtomicInteger()
        // A60-3: the phone subscribes to the session's snapshot flow instead of polling; the fake emits per poll.
        val statsAt: (Long) -> kotlinx.coroutines.flow.Flow<app.plasmatv.core.model.torrent.TorrentStats?> = { interval ->
            kotlinx.coroutines.flow.flow {
                while (true) {
                    statsCalls.incrementAndGet()
                    emit(null)
                    kotlinx.coroutines.delay(interval)
                }
            }
        }
        val entry = ActivePlaybackRegistry.Entry(controller, media, "Проба", { controller.close() }, { false }, statsAt)
        withContext(Dispatchers.Main.immediate) { container.activePlayback.register(entry) }
        try {
            withTimeout(20_000) { controller.state.first { it.playing } }
            val backend = container.remoteBackend
            delay(2100); check(statsCalls.get() == 0) { "Stats polled without a subscriber" }
            val ticks = mutableListOf<Long>()
            val events = launch { backend.events.filter { it.type == "playback.position" }.collect { ticks += android.os.SystemClock.elapsedRealtime() } }
            check(execute(backend, "playback.command", PlaybackCommandArgs(entry.sessionId, PlaybackAction.pause)) is CommandOutcome.Result)
            withTimeout(5000) { controller.state.first { !it.playing } }
            check(execute(backend, "playback.command", PlaybackCommandArgs(entry.sessionId, PlaybackAction.seek, positionMs = 5000)) is CommandOutcome.Result)
            check(execute(backend, "playback.command", PlaybackCommandArgs(entry.sessionId, PlaybackAction.play)) is CommandOutcome.Result)
            withTimeout(5000) { controller.state.first { it.playing } }
            check(execute(backend, "playback.command", PlaybackCommandArgs(entry.sessionId, PlaybackAction.subtitles, trackId = null)) is CommandOutcome.Result)
            withContext(Dispatchers.Main.immediate) {
                check(controller.state.value.player!!.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_TEXT))
            }
            val invalid = execute(backend, "play.release", PlayReleaseArgs(media.key, "evicted", "probe", fileId = "17")) as CommandOutcome.Failure
            check(invalid.error.code == ErrorCode.NOT_FOUND)
            check(container.activePlayback.active.value === entry && controller.state.value.playing)
            check((execute(backend, "playback.command", PlaybackCommandArgs("old", PlaybackAction.pause)) as CommandOutcome.Failure).error.code == ErrorCode.STALE_PLAYBACK_SESSION)
            check((execute(backend, "playback.command", PlaybackCommandArgs(entry.sessionId, PlaybackAction.stop)) as CommandOutcome.Failure).error.code == ErrorCode.CONFIRMATION_REQUIRED)
            delay(2500); events.cancelAndJoin()
            check(ticks.size >= 2 && ticks.zipWithNext().all { (a, b) -> b - a >= 950 })
            check(statsCalls.get() > 0)
            val stoppedAt = statsCalls.get(); delay(2100); check(statsCalls.get() == stoppedAt)
            check(execute(backend, "playback.command", PlaybackCommandArgs(entry.sessionId, PlaybackAction.stop), true) is CommandOutcome.Result)
            passed += "Media3 local video: pause, seek, play, stale session, confirmed stop, position <=1Hz"
        } finally {
            withContext(Dispatchers.Main.immediate) { container.activePlayback.unregister(entry); controller.close() }
            controller.awaitPositionSave(); file.delete()
        }
    }

    private suspend fun launch(container: AppContainer) {
        val backend = container.remoteBackend
        val accepted = execute(backend, "play.auto", PlayAutoArgs("tmdb:movie:999999999")) as CommandOutcome.Accepted
        withTimeout(40_000) {
            while (backend.operation(accepted.operationId, client)?.state == OperationState.running) delay(100)
        }
        check(backend.operation(accepted.operationId, client)?.state == OperationState.failed)
        check(container.remoteNavigation.requests.value == null) { "Shell did not consume navigation" }
        delay(300)
        screenshot("remote-preparation.png")
        passed += "TV shell: play.auto consumed, preparation reached error without external TorrServer"
    }

    private suspend fun finished(backend: RemoteBackend, operationId: String) = withTimeout(10_000) {
        var state = backend.operation(operationId, client)!!
        while (state.state == OperationState.running) { delay(20); state = backend.operation(operationId, client)!! }
        state
    }

    /** A fresh search: its release has never been inspected. */
    private suspend fun found(backend: RemoteBackend, mediaKey: String): String {
        val search = execute(backend, "releases.search", ReleasesSearchArgs(mediaKey)) as CommandOutcome.Accepted
        return (finished(backend, search.operationId).result!!.result as ReleasesSearchResult).items.single().releaseId
    }

    /** W8-1: a release never inspected is read before the TV and the pending preparation are touched. */
    private suspend fun checkedBeforeTakeover(container: AppContainer) = coroutineScope {
        val hash = InfoHash.parse("c".repeat(40))!!
        val locator = TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash)
        val source = SourceCandidate(ProviderId("probe"), "checked", "Series S01", emptyList(), locator,
            null, null, null, null, Instant.now(), null, null, emptySet(), null, null, emptyList(), emptyList(), setOf(1), emptySet(), null)
        var gate: CompletableDeferred<Unit>? = null
        var entered = CompletableDeferred<Unit>()
        var unreachable = false
        var opened = 0
        var closed = 0
        val engine = object : TorrentEngine {
            override suspend fun probe() = "probe"
            override suspend fun open(locator: TorrentLocator): TorrentSession {
                if (unreachable) throw TorrentEngineException(TorrentEngineError.Unreachable)
                opened++
                return object : TorrentSession {
                    override val infoHash = hash
                    override suspend fun awaitMetadata(timeout: kotlin.time.Duration): TorrentMetadata {
                        gate?.let { entered.complete(Unit); it.await() }
                        return TorrentMetadata(hash, "Series", listOf(TorrentFile(TorrentFileId(17), "Series.S01E03.mkv", 100),
                            TorrentFile(TorrentFileId(19), "info.txt", 10)))
                    }
                    override suspend fun prepare(fileId: TorrentFileId): StreamHandle = error("unused")
                    override suspend fun stats(): TorrentStats = error("unused")
                    override suspend fun close() { closed++ }
                }
            }
        }
        val server = container.settings.current().searchServers.servers.first()
        val navigation = RemoteNavigationRequests()
        val backend = RemoteBackendImpl(container, releaseServices = RemoteReleaseServices({ id ->
            app.plasmatv.core.model.media.MediaDetails(app.plasmatv.core.model.media.MediaSummary(id, "Series", null, 2025, null,
                emptyList(), null, app.plasmatv.core.model.media.Artwork(null, null)), null, null, null, null, emptyList(), emptyList())
        }, object : SearchCoordinator by container.searchCoordinator {
            override fun search(query: TorrentSearchQuery, sourceMode: SearchMode, refresh: Boolean) =
                flowOf<SearchState>(SearchState.Results(server, listOf(source), 1, null))
        }, { engine }), navigationRequests = navigation)
        suspend fun fresh() = found(backend, "tmdb:tv:1")
        suspend fun play(releaseId: String, fileId: String = "17") =
            execute(backend, "play.release", PlayReleaseArgs("tmdb:tv:1", releaseId, "probe", fileId = fileId))
        suspend fun accepted(releaseId: String, fileId: String = "17") = (play(releaseId, fileId) as CommandOutcome.Accepted).operationId
        suspend fun auto(mediaKey: String) =
            (execute(backend, "play.auto", PlayAutoArgs(mediaKey)) as CommandOutcome.Accepted).operationId
        suspend fun submitted(operationId: String) = navigation.requests.filterNotNull().first { it.route.remoteOperationId == operationId }
        /** Waits until the inspection lease of the previous command has dropped the torrent. */
        suspend fun released() = check(withTimeoutOrNull(5000) { while (closed < opened) delay(10) } != null) { "Lease kept" }

        val standing = auto("tmdb:movie:2")
        val standingRequest = submitted(standing)
        suspend fun untouched(operationId: String, code: ErrorCode) {
            check(finished(backend, operationId).error?.code == code) { "Expected $code" }
            check(navigation.requests.value == standingRequest) { "Rejected play reached the TV" }
            check(backend.operation(standing, client)?.state == OperationState.running) { "Rejected play stopped the preparation" }
            released()
        }
        val absent = fresh()
        untouched(accepted(absent, "999"), ErrorCode.NOT_FOUND)
        check((play(absent, "999") as CommandOutcome.Failure).error.code == ErrorCode.NOT_FOUND)
        untouched(accepted(fresh(), "19"), ErrorCode.NOT_FOUND)
        unreachable = true
        untouched(accepted(fresh()), ErrorCode.UNREACHABLE)
        unreachable = false

        // While a valid one is still read, an invalid command leaves it alone and it takes the TV afterwards.
        gate = CompletableDeferred()
        val read = accepted(fresh())
        entered.await()
        check(backend.snapshot().preparationOperation?.operationId == read)
        check(play("evicted") is CommandOutcome.Failure)
        check(navigation.requests.value == standingRequest && backend.operation(read, client)?.state == OperationState.running)
        gate!!.complete(Unit)
        submitted(read)
        check(backend.operation(standing, client)?.state == OperationState.cancelled)

        // A later checked play wins over an earlier one that is still being read.
        entered = CompletableDeferred(); gate = CompletableDeferred()
        val slow = accepted(fresh())
        entered.await()
        val fast = auto("tmdb:movie:3")
        val fastRequest = submitted(fast)
        check(finished(backend, slow).state == OperationState.cancelled)
        check(finished(backend, read).state == OperationState.cancelled)
        gate!!.complete(Unit); delay(200)
        check(navigation.requests.value == fastRequest) { "An older play overrode a newer one" }
        navigation.handled(fastRequest)
        val last = auto("tmdb:movie:4")
        navigation.handled(submitted(last))
        released()
        passed += "W8-1 execute: wrong/non-video file and unreachable engine leave TV and preparation; latest checked play wins"
    }

    /**
     * The production backend, TV shell, sources screen, PlaybackScreen and Media3; only the network
     * peers are the loopback stand. Phone commands replace what is on the screen.
     */
    private suspend fun replacement(container: AppContainer) {
        val hashes = listOf("1", "2", "3", "4").map { it.repeat(40) }
        val (first, wrong, text, next) = hashes
        val original = container.settings.current()
        RemoteStandServer(910_001, hashes, context.assets.open("bridge-video.mkv").use { it.readBytes() }).use { stand ->
            val server = ownServer(SearchServerId.own(), stand.url, SearchServerType.JACKETT, "Стенд")
            try {
                container.settings.set(SettingKeys.PLAYER_PACKAGE, "")
                container.settings.set(SettingKeys.TMDB_KEY, "stand")
                container.settings.set(SettingKeys.TMDB_PROXY_URL, stand.url)
                container.settings.set(SettingKeys.TORRSERVER_URL, stand.url)
                container.settings.updateSearchServers({ it.prepend(listOf(server)) })
                val backend = container.remoteBackend
                val media = "tmdb:movie:910001"
                val search = execute(backend, "releases.search", ReleasesSearchArgs(media, sourceId = server.id.value)) as CommandOutcome.Accepted
                val releases = (finished(backend, search.operationId).result!!.result as ReleasesSearchResult).items
                    .associateBy { it.infoHash!!.lowercase() }
                suspend fun play(hash: String, fileId: String) = execute(backend, "play.release",
                    PlayReleaseArgs(media, releases.getValue(hash).releaseId, server.id.value, hash, fileId))
                suspend fun playing(entry: ActivePlaybackRegistry.Entry) =
                    withTimeout(20_000) { entry.controller.state.first { it.playing && it.player != null } }
                suspend fun started(outcome: CommandOutcome): ActivePlaybackRegistry.Entry {
                    val done = finished(backend, (outcome as CommandOutcome.Accepted).operationId)
                    check(done.state == OperationState.succeeded) { "Launch failed: ${done.state} ${done.error}" }
                    val session = (done.result!!.result as PlayReleaseResult).sessionId
                    val entry = container.activePlayback.active.value!!
                    check(entry.sessionId == session)
                    playing(entry)
                    return entry
                }
                suspend fun await(what: String, condition: () -> Boolean) =
                    check(withTimeoutOrNull(10_000) { while (!condition()) delay(50) } != null) { what }

                val old = started(play(first, "1"))
                check(first in stand.streamed)

                // Wrong and non-video files of releases never inspected: the same PlaybackScreen plays on.
                for ((hash, fileId) in listOf(wrong to "999", text to "2")) {
                    val rejected = play(hash, fileId) as CommandOutcome.Accepted
                    check(finished(backend, rejected.operationId).error?.code == ErrorCode.NOT_FOUND)
                    val position = old.controller.state.value.positionMs
                    delay(1500)
                    check(container.activePlayback.active.value === old && old.controller.state.value.playing) {
                        "Rejected play stopped the playback"
                    }
                    check(old.controller.state.value.positionMs > position) { "Playback stopped advancing" }
                    await("Inspection lease kept") { stand.dropped[hash] == 1 }
                    check(!stand.dropped.containsKey(first) && hash !in stand.streamed && container.remoteNavigation.requests.value == null)
                }

                val replaced = started(play(next, "1"))
                check(replaced.sessionId != old.sessionId)
                await("Old torrent not dropped") { stand.dropped[first] == 1 }
                check(old.controller.state.value.player == null) { "Old player still alive" }
                check(stand.added[next] == 1 && !stand.dropped.containsKey(next)) { "Inspection did not hand its torrent to playback" }
                check(next in stand.streamed)
                check((execute(backend, "playback.command", PlaybackCommandArgs(old.sessionId, PlaybackAction.pause))
                    as CommandOutcome.Failure).error.code == ErrorCode.STALE_PLAYBACK_SESSION)
                delay(500)
                screenshot("remote-replacement.png")

                // An inspected release replaces the player as well, back to the first torrent.
                val again = started(play(first, "1"))
                check(again.sessionId != replaced.sessionId)
                await("Replaced torrent not dropped") { stand.dropped[next] == 1 }
                check(stand.added[first] == 2 && stand.dropped[first] == 1)

                check(execute(backend, "playback.command", PlaybackCommandArgs(again.sessionId, PlaybackAction.stop), true)
                    is CommandOutcome.Result)
                await("Stopped torrent not dropped") { stand.dropped[first] == 2 }
                check(container.activePlayback.active.value == null)
                passed += "TV shell replacement: real PlaybackScreen survives invalid plays, is replaced by phone play, torrents released"
            } finally {
                withContext(Dispatchers.Main.immediate) { container.closePlayback?.invoke() }
                container.settings.updateSearchServers({ it.removeOwn(server.id) })
                container.settings.set(SettingKeys.TORRSERVER_URL, original.torrServerUrl)
                container.settings.set(SettingKeys.TMDB_PROXY_URL, original.tmdbProxyUrl)
                container.settings.set(SettingKeys.TMDB_KEY, original.tmdbKey)
                container.settings.set(SettingKeys.PLAYER_PACKAGE, original.playerPackage.orEmpty())
            }
        }
    }

    /** A video-named torrent containing audio must fail, then release on the A45 exit path. */
    private suspend fun audioOnly(container: AppContainer) {
        val original = container.settings.current()
        val hash = "9".repeat(40)
        RemoteStandServer(910_002, listOf(hash)).use { stand ->
            val server = ownServer(SearchServerId.own(), stand.url, SearchServerType.JACKETT, "Аудио стенд")
            try {
                container.settings.updateSearchServers({ it.prepend(listOf(server)) })
                container.settings.set(SettingKeys.TORRSERVER_URL, stand.url)
                container.settings.set(SettingKeys.TMDB_PROXY_URL, stand.url)
                container.settings.set(SettingKeys.TMDB_KEY, "probe")
                container.settings.set(SettingKeys.PLAYER_PACKAGE, "")
                val backend = container.remoteBackend
                val search = execute(backend, "releases.search", ReleasesSearchArgs("tmdb:movie:910002", sourceId = server.id.value)) as CommandOutcome.Accepted
                val release = (finished(backend, search.operationId).result!!.result as ReleasesSearchResult).items.single()
                val play = execute(backend, "play.release", PlayReleaseArgs("tmdb:movie:910002", release.releaseId,
                    server.id.value, hash, "1")) as CommandOutcome.Accepted
                val entry = withTimeout(20_000) { container.activePlayback.active.filterNotNull().first() }
                val state = withTimeout(20_000) { entry.controller.state.first { it.failure != null } }
                check(state.failure!!.title == "В файле нет видео" && state.failure!!.code == NO_VIDEO)
                check(!state.started && !state.playing && !state.buffering && state.player == null)
                delay(500)
                screenshot("remote-no-video.png")
                fun texts(node: android.view.accessibility.AccessibilityNodeInfo?): List<String> =
                    if (node == null) emptyList() else listOfNotNull(node.text?.toString()) +
                        (0 until node.childCount).flatMap { texts(node.getChild(it)) }
                val visible = texts(uiAutomation.rootInActiveWindow)
                check(visible.containsAll(listOf("В файле нет видео", "Вернуться", "К раздачам"))) { "No-video error actions missing: $visible" }
                check("Повторить" !in visible)
                check(uiAutomation.rootInActiveWindow.packageName == targetContext.packageName)
                val down = android.os.SystemClock.uptimeMillis()
                for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) {
                    sendKeySync(android.view.KeyEvent(down, android.os.SystemClock.uptimeMillis(), action,
                        android.view.KeyEvent.KEYCODE_BACK, 0, 0, 0, 0, 0, android.view.InputDevice.SOURCE_DPAD))
                }
                withTimeout(10_000) {
                    while (stand.dropped[hash] != 1 || container.activePlayback.active.value != null) delay(50)
                }
                check(stand.added[hash] == 1) { "Unexpected torrent opens: ${stand.added[hash]}" }
                check(container.history.observeAll().first().first.none { it.entityKey == "tmdb:movie:910002" })
                passed += "Audio-only: no-video error, Return/Sources actions, decoder released, A45 exit drops torrent exactly once"
            } finally {
                withContext(Dispatchers.Main.immediate) { container.closePlayback?.invoke() }
                container.settings.updateSearchServers({ it.removeOwn(server.id) })
                container.settings.set(SettingKeys.TORRSERVER_URL, original.torrServerUrl)
                container.settings.set(SettingKeys.TMDB_PROXY_URL, original.tmdbProxyUrl)
                container.settings.set(SettingKeys.TMDB_KEY, original.tmdbKey)
                container.settings.set(SettingKeys.PLAYER_PACKAGE, original.playerPackage.orEmpty())
            }
        }
    }

    private fun screenshot(name: String) {
        uiAutomation.takeScreenshot()?.let { bitmap ->
            targetContext.cacheDir.resolve(name).outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    private suspend fun releases(container: AppContainer) = coroutineScope {
        // Unique catalog identity bypasses the app-wide airing cache left by other probes.
        val seriesKey = "tmdb:tv:${System.currentTimeMillis()}"
        val hash = InfoHash.parse("b".repeat(40))!!
        val locator = TorrentLocator.TorrentFile(SecretUrl("https://private.invalid/?apikey=" + UUID.randomUUID()), hash)
        val source = SourceCandidate(ProviderId("probe"), "private-source-id", "Series S01", emptyList(), locator,
            null, null, 10, null, Instant.now(), null, null, emptySet(), null, null, emptyList(), emptyList(), setOf(1), emptySet(), null)
        val server = container.settings.current().searchServers.servers.first()
        var closed = 0
        var gate: CompletableDeferred<Unit>? = null
        var entered = CompletableDeferred<Unit>()
        var preparing: CompletableDeferred<Unit>? = null
        var singleVideo = false
        val engine = object : TorrentEngine {
            override suspend fun probe() = "probe"
            override suspend fun open(locator: TorrentLocator) = object : TorrentSession {
                override val infoHash = hash
                override suspend fun awaitMetadata(timeout: kotlin.time.Duration): TorrentMetadata {
                    gate?.let { entered.complete(Unit); it.await() }
                    return TorrentMetadata(hash, "Series", listOfNotNull(TorrentFile(TorrentFileId(17), "Series.S01E03.mkv", 100),
                        TorrentFile(TorrentFileId(18), "Series.S01E04.mkv", 100).takeUnless { singleVideo }))
                }
                override suspend fun prepare(fileId: TorrentFileId): StreamHandle {
                    preparing?.await()
                    return StreamHandle("file:///unused-probe.mkv", 100, "video/x-matroska")
                }
                override suspend fun stats(): TorrentStats = error("unused")
                override suspend fun close() { closed++ }
            }
        }
        val services = RemoteReleaseServices({ id ->
            app.plasmatv.core.model.media.MediaDetails(
                app.plasmatv.core.model.media.MediaSummary(id, "Series", null, 2025, null, emptyList(), null,
                    app.plasmatv.core.model.media.Artwork("https://images.example/poster.jpg", null)), null, null, null, null, emptyList(),
                listOf(app.plasmatv.core.model.media.SeasonSummary(1, "Season", 4, null, null)),
                lastAiredEpisode = if (id.type == app.plasmatv.core.model.media.MediaType.SERIES)
                    app.plasmatv.core.model.media.EpisodeSummary(app.plasmatv.core.model.media.EpisodeRef(id, 1, 4), "Episode4", null,
                        java.time.LocalDate.now(), 40, null) else null)
        }, object : SearchCoordinator by container.searchCoordinator {
            override fun search(query: TorrentSearchQuery, sourceMode: SearchMode, refresh: Boolean) = flow {
                emit(SearchState.Trying(server, 1, 1, emptyList()))
                emit(SearchState.Results(server, listOf(source), 1, null))
            }
        }, { engine })
        var second = ""
        val navigation = RemoteNavigationRequests()
        val backend = RemoteBackendImpl(container, releaseServices = services, operationTimeoutMs = 2000,
            navigationRequests = navigation)
        val wireEvents = mutableListOf<BackendEvent>()
        val eventProbe = launch(start = CoroutineStart.UNDISPATCHED) {
            backend.events.collect { event ->
                val stamped = RemoteEvent("probe", 1, event.type, event.data)
                val encoded = ProtocolCodec.encodeEvent(stamped)
                check(ProtocolCodec.decodeEvent(encoded) == stamped)
                check(!encoded.toString().contains("private.invalid"))
                wireEvents += event
            }
        }
        val accepted = execute(backend, "releases.search", ReleasesSearchArgs(seriesKey)) as CommandOutcome.Accepted
        val operation = withTimeout(5000) {
            var state = backend.operation(accepted.operationId, client)!!
            while (state.state == OperationState.running) { delay(10); state = backend.operation(accepted.operationId, client)!! }
            state
        }
        check(operation.state == OperationState.succeeded)
        val release = (operation.result!!.result as ReleasesSearchResult).items.single()
        check(!ProtocolCodec.json.encodeToString(Release.serializer(), release).contains("private.invalid"))
        val result = execute(backend, "releases.files", ReleasesFilesArgs(release.releaseId, "probe", seriesKey)) as CommandOutcome.Result
        val files = result.result as ReleasesFilesResult
        check(files.files.first().fileId == "17" && files.files.first().episode == EpisodeRef(1, 3))
        check(closed == 1)
        gate = CompletableDeferred()
        val pending = async { execute(backend, "releases.files", ReleasesFilesArgs(release.releaseId, "probe", seriesKey)) }
        entered.await(); pending.cancelAndJoin()
        check(closed == 2)
        passed += "Releases: asynchronous search, opaque/redacted ID, EpisodePlan S01E03->file17, inspection close and cancellation"

        // Inspection owns the original DROP handle, playback joins while metadata is still pending.
        entered = CompletableDeferred(); gate = CompletableDeferred()
        val inspection = async { execute(backend, "releases.files", ReleasesFilesArgs(release.releaseId, "probe", seriesKey)) }
        entered.await()
        val foreground = container.torrentSessions.open(engine, locator)
        val beforeClose = closed
        gate!!.complete(Unit); check(inspection.await() is CommandOutcome.Result)
        check(closed == beforeClose) { "Inspection dropped foreground torrent" }
        container.torrentSessions.release(foreground).join()
        check(closed == beforeClose + 1)
        gate = null
        passed += "R5 execute: inspection first, TV playback joins, DROP only after final playback release"

        val selection = TorrentSelection(this, container.torrentSessions) { engine }
        val originalSettings = container.settings.current()
        try {
            container.settings.set(SettingKeys.PLAYER_PACKAGE, "org.videolan.vlc")
            val play = execute(backend, "play.release", PlayReleaseArgs(seriesKey, release.releaseId, "probe", hash.hex, "17", EpisodeRef(1, 3))) as CommandOutcome.Accepted
            val request = navigation.requests.filterNotNull().first()
            navigation.handled(request)
            backend.observePreparation(play.operationId, selection, MutableStateFlow<AutoRun?>(null), request.route)
            val ready = selection.state.value as TorrentSelectionState.Ready
            check(ready.playbackEpisodes?.single()?.let { it.season == 1 && it.episode == 3 } == true)
            val series = mediaId(seriesKey)
            val sourceKey = SourceKey.torrent(hash, TorrentFileId(17))
            val viewing = PlaybackTarget(series, "Series", sourceKey).viewing(container.history, ready)
            check(viewing is Viewing.Episode)
            container.history.record(ProgressUpdate(viewing!!, sourceKey, ready.file.path, "Series", 100_000, 100_000, true, 0, "remote-review", 1))
            val history = (execute(backend, "library.history", LibraryHistoryArgs()) as CommandOutcome.Result).result as LibraryHistoryResult
            check(history.items.any { it.media.mediaKey == series.key && it.episode == EpisodeRef(1, 3) })
            check(history.items.first { it.media.mediaKey == series.key }.media.posterUrl != null)
            val continuation = (execute(backend, "library.continue", LibraryContinueArgs()) as CommandOutcome.Result).result as LibraryContinueResult
            check(continuation.items.any { it.media.mediaKey == series.key && it.episode == EpisodeRef(1, 4) && it.newEpisodes == 1 }) { "continue: $continuation" }
            delay(2200)
            check(backend.operation(play.operationId, client)?.let { it.state == OperationState.succeeded && it.progress?.stage == "external" } == true)
            check(selection.state.value === ready)
            // The sources screen composes again (recreation, a page above it): the release is not selected twice.
            backend.observePreparation(play.operationId, selection, MutableStateFlow<AutoRun?>(null), request.route)
            check(selection.state.value === ready) { "Second composition restarted the release" }
            check((execute(backend, "play.release", PlayReleaseArgs(seriesKey, release.releaseId, "probe", hash.hex, "999")) as CommandOutcome.Failure)
                .error.code == ErrorCode.NOT_FOUND)
            check(selection.state.value === ready && navigation.requests.value == null)
            passed += "R4/R1 execute: selected pack episode -> file17 -> episode history; external handoff survives reply timeout"
            selection.clear()

            suspend fun launchFile(fileId: String): Pair<String, Sources> {
                val accepted = execute(backend, "play.release",
                    PlayReleaseArgs(seriesKey, second, "probe", fileId = fileId)) as CommandOutcome.Accepted
                val next = navigation.requests.filterNotNull().first(); navigation.handled(next)
                return accepted.operationId to next.route
            }
            // Back during preparation returns to the file list and the phone operation does not close it.
            second = release.releaseId
            preparing = CompletableDeferred()
            val (backed, backedRoute) = launchFile("17")
            val observer = launch { backend.observePreparation(backed, selection, MutableStateFlow<AutoRun?>(null), backedRoute) }
            selection.state.first { it is TorrentSelectionState.Preparing }
            selection.back()
            observer.join()
            delay(100)
            check(selection.state.value is TorrentSelectionState.Files) { "Phone operation closed the list after Back" }
            check(backend.operation(backed, client)?.progress?.stage == "manual")
            preparing = null
            selection.clear()

            // A single video is bound by the sources screen, exactly as a launch from the TV list.
            singleVideo = true
            container.settings.set(SettingKeys.PLAYER_PACKAGE, "org.videolan.vlc")
            second = found(backend, seriesKey)
            val (single, singleRoute) = launchFile("17")
            backend.observePreparation(single, selection, MutableStateFlow<AutoRun?>(null), singleRoute)
            check((selection.state.value as TorrentSelectionState.Ready).playbackEpisodes == null)
            singleVideo = false
            selection.clear()
            passed += "Preparation: no restart on recomposition, wrong file and Back keep the TV list, single video binds on the TV path"

            container.settings.set(SettingKeys.PLAYER_PACKAGE, "")
            container.settings.set(SettingKeys.AUTOPICK_ENABLED, "false")
            val manual = execute(backend, "play.auto", PlayAutoArgs(seriesKey)) as CommandOutcome.Accepted
            val manualRequest = navigation.requests.filterNotNull().first(); navigation.handled(manualRequest)
            check(!manualRequest.route.auto)
            backend.observePreparation(manual.operationId, selection, MutableStateFlow<AutoRun?>(null), manualRequest.route)
            delay(2200)
            check(backend.operation(manual.operationId, client)?.progress?.stage == "manual")
            check(selection.state.value == TorrentSelectionState.Idle)

            container.settings.set(SettingKeys.AUTOPICK_ENABLED, "true")
            selection.select(source, chooseFile = { null })
            selection.state.first { it is TorrentSelectionState.Files }
            val filePick = execute(backend, "play.auto", PlayAutoArgs(seriesKey)) as CommandOutcome.Accepted
            val filesRequest = navigation.requests.filterNotNull().first(); navigation.handled(filesRequest)
            backend.observePreparation(filePick.operationId, selection, MutableStateFlow<AutoRun?>(AutoRun.Waiting), filesRequest.route)
            delay(2200)
            check(selection.state.value is TorrentSelectionState.Files)
            check(backend.operation(filePick.operationId, client)?.state == OperationState.succeeded)
            selection.clear()

            val timed = execute(backend, "play.auto", PlayAutoArgs(seriesKey)) as CommandOutcome.Accepted
            val timedRequest = navigation.requests.filterNotNull().first()
            val stack = mutableListOf<Route>(Home, Details(seriesKey))
            val navigator = Navigator(stack); navigator.openFromRemote(timedRequest.route)
            val screen = navigator.top
            delay(2250)
            check(backend.operation(timed.operationId, client)?.error?.code == ErrorCode.TIMEOUT)
            check(navigator.top == screen && navigation.requests.value == timedRequest)
            val invalid = execute(backend, "play.release", PlayReleaseArgs(seriesKey, "evicted", "probe", fileId = "17")) as CommandOutcome.Failure
            check(invalid.error.code == ErrorCode.NOT_FOUND && navigation.requests.value == timedRequest)
            navigation.handled(timedRequest)
            val replaced = execute(backend, "play.auto", PlayAutoArgs(seriesKey)) as CommandOutcome.Accepted
            navigation.requests.filterNotNull().first()
            val newest = execute(backend, "play.auto", PlayAutoArgs("tmdb:movie:2")) as CommandOutcome.Accepted
            val newestRequest = navigation.requests.filterNotNull().first { it.route.remoteOperationId == newest.operationId }
            check(backend.operation(replaced.operationId, client)?.state == OperationState.cancelled)
            val rejected = execute(backend, "play.release", PlayReleaseArgs(seriesKey, "evicted", "probe", fileId = "17"))
            check(rejected is CommandOutcome.Failure && navigation.requests.value == newestRequest)
            navigation.handled(newestRequest)
            check(wireEvents.any { it.type == "operation.done" })
            passed += "R1/R2 execute: auto disabled, file picker, reply timeout preserve TV; invalid release has no navigation effects"
        } finally {
            selection.clear()
            eventProbe.cancelAndJoin()
            container.settings.set(SettingKeys.PLAYER_PACKAGE, originalSettings.playerPackage.orEmpty())
            container.settings.set(SettingKeys.AUTOPICK_ENABLED, originalSettings.autoPick.enabled.toString())
        }
    }
}
