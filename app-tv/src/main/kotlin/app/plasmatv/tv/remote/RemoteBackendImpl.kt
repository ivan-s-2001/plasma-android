package app.plasmatv.tv.remote

import app.plasmatv.remote.protocol.*
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.core.model.torrent.TorrentSession
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.data.history.*
import app.plasmatv.tv.data.profile.PinResult
import app.plasmatv.tv.playback.TrackKind
import app.plasmatv.tv.ui.SourcesViewModel
import app.plasmatv.tv.ui.AutoRun
import app.plasmatv.tv.ui.files.*
import app.plasmatv.tv.ui.navigation.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel

/** Owner 2026-11-30: phone profile switching is allowed; keep one rollback flag. No separate search-input extension. */
data class RemoteFeatures(val profileSwitching: Boolean = true)

internal class RemoteReleaseServices(
    val details: suspend (MediaId) -> app.plasmatv.core.model.media.MediaDetails,
    val search: SearchCoordinator,
    val engine: suspend () -> app.plasmatv.core.model.torrent.TorrentEngine,
)

/** Sentinel engine identity for the built-in engine; external TorrServer keys by [app.plasmatv.tv.data.TorrServerTarget]. */
private object EmbeddedEngineToken

/**
 * A60-6 (пункт 1): identity of a release inspection. Parallel phone requests for the same torrent of
 * the same media on the same engine join one load; a changed engine target or locator starts a new one.
 * [infoHash] identifies the torrent, so two tabs that searched separately still share the inspection.
 */
internal data class InspectionKey(
    val providerId: String,
    val sourceId: String,
    val mediaKey: String,
    val infoHash: String,
    val engine: Any,
)

class RemoteBackendImpl internal constructor(private val container: AppContainer, private val features: RemoteFeatures = RemoteFeatures(),
                                            releaseServices: RemoteReleaseServices? = null, operationTimeoutMs: Long = 120_000,
                                            navigationRequests: RemoteNavigationRequests = container.remoteNavigation,
                                            settingsBackend: RemoteBackend? = null) : RemoteBackend {
    private val settings by lazy { settingsBackend ?: container.createRemoteSettingsHandler(::profileSnapshot) }
    private val navigation = navigationRequests
    private val airingDetails: suspend (MediaId, app.plasmatv.tv.data.AppSettings) -> app.plasmatv.core.model.media.MediaDetails =
        releaseServices?.details?.let { d -> { id, _ -> d(id) } } ?: { id, s -> container.freshAiringDetails(id, s) }
    private val releaseServices = releaseServices ?: RemoteReleaseServices({ container.catalog().details(it) },
        container.searchCoordinator, { container.torrentEngine() })
    private val output = MutableSharedFlow<BackendEvent>(extraBufferCapacity = 256)
    private val eventQueue = Channel<BackendEvent>(Channel.UNLIMITED)
    override val events = output.asSharedFlow()
    private fun publish(event: BackendEvent) { eventQueue.trySend(event) }
    private val operations = RemoteOperations(container.appScope, ::publish, operationTimeoutMs)
    private val libraryRevision = AtomicLong(0)
    private val catalogRevision = AtomicLong(0)
    private val releases = ConcurrentHashMap<String, SourceCandidate>()
    private val releaseMedia = ConcurrentHashMap<String, String>()
    private val inspectedHashes = ConcurrentHashMap<String, String>()
    private val inspectedFiles = ConcurrentHashMap<String, Set<String>>()
    /** A60-6 (пункт 1): parallel identical phone inspections of one release share a single load. */
    private val inspectionFlights = InspectionFlights(container.appScope)
    private val launchLock = Mutex()
    private val pendingPlay = AtomicReference<String?>(null)
    private val playOrder = AtomicLong()
    private var launchedOrder = 0L // Guarded by launchLock.
    /** Accepted plays still checking their arguments, by acceptance order. */
    private val checkingPlays = ConcurrentHashMap<String, Long>()
    private data class Preparation(val profileId: String, val result: CompletableDeferred<String?>)
    private data class ContinueItem(val entry: ContinueEntry? = null, val next: app.plasmatv.tv.ui.home.UpNext? = null,
                                    val media: app.plasmatv.core.model.media.MediaSummary? = null)
    private val preparations = ConcurrentHashMap<String, Preparation>()
    /** Bounded like the operations; a route that old has long left the stack. */
    private val startedReleases: MutableSet<String> = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(
        object : LinkedHashMap<String, Boolean>() {
            override fun removeEldestEntry(eldest: Map.Entry<String, Boolean>) = size > 128
        }))

    init {
        container.appScope.launch { for (event in eventQueue) output.emit(event) }
        container.appScope.launch(start = CoroutineStart.UNDISPATCHED) { settings.events.collect(::publish) }
        container.appScope.launch {
            combine(container.currentProfile.id, container.profiles.profiles, container.settings.settings) { _, _, _ -> profileSnapshot() }
                .distinctUntilChanged().collect { publish(BackendEvent("profile.changed", ProfileChangedEvent(it))) }
        }
        container.appScope.launch {
            combine(container.history.observeAll(), container.favorites.entries) { history, favorites -> history to favorites }
                .collect { publish(BackendEvent("library.changed", LibraryChangedEvent(libraryRevision.incrementAndGet()))) }
        }
        container.appScope.launch {
            container.settings.settings.map { container.catalogConfiguration(it) }.distinctUntilChanged().collect {
                catalogRevision.incrementAndGet()
            }
        }
        container.appScope.launch {
            container.activePlayback.active.collectLatest { entry ->
                if (entry == null) publish(BackendEvent("playback.state", PlaybackStateEvent(null)))
                else coroutineScope {
                    if (entry.title.isNullOrBlank() || entry.backdropUrl.isNullOrBlank()) launch {
                        // The property, not the optional constructor argument of the same name.
                        entry.latestSummary.value = try { this@RemoteBackendImpl.releaseServices.details(entry.media).summary }
                            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    }
                    launch {
                        entry.controller.state.map { it.episode }.distinctUntilChanged().collectLatest { ref ->
                            val name = ref?.let { episodeTitle(it) { series, season -> container.catalog().episodes(series, season) } }
                            entry.latestEpisodeTitle.value = if (ref != null && name != null) ref to name else null
                        }
                    }
                    launch {
                        combine(entry.controller.state.map { it.copy(positionMs = 0, bufferedMs = 0) }.distinctUntilChanged(),
                            entry.latestStats, entry.latestEpisodeTitle, entry.latestSummary) { _, _, _, _ -> Unit }.collect {
                            publish(BackendEvent("playback.state", PlaybackStateEvent(playbackSnapshot(entry))))
                        }
                    }
                    launch {
                        // A60-3: the phone subscribes to the session's shared stats snapshot instead of
                        // polling the session itself; it reads only while a phone client is connected.
                        collectPhoneStats(
                            hasConnectedClients = phoneStatsSubscribed(container.remoteServer),
                            statsAt = entry.statsAt,
                            latestStats = entry.latestStats,
                        )
                    }
                }
            }
        }
        container.appScope.launch {
            while (isActive) {
                container.activePlayback.active.value?.let { entry ->
                    val state = entry.controller.state.value
                    publish(BackendEvent("playback.position", PlaybackPositionEvent(entry.sessionId, state.positionMs, state.durationMs)))
                }
                delay(1000)
            }
        }
    }

    private suspend fun profileSnapshot(): ProfileSnapshot {
        val state = container.profiles.remoteState(refreshLanguages = true)
        return ProfileSnapshot(state.activeId?.value, state.revision, state.profiles.map {
            Profile(it.id.value, it.name, it.color.name, it.hasPin, state.languages[it.id.value] ?: "ru-RU")
        })
    }

    override suspend fun snapshot(): BackendSnapshot = withContext(container.ioDispatcher) {
        BackendSnapshot(profileSnapshot(), container.activePlayback.active.value?.let(::playbackSnapshot),
            Connections(if (container.isTorrServerConfigured()) ConnectionStatus.connecting else ConnectionStatus.notConfigured,
                if (container.settings.current().searchServers.servers.any { it.enabled }) ConnectionStatus.connecting else ConnectionStatus.notConfigured,
                syncStatus()), Revisions(catalogRevision.get(), libraryRevision.get(), settings.snapshot().revisions.settings),
            preparationOperation = listOfNotNull(checkingPlays.maxByOrNull { it.value }?.key, pendingPlay.get())
                .firstNotNullOfOrNull { id -> operations.getAny(id)?.takeIf { it.state == OperationState.running } })
    }

    private fun syncStatus(): ConnectionStatus {
        if (listOf(container.googleSync, container.oneDriveSync, container.yandexSync).none { it.enabled.value })
            return ConnectionStatus.notConfigured
        // Statuses are shared by all routes of the runtime.
        val status = container.googleSync.status.value.values
        return when {
            status.any { it.error != null } -> ConnectionStatus.unreachable
            status.any { it.lastSuccessMs != null } -> ConnectionStatus.connected
            else -> ConnectionStatus.connecting
        }
    }

    private fun playbackSnapshot(entry: ActivePlaybackRegistry.Entry): PlaybackState {
        val state = entry.controller.state.value
        fun tracks(kind: TrackKind) = state.tracks.filter { it.kind == kind }.map {
            Track(it.key, it.label ?: it.language ?: it.key, it.language, it.selected, it.supported)
        }
        val (title, backdrop) = playingTitle(entry.title, entry.backdropUrl, entry.latestSummary.value)
        return PlaybackState(entry.sessionId, placeholder(entry.media, title), state.episode?.remote(),
            episodeTitle = entry.latestEpisodeTitle.value?.takeIf { it.first == state.episode }?.second,
            positionMs = state.positionMs, durationMs = state.durationMs, paused = !state.playing && !state.buffering,
            audio = tracks(TrackKind.AUDIO), subtitles = tracks(TrackKind.TEXT),
            stats = PlaybackStats((state.bufferedMs - state.positionMs).coerceAtLeast(0),
                entry.latestStats.value?.downloadSpeedBytesPerSecond?.toLong()?.coerceAtLeast(0) ?: 0,
                entry.latestStats.value?.connectedSeeders), backdropUrl = backdrop)
    }

    override suspend fun operation(operationId: String, client: ClientInfo) = operations.get(operationId, client.clientId)

    override suspend fun execute(command: Command, client: ClientInfo): CommandOutcome = withContext(container.ioDispatcher) {
        val generation = container.currentProfile.generation
        try {
            if ((command.type == "profiles.switch" || command.type == "profiles.clearPin") && !features.profileSwitching)
                fail(ErrorCode.UNSUPPORTED)
            if (command.type.startsWith("settings.") || command.type.startsWith("secret.") ||
                command.type.startsWith("search.servers.") || command.type == "sync.connect") {
                return@withContext settings.execute(command, client)
            }
            val before = container.profiles.remoteState()
            if (command.type != "profiles.list") {
                if (command.expectedProfileRevision != before.revision) fail(ErrorCode.PROFILE_CHANGED)
                if (!command.type.startsWith("profiles.") && before.activeId == null) fail(ErrorCode.NO_ACTIVE_PROFILE)
            }
            if (command.type in setOf("profiles.create", "profiles.update", "profiles.delete", "profiles.clearPin", "history.remove") && command.confirmed != true)
                fail(ErrorCode.CONFIRMATION_REQUIRED)
            val searchArgs = command.args as? ReleasesSearchArgs
            if (searchArgs != null) {
                val id = operations.start(command, client.clientId) { operation -> search(searchArgs, before.activeId!!.value, operation) }
                return@withContext CommandOutcome.Accepted(command.id, id)
            }
            if (command.args is PlayAutoArgs || command.args is PlayReleaseArgs)
                return@withContext play(command, client, before.activeId!!.value)
            val result = dispatch(command)
            if (command.type.startsWith("catalog.") || command.type.startsWith("library.") || command.type == "releases.files")
                if (container.profiles.remoteState().revision != before.revision) fail(ErrorCode.PROFILE_CHANGED)
            CommandOutcome.Result(command.id, result)
        } catch (e: CancellationException) {
            if (container.currentProfile.generation != generation) CommandOutcome.Failure(command.id, RemoteError(ErrorCode.PROFILE_CHANGED, "Profile changed")) else throw e
        } catch (e: Exception) { CommandOutcome.Failure(command.id, remoteError(e)) }
    }

    private fun placeholder(id: MediaId, title: String? = null) = MediaSummary(id.key,
        if (id.type == app.plasmatv.core.model.media.MediaType.MOVIE) MediaType.movie else MediaType.tv, title ?: id.key)

    private suspend fun dispatch(command: Command): CommandResult {
        val data = if (command.type.startsWith("catalog.") || command.type.startsWith("library.") || command.type == "releases.files")
            container.history.observeAll().first() else emptyList<ProgressEntity>() to emptyList<WatchedEntity>()
        val watch = RemoteWatchSnapshot(data.first, data.second, if (data.first.isEmpty() && data.second.isEmpty())
            app.plasmatv.core.model.media.MediaIdentityIndex() else container.mediaIdentity.snapshot())
        fun summary(item: app.plasmatv.core.model.media.MediaSummary) = item.remote(watch.progress(item.id.key))
        return when (val args = command.args) {
        is CatalogSearchArgs -> {
            val catalog = container.catalog()
            val page = if (args.query.isEmpty()) catalog.searchSuggestions(page(args.page)) else catalog.search(args.query, page(args.page))
            page.refreshError?.let { throw CatalogException(it) }
            CatalogSearchResult(page.items.filter { args.type == null || it.id.type == args.type?.core() }.map { summary(it) }, page.page, page.totalPages)
        }
        is CatalogBrowseArgs -> {
            val f = args.filters
            val filter = CatalogFilter(args.type.core(), args.genre, f?.yearFrom, f?.yearTo, f?.country,
                app.plasmatv.core.model.media.CatalogSort.valueOf((args.sort ?: CatalogSort.POPULAR).name),
                f?.minRating, f?.runtimeFrom, f?.runtimeTo)
            val catalog = container.catalog()
            val pageNumber = page(args.page)
            val page = if (filter.sort == app.plasmatv.core.model.media.CatalogSort.FOR_YOU) {
                val genre = filter.genreId?.let { genreId -> catalog.genres(filter.type).firstOrNull { it.id == genreId }?.name }
                val paging = app.plasmatv.tv.ui.catalog.ForYouPaging(
                    { container.recommendations.forYouPart(catalog, filter, genre) },
                    { p -> catalog.discover(filter.copy(sort = app.plasmatv.core.model.media.CatalogSort.POPULAR), p) }, {})
                val first = paging.page(1)
                first.refreshError?.let { throw CatalogException(it) }
                if (pageNumber == 1) first else paging.page(pageNumber)
            } else catalog.discover(filter, pageNumber)
            page.refreshError?.let { throw CatalogException(it) }
            CatalogBrowseResult(page.items.map { summary(it) }, page.page, page.totalPages)
        }
        is CatalogGenresArgs -> CatalogGenresResult(container.catalog().genres(args.type.core()).map { CatalogGenre(it.id, it.name) })
        is CatalogDetailsArgs -> {
            val details = container.catalog().details(mediaId(args.mediaKey))
            CatalogDetailsResult(MediaDetails(summary(details.summary), safeArtwork(details.summary.artwork.backdropUrl),
                details.summary.overview.orEmpty(), details.summary.genres, details.runtimeMinutes?.toLong()?.times(60_000),
                details.summary.rating?.value, favorite = container.favorites.find(details.id) != null,
                seasons = details.seasons.map { it.number }, similar = details.recommendations.map { summary(it) }))
        }
        is CatalogSeasonArgs -> CatalogSeasonResult(container.catalog().episodes(mediaId(args.mediaKey), args.season).map {
            Episode(it.ref.remote(), it.name, safeArtwork(it.stillUrl), it.runtimeMinutes?.toLong()?.times(60_000),
                watch.progress(episodeKey(it.ref)), it.airDate?.toString())
        })
        is ReleasesFilesArgs -> files(args, watch)
        is PlaybackCommandArgs -> container.profiles.withRemoteSelection(command.expectedProfileRevision) {
            playbackCommand(args, command.confirmed == true)
        }
        is LibraryContinueArgs -> {
            val currentSettings = container.settings.current()
            val entries = continueEntries(watch.rows, watch.marks, Int.MAX_VALUE, watch.identities,
                container.configuredCatalogNamespaces(currentSettings))
            val expectedConfig = container.catalogConfiguration(currentSettings)
            container.catalogCacheReset.onConfiguration(currentSettings.profileId, expectedConfig)
            val startCatalogRev = container.catalogCacheReset.revision
            val startGen = container.currentProfile.generation
            val upcoming = WatchStates.upNextSeeds(watch.rows.take(200), watch.marks, watch.identities, container.configuredCatalogNamespaces(currentSettings)).take(10).mapNotNull { seed ->
                val airing = fetchRemoteAiringOrNull(
                    cache = container.recommendations.airing,
                    series = seed.series,
                    expectedLanguage = currentSettings.language,
                    isProfileCurrent = { container.currentProfile.generation == startGen },
                    isConfigCurrent = { container.catalogCacheReset.revision == startCatalogRev },
                ) { airingDetails(seed.series, currentSettings) } ?: return@mapNotNull null
                app.plasmatv.tv.ui.home.upNextOf(seed, airing, watch.states, java.time.LocalDate.now())
                    ?.let { ContinueItem(next = it, media = airing.summary) }
            }
            val all = app.plasmatv.tv.ui.home.orderContinue(entries.map { ContinueItem(entry = it) } + upcoming,
                { it.next?.isNew == true }, { it.entry?.updatedAtMs ?: it.next!!.viewedAtMs })
            val p = page(args.page)
            LibraryContinueResult(slice(all, p).map { item ->
                val entry = item.entry; val next = item.next
                val base = item.media?.let { it.libraryItem(watch.progress(it.id.key)) }
                    ?: libraryItem(entry!!.media, entry.title ?: entry.filePath.substringAfterLast('/'), watch, currentSettings.language)
                base.copy(episode = entry?.episode?.remote() ?: next?.episode?.remote(),
                    newEpisodes = next?.takeIf { it.isNew }?.let { 1 }, episodeAirDate = next?.airDate?.toString())
            }, p, pages(all))
        }
        is LibraryFavoritesArgs -> {
            val all = container.favorites.entries.first()
            val p = page(args.page)
            LibraryFavoritesResult(slice(all, p).map {
                it.summary.libraryItem(watch.progress(it.summary.id.key), addedAtMs = it.addedAtMs)
            }, p, pages(all))
        }
        is LibraryHistoryArgs -> {
            val currentSettings = container.settings.current()
            val all = WatchStates.history(watch.rows, watch.marks, watch.identities, container.configuredCatalogNamespaces(currentSettings))
            val language = currentSettings.language
            val p = page(args.page)
            LibraryHistoryResult(slice(all, p).map { libraryItem(it.media, it.title, watch, language).copy(episode = it.episode?.remote()) },
                p, pages(all))
        }
        is FavoriteToggleArgs -> {
            val id = mediaId(args.mediaKey)
            val existing = container.favorites.find(id)
            val item = existing ?: container.catalog().details(id).summary
            container.profiles.withRemoteProfile(command.expectedProfileRevision) { container.favorites.toggle(item) }
            FavoriteToggleResult(container.favorites.find(id) != null)
        }
        is HistoryRemoveArgs -> {
            container.profiles.withRemoteProfile(command.expectedProfileRevision) {
                val id = mediaId(args.mediaKey)
                container.history.removeFromHistory(id, args.episode?.core(id))
            }
            HistoryRemoveResult(true)
        }
        is HistoryMarkWatchedArgs -> {
            val id = mediaId(args.mediaKey)
            if (id.type == app.plasmatv.core.model.media.MediaType.SERIES && args.episode == null) fail(ErrorCode.BAD_REQUEST)
            val key = args.episode?.let { episodeKey(it.core(id)) } ?: id.key
            container.profiles.withRemoteProfile(command.expectedProfileRevision) { container.history.setWatched(key, args.watched) }
            HistoryMarkWatchedResult(true)
        }
        is ProfilesListArgs -> ProfilesListResult(profileSnapshot())
        is ProfilesSwitchArgs -> {
            pin(args.profileId, container.activateProfile(ProfileId(args.profileId), args.pin.orEmpty(), command.expectedProfileRevision))
            ProfilesSwitchResult(profileSnapshot())
        }
        is ProfilesCreateArgs -> {
            args.language?.let(::language)
            if (container.profiles.remoteState().profiles.size >= app.plasmatv.tv.data.profile.ProfileRepository.LIMIT) fail(ErrorCode.PROFILE_LIMIT)
            container.profiles.create(args.name, ProfileColor.valueOf(args.color), args.newPin, command.expectedProfileRevision, args.language)
            publish(BackendEvent("profile.changed", ProfileChangedEvent(profileSnapshot())))
            ProfilesCreateResult(profileSnapshot())
        }
        is ProfilesUpdateArgs -> {
            args.language?.let(::language)
            pin(args.profileId, container.profiles.edit(ProfileId(args.profileId), args.name, ProfileColor.valueOf(args.color), args.pin.orEmpty(),
                keepPin = args.newPin == null, replacementPin = args.newPin, expectedRemoteRevision = command.expectedProfileRevision,
                remoteLanguage = args.language))
            publish(BackendEvent("profile.changed", ProfileChangedEvent(profileSnapshot())))
            ProfilesUpdateResult(profileSnapshot())
        }
        is ProfilesDeleteArgs -> {
            if (container.profiles.remoteState().profiles.size <= 1) fail(ErrorCode.LAST_PROFILE)
            pin(args.profileId, container.profiles.delete(ProfileId(args.profileId), args.pin.orEmpty(), command.expectedProfileRevision))
            container.profiles.clearIfRemoved { withContext(Dispatchers.Main.immediate) { container.closePlayback?.invoke() } }
            ProfilesDeleteResult(profileSnapshot())
        }
        is ProfilesClearPinArgs -> {
            pin(args.profileId, container.profiles.clearPin(ProfileId(args.profileId), command.expectedProfileRevision))
            ProfilesClearPinResult(profileSnapshot())
        }
        else -> fail(ErrorCode.UNSUPPORTED)
    }

    }

    private fun page(value: Int?): Int = (value ?: 1).also { require(it in 1..100_000) }
    private suspend fun libraryItem(id: MediaId, title: String?, watch: RemoteWatchSnapshot, language: String): LibraryItem = try {
        releaseServices.details(id).summary.libraryItem(watch.progress(id.key))
    } catch (e: CancellationException) { throw e } catch (_: Exception) {
        val text = app.plasmatv.tv.ui.profile.profileText(container.applicationContext, language)
        val label = if (id.type == app.plasmatv.core.model.media.MediaType.MOVIE)
            app.plasmatv.tv.R.string.home_type_movie else app.plasmatv.tv.R.string.home_type_series
        LibraryItem(placeholder(id, title?.takeIf { it.isNotBlank() } ?: text(label)).copy(progress = watch.progress(id.key)))
    }
    private fun <T> slice(all: List<T>, page: Int) = all.drop((page - 1) * 20).take(20)
    private fun pages(all: List<*>) = (all.size + 19) / 20
    private fun language(value: String) = value.also { require(it in setOf("ru-RU", "en-US")) }
    private suspend fun pin(profileId: String, result: PinResult) { when (result) {
        PinResult.Accepted -> Unit
        PinResult.Changed -> fail(ErrorCode.PROFILE_CHANGED)
        PinResult.Incorrect -> fail(ErrorCode.PIN_INCORRECT)
        PinResult.Locked -> throw RemoteFailure(RemoteError(ErrorCode.PIN_LOCKED, "PIN locked",
            container.profiles.pinLockMs(ProfileId(profileId))))
    } }

    private suspend fun search(args: ReleasesSearchArgs, profileId: String, operation: String): ReleasesSearchResult {
        container.cancelWithProfile(currentCoroutineContext().job)
        val id = mediaId(args.mediaKey)
        val details = releaseServices.details(id)
        val mode = args.sourceId?.let { SearchMode.Pinned(SearchServerId(it)) } ?: container.settings.current().searchServers.mode
        val end = releaseServices.search.search(app.plasmatv.tv.ui.details.searchQuery(id, details), mode).first {
            checkProfile(profileId)
            operations.progress(operation, if (it is SearchState.Trying) "searching" else "results")
            it !is SearchState.Trying
        }
        val found = when (end) {
            is SearchState.Results -> end.items
            is SearchState.Empty -> emptyList()
            else -> fail(ErrorCode.UNREACHABLE)
        }
        return ReleasesSearchResult(found.map {
            // Opaque handles bind source identity and locators to this process; URLs never become release IDs.
            val key = UUID.randomUUID().toString()
            if (releases.size >= 2000) { releases.clear(); releaseMedia.clear(); inspectedHashes.clear(); inspectedFiles.clear() }
            releases[key] = it
            releaseMedia[key] = args.mediaKey
            it.remote(key)
        })
    }

    private fun release(id: String, source: String, media: String? = null): SourceCandidate = releases[id]?.takeIf {
        it.providerId.value == source && (media == null || releaseMedia[id] == media)
    }
        ?: fail(ErrorCode.NOT_FOUND)

    private suspend fun files(args: ReleasesFilesArgs, watch: RemoteWatchSnapshot): ReleasesFilesResult {
        val source = release(args.releaseId, args.sourceId, args.mediaKey)
        // A60-6 (пункт 1): parallel identical phone requests join one inspection load instead of
        // each re-acquiring the lease and re-polling metadata. Re-validation before play is kept:
        // play never joins this flight, it re-reads under its own lease via [inspecting].
        val metadata = inspectRelease(source, args.mediaKey)
        inspectedHashes[args.releaseId] = metadata.infoHash.hex
        inspectedFiles[args.releaseId] = metadata.videoFiles.mapTo(HashSet()) { it.id.value.toString() }
        return filesResult(args, watch, metadata, source)
    }

    private suspend fun filesResult(args: ReleasesFilesArgs, watch: RemoteWatchSnapshot,
                                    metadata: TorrentMetadata, source: SourceCandidate): ReleasesFilesResult {
        val id = mediaId(args.mediaKey)
        val rows = if (id.type == app.plasmatv.core.model.media.MediaType.SERIES)
            EpisodePlan.rows(id, metadata.infoHash, metadata.videoFiles, container.history.observeEpisodeFiles(id).first(),
                source.seasons, listOfNotNull(metadata.name, source.title),
                manual = container.history.observeManualEpisodeFiles(id, metadata.infoHash).first()) else emptyList()
        return ReleasesFilesResult(metadata.infoHash.hex, metadata.videoFiles.map { file ->
            val episode = rows.firstOrNull { it.file.id == file.id && it.canPlayAsEpisode }?.effective
            ReleaseFile(file.id.value.toString(), file.path, file.sizeBytes, episode?.remote(),
                episode?.let { watch.progress(episodeKey(it)) })
        })
    }

    /**
     * Loads the release metadata under one shared inspection when the torrent is identifiable by its
     * infohash. A locator without an infohash cannot be safely matched across requests, so it is read
     * on its own and never joined. The key binds the load to the current engine target and locator.
     * The wiring itself lives in [inspectReleaseWithFlights] so JVM tests cover it (A60-6 FIX F3).
     */
    private suspend fun inspectRelease(source: SourceCandidate, mediaKey: String): TorrentMetadata =
        inspectReleaseWithFlights(inspectionFlights, source, mediaKey, engineToken()) { loadInspectionMetadata(source) }

    /** Acquires the inspection lease, waits for metadata, then drops it; the drop is awaited so the
     *  torrent is cleaned up before the phone receives the file list. */
    private suspend fun loadInspectionMetadata(source: SourceCandidate): TorrentMetadata {
        val engine = releaseServices.engine()
        var owned: TorrentSession? = null
        try {
            withContext(NonCancellable) { owned = container.torrentSessions.inspect(engine, source.locator) }
            currentCoroutineContext().ensureActive()
            return owned!!.awaitMetadata(60.seconds)
        } finally {
            withContext(NonCancellable) { owned?.let { container.torrentSessions.release(it).join() } }
        }
    }

    /** Stable engine identity for the inspection key: the built-in engine or the TorrServer target. */
    private suspend fun engineToken(): Any {
        val s = container.settings.current()
        return if (s.engineMode != "external") EmbeddedEngineToken else container.torrServerTarget(s)
    }

    /**
     * Reads the metadata of a found release under an inspection lease: it neither replaces nor drops what
     * is playing. [block] runs while the lease is held, so a playback it starts joins the same torrent.
     */
    private suspend fun <T> inspecting(releaseId: String, source: SourceCandidate, awaitRelease: Boolean,
                                       block: suspend (app.plasmatv.core.model.torrent.TorrentMetadata) -> T): T {
        val engine = releaseServices.engine()
        var owned: app.plasmatv.core.model.torrent.TorrentSession? = null
        try {
            withContext(NonCancellable) { owned = container.torrentSessions.inspect(engine, source.locator) }
            currentCoroutineContext().ensureActive()
            val metadata = owned!!.awaitMetadata(60.seconds)
            inspectedHashes[releaseId] = metadata.infoHash.hex
            inspectedFiles[releaseId] = metadata.videoFiles.mapTo(HashSet()) { it.id.value.toString() }
            return block(metadata)
        } finally {
            withContext(NonCancellable) {
                owned?.let { val drop = container.torrentSessions.release(it); if (awaitRelease) drop.join() }
            }
        }
    }

    private fun checkProfile(id: String) { if (container.currentProfile.id.value?.value != id) fail(ErrorCode.PROFILE_CHANGED) }

    /**
     * The current viewing and preparation stay until the arguments hold. What is known is checked before
     * the command is accepted; a release never inspected is read first, inside the operation.
     */
    private suspend fun play(command: Command, client: ClientInfo, profileId: String): CommandOutcome {
        val asked = command.args as? PlayReleaseArgs
        val knownFiles = asked?.let { inspectedFiles[it.releaseId] }
        if (knownFiles != null && asked.fileId !in knownFiles) fail(ErrorCode.NOT_FOUND)
        val validated = remotePlayRoute(command, "") { id, source ->
            val candidate = release(id, source, (command.args as PlayReleaseArgs).mediaKey)
            inspectedHashes[id] ?: candidate.infoHash?.hex
        }.let { route -> if (command.args is PlayAutoArgs) route.copy(auto = container.settings.current().autoPick.enabled) else route }
        val unchecked = asked?.takeIf { knownFiles == null }?.let { it to release(it.releaseId, it.sourceId, it.mediaKey) }
        checkProfile(profileId)
        val order = playOrder.incrementAndGet()
        val op = operations.start(command, client.clientId) { operation ->
            container.cancelWithProfile(currentCoroutineContext().job)
            val route = validated.copy(remoteOperationId = operation)
            if (unchecked == null) launchOnTv(command, route, operation, order, profileId)
            else try {
                checkingPlays[operation] = order
                operations.progress(operation, "metadata")
                val (args, source) = unchecked
                inspecting(args.releaseId, source, awaitRelease = false) { metadata ->
                    if (metadata.videoFiles.none { it.id.value.toString() == args.fileId }) fail(ErrorCode.NOT_FOUND)
                    launchOnTv(command, route, operation, order, profileId)
                }
            } finally { checkingPlays.remove(operation) }
        }
        return CommandOutcome.Accepted(command.id, op)
    }

    /** Takes the TV over for a checked play and waits for the phone's answer. The latest accepted play wins. */
    private suspend fun launchOnTv(command: Command, route: Sources, operation: String, order: Long, profileId: String): CommandResult? {
        val completion = CompletableDeferred<String?>()
        try {
            launchLock.withLock {
                if (order < launchedOrder) throw CancellationException("A newer play took the TV over")
                checkProfile(profileId)
                launchedOrder = order
                checkingPlays.remove(operation)
                checkingPlays.forEach { (older, accepted) -> if (accepted < order) operations.cancel(older) }
                pendingPlay.getAndSet(operation)?.let { operations.cancelAndJoin(it); navigation.cancel(it) }
                preparations[operation] = Preparation(profileId, completion)
                operations.progress(operation, "queued")
                navigation.submit(RemoteNavigationRequests.Request(route, profileId))
            }
            val session = completion.await() ?: return null
            return if (command.args is PlayAutoArgs) PlayAutoResult(session) else PlayReleaseResult(session)
        } finally {
            preparations.remove(operation)
            pendingPlay.compareAndSet(operation, null)
        }
    }

    /** Collected by the mounted sources route; uses exactly its existing pick/file pipeline. */
    internal suspend fun observePreparation(operation: String, vm: SourcesViewModel, route: Sources) =
        observePreparation(operation, vm.selection, vm.auto, route)

    internal suspend fun observePreparation(operation: String, selection: TorrentSelection, autoState: StateFlow<AutoRun?>, route: Sources) {
        val preparation = preparations[operation]
        try {
            preparation?.let { checkProfile(it.profileId) }
            // Once per operation: the screen composes again after activity recreation or a page above it.
            if (route.releaseId != null && startedReleases.add(operation)) startRelease(selection, route)
            if (preparation == null) return
            combine(selection.state, autoState) { selected, auto -> selected to auto }.first { (selected, auto) ->
                checkProfile(preparation.profileId)
                operations.progress(operation, when (selected) {
                    is TorrentSelectionState.Opening -> "metadata"
                    is TorrentSelectionState.Preparing -> "buffering"
                    is TorrentSelectionState.Ready -> "player"
                    else -> "picking"
                })
                if (selected is TorrentSelectionState.Failed || auto is AutoRun.Failed) fail(ErrorCode.UNREACHABLE)
                // The TV keeps its file list: after Back it is the user's, and a wrong file ID leaves the choice there.
                if (selected is TorrentSelectionState.Files && route.fileId != null &&
                    selected.metadata.videoFiles.none { it.id.value.toString() == route.fileId }) fail(ErrorCode.NOT_FOUND)
                val manual = selected is TorrentSelectionState.Files || selected == TorrentSelectionState.Idle && auto == null
                val external = selected is TorrentSelectionState.Ready && container.settings.current().playerPackage != null
                if (manual || external) {
                    operations.progress(operation, if (external) "external" else "manual")
                    preparation.result.complete(null)
                }
                manual || external || selected is TorrentSelectionState.Ready
            }
            if (preparation.result.isCompleted) return
            val entry = container.activePlayback.active.filterNotNull().first { it.media.key == route.mediaKey }
            preparation.result.complete(entry.sessionId)
        } catch (e: CancellationException) {
            preparation?.result?.cancel(e)
            throw e
        } catch (e: Exception) { preparation?.result?.completeExceptionally(e) }
    }

    internal fun startRelease(selection: TorrentSelection, route: Sources) {
        val source = release(route.releaseId!!, route.sourceId!!, route.mediaKey)
        val id = mediaId(route.mediaKey)
        selection.select(source, TorrentFileId(route.fileId!!.toInt()), resolveEpisodes = { metadata, file ->
            // A movie or a single video launches as on the TV: the sources screen binds it (singleFileEpisode).
            if (id.type != app.plasmatv.core.model.media.MediaType.SERIES ||
                metadata.videoFiles.filterNot { it.isSample }.singleOrNull() == file) null else {
                val row = EpisodePlan.rows(id, metadata.infoHash, metadata.videoFiles, container.history.observeEpisodeFiles(id).first(),
                    source.seasons, listOfNotNull(metadata.name, source.title),
                    manual = container.history.observeManualEpisodeFiles(id, metadata.infoHash).first())
                    .firstOrNull { it.file.id == file.id && it.canPlayAsEpisode }
                val refs = row?.episodeRefs.orEmpty()
                // As the file list does: only a match not bound yet is recorded, and a failed write does not stop playback.
                if (row != null && row.manual.isEmpty() && row.confirmed == null && refs.size == 1) {
                    try { container.history.confirmEpisodeFiles(id, mapOf(row.source to refs.single())) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { }
                }
                refs
            }
        })
    }

    private suspend fun playbackCommand(args: PlaybackCommandArgs, confirmed: Boolean): PlaybackCommandResult = withContext(Dispatchers.Main.immediate) {
        validatePlaybackCommand(args, container.activePlayback.active.value?.sessionId, confirmed)
        val entry = container.activePlayback.active.value?.takeIf { it.sessionId == args.sessionId } ?: fail(ErrorCode.STALE_PLAYBACK_SESSION)
        val controller = entry.controller
        if (args.action in setOf(PlaybackAction.play, PlaybackAction.pause, PlaybackAction.seek, PlaybackAction.seekBy) && controller.state.value.player == null)
            return@withContext PlaybackCommandResult(false)
        when (args.action) {
            PlaybackAction.play -> controller.play()
            PlaybackAction.pause -> controller.pause()
            PlaybackAction.seek -> controller.seekTo(requireNotNull(args.positionMs).also { require(it >= 0) })
            PlaybackAction.seekBy -> controller.seekTo(relativePosition(controller.state.value.positionMs,
                requireNotNull(args.offsetMs), controller.state.value.durationMs))
            PlaybackAction.audio, PlaybackAction.subtitles -> {
                if (args.action == PlaybackAction.subtitles && args.trackId == null) controller.subtitlesOff()
                else {
                    val kind = if (args.action == PlaybackAction.audio) TrackKind.AUDIO else TrackKind.TEXT
                    val track = controller.state.value.tracks.firstOrNull { it.key == args.trackId && it.kind == kind && it.supported }
                        ?: fail(ErrorCode.BAD_REQUEST)
                    controller.selectTrack(track)
                }
            }
            PlaybackAction.next -> if (!entry.next()) fail(ErrorCode.NOT_FOUND)
            PlaybackAction.stop -> {
                if (!confirmed) fail(ErrorCode.CONFIRMATION_REQUIRED)
                container.activePlayback.unregister(entry)
                entry.stop()
            }
        }
        PlaybackCommandResult(true)
    }
}

/**
 * A60-6 FIX (F3): wiring of release inspection — key construction and the infohash fallback —
 * extracted from [RemoteBackendImpl.inspectRelease] so JVM tests verify that single-flight is
 * actually used and that the engine/locator binding holds. Parallel identical inspections of one
 * torrent join one load; a different engine target or locator starts a new load instead of joining a
 * stale one. A locator without an infohash cannot be safely matched across requests, so it is read on
 * its own and never joined. The caller always receives the loaded value.
 */
internal suspend fun <T> inspectReleaseWithFlights(
    flights: InspectionFlights,
    source: SourceCandidate,
    mediaKey: String,
    engine: Any,
    load: suspend () -> T,
): T {
    val infoHash = source.infoHash?.hex ?: return load()
    return flights.await(InspectionKey(source.providerId.value, source.sourceId, mediaKey, infoHash, engine)) {
        load()
    }
}

internal const val PHONE_STATS_INTERVAL_MS = 2_000L

/**
 * A60-3: phone stats subscription follows actual connected WebSocket `/api/events` clients, not
 * `output.subscriptionCount` (which `TransportState` keeps > 0 whenever the server is running).
 */
internal fun phoneStatsSubscribed(remoteServer: RemoteServerController): Flow<Boolean> =
    remoteServer.state.map { it.connectedDeviceIds.isNotEmpty() }.distinctUntilChanged()

internal suspend fun collectPhoneStats(
    hasConnectedClients: Flow<Boolean>,
    statsAt: (Long) -> Flow<app.plasmatv.core.model.torrent.TorrentStats?>,
    latestStats: MutableStateFlow<app.plasmatv.core.model.torrent.TorrentStats?>,
    intervalMs: Long = PHONE_STATS_INTERVAL_MS,
) {
    hasConnectedClients.distinctUntilChanged().collectLatest { subscribed ->
        if (subscribed) statsAt(intervalMs).collect { latestStats.value = it }
        else latestStats.value = null
    }
}

/**
 * REV-A60-5-2 (P3-2): phone `library.continue` airing read with language/configuration guard,
 * extracted from [RemoteBackendImpl] so JVM tests verify that language mismatch and in-flight
 * configuration switches are guarded the same way as the TV home shelf.
 */
internal suspend fun fetchRemoteAiring(
    cache: app.plasmatv.tv.data.recommendations.SeriesAiringCache,
    series: MediaId,
    expectedLanguage: String,
    isCurrent: () -> Boolean,
    load: suspend () -> app.plasmatv.core.model.media.MediaDetails,
): app.plasmatv.tv.data.recommendations.SeriesAiring =
    cache.get(
        series = series,
        allowStale = true,
        expectedLanguage = expectedLanguage,
        isCurrent = isCurrent,
        load = load,
    )

/**
 * REV-P2-BATCH-A60 (F2): optional airing resolution for phone `library.continue`.
 * - A catalog configuration change mid-flight skips this optional airing entry instead of
 *   aborting the entire `library.continue` response (watch positions stay intact).
 * - Caller coroutine cancellation and active profile switches propagate as [CancellationException].
 */
internal suspend fun fetchRemoteAiringOrNull(
    cache: app.plasmatv.tv.data.recommendations.SeriesAiringCache,
    series: MediaId,
    expectedLanguage: String,
    isProfileCurrent: () -> Boolean,
    isConfigCurrent: () -> Boolean,
    load: suspend () -> app.plasmatv.core.model.media.MediaDetails,
): app.plasmatv.tv.data.recommendations.SeriesAiring? = try {
    fetchRemoteAiring(
        cache = cache,
        series = series,
        expectedLanguage = expectedLanguage,
        isCurrent = { isProfileCurrent() && isConfigCurrent() },
        load = load,
    )
} catch (e: CancellationException) {
    kotlinx.coroutines.currentCoroutineContext().ensureActive()
    if (!isProfileCurrent()) throw e
    null
} catch (_: Exception) {
    null
}
