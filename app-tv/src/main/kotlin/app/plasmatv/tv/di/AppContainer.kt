package app.plasmatv.tv.di

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.source.SearchCoordinator
import app.plasmatv.core.model.source.SearchRuntimeState
import app.plasmatv.core.model.source.SearchServer
import app.plasmatv.core.model.source.SearchServerType
import app.plasmatv.core.model.torrent.TorrentEngine
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.providers.catalog.tmdb.TmdbCatalogProvider
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.data.TmdbKind
import app.plasmatv.tv.data.services.TmdbRouteResolver
import app.plasmatv.tv.data.tmdbConfigFrom
import app.plasmatv.tv.data.tmdbImageRouting
import app.plasmatv.core.torrentsearch.DefaultSearchCoordinator
import app.plasmatv.core.torrentsearch.SearchEndpoint
import app.plasmatv.providers.torrentsearch.jacred.JacredSearchAdapters
import app.plasmatv.providers.torrentsearch.jackett.JackettSearchAdapters
import app.plasmatv.core.torrentsearch.SearchServerAdapters
import app.plasmatv.core.torrentsearch.SearchRuntimeStore
import app.plasmatv.engine.torrserver.TorrServerConfig
import app.plasmatv.engine.torrserver.TorrServerEngine
import app.plasmatv.engine.torrserver.TorrServerSettings
import app.plasmatv.engine.torrserver.TorrServerSettingsClient
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.jacredServers
import app.plasmatv.tv.data.tmdbImageBase
import app.plasmatv.tv.data.tmdbApiCacheSuffix
import app.plasmatv.tv.data.FRESH_READ_WINDOW_MS
import app.plasmatv.tv.data.FreshReadCache
import app.plasmatv.tv.data.SecretStore
import app.plasmatv.tv.data.SettingsRepository
import app.plasmatv.tv.data.TmdbCredentials
import app.plasmatv.tv.data.TorrServerTarget
import app.plasmatv.core.catalog.BackgroundCatalogLoad
import app.plasmatv.core.catalog.CatalogAdapters
import app.plasmatv.core.catalog.CatalogRegistration
import app.plasmatv.providers.sync.googledrive.GoogleDriveProvider
import app.plasmatv.providers.sync.googledrive.GoogleTokenVault
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.providers.sync.onedrive.OneDriveProvider
import app.plasmatv.providers.sync.onedrive.OneDriveTokenVault
import app.plasmatv.providers.sync.yandexdisk.YandexDiskProvider
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.*
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.core.model.recommendations.CollectionSource
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import app.plasmatv.tv.data.recommendations.PlaybackActivity
import app.plasmatv.tv.data.recommendations.RecommendationsRepository
import app.plasmatv.tv.data.recommendations.RoomRecoStore
import app.plasmatv.tv.playback.TorrentSessionHolder
import java.util.concurrent.TimeUnit
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.tv.data.profile.CurrentProfile
import app.plasmatv.tv.data.profile.ProfileRepository
import app.plasmatv.tv.data.profile.WatchNextPublisher
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import app.plasmatv.core.network.NetworkCounters
import okhttp3.OkHttpClient

/**
 * Manual dependency container. Provider configuration follows current device settings.
 */
class AppContainer(context: Context) {
    internal val applicationContext: Context = context.applicationContext
    internal val constrainedPlaybackDevice by lazy { app.plasmatv.tv.playback.constrainedTv(applicationContext) }
    private val database = HistoryDatabase.open(context)
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        if (e is app.plasmatv.core.sync.SyncFailure) sync.reportFailure(e)
        else Thread.currentThread().uncaughtExceptionHandler.uncaughtException(Thread.currentThread(), e)
    })
    val sync = syncRuntime(database, appScope)
    /** Единый источник свежести данных (SYNC-FRESHNESS-CORE, решение владельца 2026-12-16): из статусов
      *  обмена, сети и времени возвращения на передний план — без второго планировщика. */
    val freshness = app.plasmatv.core.sync.SyncFreshnessTracker(appScope, sync.status, sync.networkAvailable, sync.foregroundAt)
    /** Фазы индикатора в rail (ДС 7.8): задержка появления, «Обновлено» и «Нет связи» только после видимой «Синхронизации…». */
    val syncIndicator = app.plasmatv.tv.ui.sync.SyncIndicatorController(appScope, freshness.state)
    val ioDispatcher = Dispatchers.IO

    init {
        if (app.plasmatv.tv.BuildConfig.DEBUG) {
            NetworkCounters.shared.log = { android.util.Log.d("PlasmaNet", it) }
        }
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .eventListenerFactory(NetworkCounters.shared.httpEvents)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Sync-only client: same timeouts, plus one log line per call (method, host, code, duration) to
     * `PlasmaSync` — see [app.plasmatv.tv.data.sync.SyncHttpLogging]. The shared client stays silent.
     * Per-host call slots cover the bounded parallel windows of connect-side journal reads. */
    private val syncHttpClient: OkHttpClient = httpClient.newBuilder()
        .addInterceptor(app.plasmatv.tv.data.sync.SyncHttpLogging())
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = app.plasmatv.core.sync.TRANSFER_PARALLELISM })
        .build()

    init { app.plasmatv.core.sync.SyncTrace.sink = { app.plasmatv.tv.data.sync.SyncLog.info(it) } }

    val updates = app.plasmatv.tv.data.update.UpdateRepository.create(context, httpClient, appScope)

    /** TorrServer calls: `get` while metadata arrives can be slow on few peers. */
    private val torrServerClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    /**
     * Signed service manifest (TMDB API/image mirrors + JacRed servers): the bundled APK copy, a
     * throttled remote refresh (GitHub Pages, then jsDelivr), and the last good device cache. The
     * embedded public key verifies every copy; a copy older than the held one is rejected.
     */
    val serviceManifests = app.plasmatv.tv.data.services.ServiceManifestRepository(
        bundled = ::bundledServiceManifest,
        remote = app.plasmatv.tv.data.services.PagesFirstManifestFetcher(httpClient, ioDispatcher),
        cache = app.plasmatv.tv.data.services.DataStoreManifestCache(applicationContext),
        io = ioDispatcher,
    )

    /** The signed pair bundled into the APK assets, or null when this build carries none. */
    private fun bundledServiceManifest(): Pair<ByteArray, ByteArray>? {
        val assets = applicationContext.assets
        return try {
            // The bundled signature is base64 text (possibly with a trailing newline); verify sees exact bytes.
            val signature = assets.open("services.json.sig").use {
                java.util.Base64.getDecoder().decode(it.readBytes().decodeToString().trim())
            }
            assets.open("services.json").use { it.readBytes() } to signature
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    val currentProfile = CurrentProfile(initial = null, beforeChange = ::cancelProfileWork)
    val profiles = ProfileRepository(database, currentProfile)
    val mediaIdentity = app.plasmatv.tv.data.MediaIdentityRepository(database)
    val favorites = app.plasmatv.tv.data.FavoritesRepository(context, currentProfile, database, mediaIdentity, ::configuredCatalogNamespaces)
    val settings = SettingsRepository(context, SecretStore(), ioDispatcher, currentProfile, database,
        serviceManifests = serviceManifests.snapshot.map { it?.manifest }.onStart { serviceManifests.awaitLocal() },
        builtinSearchServers = ::builtinSearchServers)

    private val tmdbImageRoute = kotlinx.coroutines.flow.MutableStateFlow<app.plasmatv.tv.data.services.TmdbImageRouting?>(null)
    internal val tmdbImages = app.plasmatv.tv.data.services.TmdbImageFailover(httpClient) {
        checkNotNull(tmdbImageRoute.value)
    }

    internal val tmdbImageRoutingState: kotlinx.coroutines.flow.StateFlow<app.plasmatv.tv.data.services.TmdbImageRouting?>
        get() = tmdbImageRoute

    internal suspend fun currentTmdbImageRoute() = tmdbImageRoute.filterNotNull().first()

    init {
        appScope.launch {
            settings.settings.map(::tmdbImageRouting).distinctUntilChanged().collect { next ->
                val previous = tmdbImageRoute.value
                tmdbImageRoute.value = next.copy(
                    known = (next.known + previous?.known.orEmpty()).distinct(),
                    generation = (previous?.generation ?: 0) + 1,
                )
            }
        }
    }

    /** The built-in JacRed list: the verified manifest's list when present, an empty list while no copy is verified. */
    internal fun builtinSearchServers(): List<app.plasmatv.core.model.source.SearchServer> =
        serviceManifests.snapshot.value?.manifest?.jacredServers().orEmpty()
    val remoteServer = app.plasmatv.tv.remote.RemoteServerController(context, settings, appScope)
    val profileSetup = appScope.async { profiles.initialize() }
    val onboardingComplete = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)

    suspend fun activateProfile(id: ProfileId, pin: String = "", expectedRemoteRevision: Long? = null) = profiles.activate(id, pin, expectedRemoteRevision) {
        withContext(Dispatchers.Main.immediate) { closePlayback?.invoke() }
    }

    internal var closePlayback: (suspend () -> Unit)? = null
    /** Set by the releases page on top: lets go of its torrent when a phone launch covers it. */
    internal var releaseSources: (() -> Unit)? = null

    suspend fun finishOnboarding() {
        profiles.completeOnboarding()
        onboardingComplete.value = true
    }
    val torrentSessions = TorrentSessionHolder(appScope)
    val remoteNavigation = app.plasmatv.tv.remote.RemoteNavigationRequests()
    val activePlayback = app.plasmatv.tv.remote.ActivePlaybackRegistry()
    val remoteBackend by lazy { app.plasmatv.tv.remote.RemoteBackendImpl(this) }
    val tmdbCredentials = TmdbCredentials(app.plasmatv.tv.BuildConfig.TMDB_APP_KEY)
    val torrServerDiscovery = app.plasmatv.tv.data.TorrServerDiscovery(context)
    /** Local watch history + sync journal. Room opens lazily on first query, off the main thread. */
    val history = WatchHistory(database, ioDispatcher, current = currentProfile, identity = mediaIdentity, configuredNamespaces = ::configuredCatalogNamespaces)
    /** One observer per profile session, with an empty initial value on every switch. */
    val watchStates get() = profileWork().watchStates

    /** IMDb ratings for the 7.5 badges (Cinemeta); shared by the hero, the card and expanded posters. */
    val imdbRatings = app.plasmatv.tv.data.ratings.ImdbRatings(
        app.plasmatv.tv.data.ratings.CinemetaRatingSource(httpClient, ioDispatcher), appScope)
    private val b2CacheStore = app.plasmatv.providers.sync.objectstore.B2CacheStore(
        context.cacheDir.resolve("sync-b2-cache"),
        ioDispatcher = ioDispatcher,
    )
    private val googleDrive = GoogleDriveProvider(syncHttpClient, app.plasmatv.tv.BuildConfig.GOOGLE_CLIENT_ID,
            app.plasmatv.tv.BuildConfig.GOOGLE_CLIENT_SECRET, GoogleTokenVault(AndroidCredentialFile(context, "sync-google-grant.enc")),
            cacheStore = b2CacheStore)
    private val oneDrive = OneDriveProvider(syncHttpClient, app.plasmatv.tv.BuildConfig.ONEDRIVE_CLIENT_ID,
            OneDriveTokenVault(AndroidCredentialFile(context, "sync-onedrive-grant.enc")),
            cacheStore = b2CacheStore)
    private val yandexDisk = YandexDiskProvider(syncHttpClient, app.plasmatv.tv.BuildConfig.YANDEX_CLIENT_ID,
            app.plasmatv.tv.BuildConfig.YANDEX_CLIENT_SECRET,
            app.plasmatv.providers.sync.objectstore.FileTokenVault(AndroidCredentialFile(context, "sync-yandex-grant.enc")),
            AndroidCredentialFile(context, "sync-yandex-device.enc"), "Plasma TV · ${android.os.Build.MODEL}",
            cacheStore = b2CacheStore)
    val plasmaSyncProvider =
        app.plasmatv.providers.sync.plasmasync.PlasmaSyncProvider(syncHttpClient,
            app.plasmatv.providers.sync.plasmasync.PlasmaSyncTokenVault(AndroidCredentialFile(context, "sync-plasma-grant.enc")), RoomPacketCursorStore(database))
    val plasmaSyncDiscovery = app.plasmatv.tv.data.PlasmaSyncDiscovery(context, plasmaSyncProvider::check)
    val syncConnections = app.plasmatv.core.sync.SyncConnections(sync,
        RoomProviderLinks(database), buildMap {
            put(googleDrive.type, googleDrive::destination)
            put(oneDrive.type, oneDrive::destination)
            put(yandexDisk.type, yandexDisk::destination)
            put("plasma-sync", plasmaSyncProvider::destination)
        })
    val plasmaSync = PlasmaSyncController(appScope, syncConnections, plasmaSyncProvider,
        quarantined = { database.dao().hasQuarantinedState() })
    val googleSync = cloudSync(googleDrive)
    val oneDriveSync = cloudSync(oneDrive)
    val yandexSync = cloudSync(yandexDisk)
    private fun cloudSync(provider: app.plasmatv.providers.sync.objectstore.CloudProvider) =
        CloudSyncController(appScope, syncConnections, provider, quarantined = { database.dao().hasQuarantinedState() })

    /** 8b (owner decision 2026-12-10): the mandatory dataset-switch question — the watcher feeds the
      *  prompt, the root modal in [app.plasmatv.tv.ui.PlasmaShell] renders it. Covers ANY connected
      *  provider: the three cloud storages AND Plasma Sync (owner decision 2026-12-10). Durable: the
      *  route stays paused, a killed process asks again at the next launch. */
    internal val datasetSwitchPrompt = app.plasmatv.tv.data.sync.DatasetSwitchPrompt()
    internal val switchWatcher = app.plasmatv.tv.data.sync.SwitchWatcher(appScope, listOf(
        app.plasmatv.tv.data.sync.SwitchWatcher.Cloud(googleSync.providerId,
            applicationContext.getString(app.plasmatv.tv.ui.sync.CloudService.GOOGLE_DRIVE.label), googleSync),
        app.plasmatv.tv.data.sync.SwitchWatcher.Cloud(oneDriveSync.providerId,
            applicationContext.getString(app.plasmatv.tv.ui.sync.CloudService.ONEDRIVE.label), oneDriveSync),
        app.plasmatv.tv.data.sync.SwitchWatcher.Cloud(yandexSync.providerId,
            applicationContext.getString(app.plasmatv.tv.ui.sync.CloudService.YANDEX_DISK.label), yandexSync),
        app.plasmatv.tv.data.sync.SwitchWatcher.Cloud(plasmaSync.providerId,
            applicationContext.getString(R.string.sync_plasma_name), plasmaSync)))
    /** Whether the settings data-choice sheet is open: the root modal does not duplicate its question.
      *  REV-SYNC P1-2в: suppression ends WITH the sheet — [DataChoiceSheetSuppression.dispose] clears it
      *  when the settings screen is destroyed mid-sheet, which a bare flow written on sheet change leaks. */
    internal val dataChoiceSheetSuppression = app.plasmatv.tv.data.sync.DataChoiceSheetSuppression()
    /** Debug-only (SYNC-EMU): the scenario the launch extra `plasmatv.debug.switch_scenario` injects into
      *  the 8b window instead of a real cloud wait; persisted in debug preferences until answered, so a
      *  restart asks again. Never set in release (BuildConfig.DEBUG gate in MainActivity). */
    internal val debugSwitchScenario = kotlinx.coroutines.flow.MutableStateFlow<app.plasmatv.tv.data.sync.DebugSwitchScenario.Injection?>(null)
    /** Debug-only (SYNC-EMU): pretends the player is on screen, to see the 8b window wait for it. */
    internal val debugPlayerOnScreen = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Debug-only (SYNC-EMU): provider states shown on the «Синхронизация» page instead of the real flows. */
    internal val debugSyncFixture = kotlinx.coroutines.flow.MutableStateFlow<Map<String, app.plasmatv.tv.ui.sync.DebugProviderState>?>(null)
    /** Debug-only (SYNC-EMU): counted transfer progress for emulator captures (`connecting`, `N/M`, or `null`). */
    internal val debugTransferProgress = kotlinx.coroutines.flow.MutableStateFlow<app.plasmatv.core.sync.TransferProgress?>(null)
    /** Debug-only (SYNC-EMU): when true with [debugSyncFixture], settings DATA sheet previews the choice step. */
    internal val debugChoicePreview = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Settings probes and the LAN transport use the same composed application backend. */
    internal val remoteSettings: app.plasmatv.remote.protocol.RemoteBackend get() = remoteBackend

    /** Compose A53 with the application snapshot; the store guards profile writes in ProfileRepository. */
    internal fun createRemoteSettingsHandler(snapshot: suspend () -> app.plasmatv.remote.protocol.ProfileSnapshot): app.plasmatv.remote.protocol.RemoteBackend =
        app.plasmatv.tv.remote.settings.RemoteSettingsHandler(
            app.plasmatv.tv.remote.settings.ApplicationSettingsStore(this), appScope, snapshot)
    /**
     * HDR / decoder support of this TV for auto-pick; probed once, off the main thread, on first use.
     * Null when the platform did not answer: then nothing is picked rather than guessed.
     */
    val tvCapabilities = appScope.async(start = CoroutineStart.LAZY) {
        try { app.plasmatv.tv.playback.probeTvCapabilities(context.applicationContext) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
    /**
     * Passive network speed summary for AutoPick (owner decision 2026-12-16): ring of last 10
     * sessions, synced under this TV's stable fingerprint (`device-speed:<hash>`).
     */
    val networkSpeed = app.plasmatv.tv.data.NetworkSpeedStore(
        shared = app.plasmatv.tv.data.SharedData(database),
        deviceKeyProvider = { app.plasmatv.tv.data.DeviceSpeedFingerprint.forAndroid(applicationContext) },
        scope = appScope,
        linkInfo = { app.plasmatv.tv.data.readAndroidNetworkLink(applicationContext) },
        ioDispatcher = ioDispatcher,
    )
    val subtitleFetcher = app.plasmatv.tv.playback.SubtitleFetcher(torrServerClient, ioDispatcher, context.cacheDir.resolve("subtitles"))

    init {
        googleSync.start()
        oneDriveSync.start()
        yandexSync.start()
        switchWatcher.start()
        appScope.launch(ioDispatcher) {
            try { plasmaSync.restore() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Route remains local; settings can retry restoration/sign-in. */ }
        }
        // Service manifest: bundled copy serves immediately; the remote refresh is throttled and off the main thread.
        appScope.launch(ioDispatcher) {
            while (true) {
                serviceManifests.resolve()
                kotlinx.coroutines.delay(app.plasmatv.tv.data.services.ServiceManifestRepository.REFRESH_INTERVAL_MS)
            }
        }
        appScope.launch {
            onboardingComplete.value = profileSetup.await()
            var known = emptySet<ProfileId>()
            profiles.profiles.collect { list ->
                profiles.clearIfRemoved { withContext(Dispatchers.Main.immediate) { closePlayback?.invoke() } }
                val remaining = list.map { it.id }.toSet()
                for (id in known - remaining) {
                    settings.removeLocalProfile(id)
                    favorites.removeLocalProfile(id)
                }
                known = remaining
            }
        }
        appScope.launch {
            profileSetup.await()
            settings.settings
                .map { it.profileId to catalogConfiguration(it) }
                .distinctUntilChanged()
                .collect { (profileId, config) ->
                    catalogCacheReset.onConfiguration(profileId, config)
                }
        }
        appScope.launch {
            profileSetup.await()
            val publisher = WatchNextPublisher(context.applicationContext)
            val activeWatchNextConfig = java.util.concurrent.atomic.AtomicReference<Pair<ProfileId?, Pair<String, String>>?>(null)
            kotlinx.coroutines.flow.combine(currentProfile.id, onboardingComplete.filterNotNull(),
                settings.settings.map {
                    // The system launcher does not use Plasma's strict image transport or caches.
                    val posterBase = it.tmdbImageBase.takeIf { _ -> it.tmdbSources.mode == TmdbSourceMode.AUTO }
                    Triple(posterBase, catalogConfiguration(it), it)
                }.distinctUntilChanged { a, b ->
                    a.first == b.first && a.second == b.second
                }) { id, ready, (proxy, cfg, cfgSettings) ->
                Pair(id.takeIf { ready == true }, Triple(proxy, cfg, cfgSettings))
            }.distinctUntilChanged { a, b ->
                a.first == b.first && a.second.first == b.second.first && a.second.second == b.second.second
            }.collectLatest { (id, config) ->
                val (proxy, cfg, cfgSettings) = config
                val expected = id to cfg
                activeWatchNextConfig.set(expected)
                val publicationState = context.getSharedPreferences("watch-next", Context.MODE_PRIVATE)
                if (publicationState.getString("profile", null) != id?.value || id == null) publisher.clear()
                publicationState.edit().putString("profile", id?.value).apply()
                if (id != null) {
                    val scopedHistory = history.forProfile(id)
                    // REV-SMALL-BATCH-2 P3: the language protection travels with the snapshot through
                    // watchNextUpdatesFor; the wiring is pinned by WatchNextWiringTest, not rebuilt here.
                    watchNextUpdatesFor(
                        config = cfgSettings,
                        airingCache = recommendations.airing,
                        isCurrent = { activeWatchNextConfig.get() == expected },
                        loadFreshAiring = { media -> freshAiringDetails(media, cfgSettings) },
                        loadDescription = { media ->
                            withContext(BackgroundCatalogLoad) { catalog(cfgSettings).details(media).summary }
                        },
                    ).observe(scopedHistory.observeContinue(), favorites.entriesFor(id), scopedHistory.observeAll(), mediaIdentity::snapshot, { configuredCatalogNamespaces(cfgSettings) }) { update ->
                        publisher.publish(update.rows, proxy, update.news, update.preserve, update.descriptions, update.upcoming)
                    }
                }
            }
        }
        appScope.launch(ioDispatcher) {
            // Dataset keys and recovery codes of earlier builds; sync data are no longer encrypted (2026-11-23).
            context.noBackupFilesDir.listFiles { f -> f.name.startsWith("sync-access-") || f.name.startsWith("sync-group-access.enc") }
                ?.forEach { it.delete() }
        }
        // Leftovers of a killed process; live playbacks create fresh directories.
        appScope.launch(ioDispatcher) { context.cacheDir.resolve("subtitles").deleteRecursively() }
    }

    /** Device-only key/value cache of catalog answers: genre lists and the first pages of home rows (docs/18, 8.1). */
    internal val catalogStore: app.plasmatv.tv.data.recommendations.RecoStore by lazy {
        RoomRecoStore(database::dao, ioDispatcher, app.plasmatv.tv.data.home.CATALOG_CACHE_PROFILE)
    }
    /** What a stored answer depends on besides the section: adapter, catalog language and region (TMDB: [TmdbConfig.DEFAULT_REGION]). */
    internal fun homePageCache(s: AppSettings) = app.plasmatv.tv.data.home.HomePageCache(catalogStore,
        "${selectedCatalog(s).id}/${s.language}/${TmdbConfig.DEFAULT_REGION}${s.tmdbApiCacheSuffix()}/lampa-v5-${if (combinedCatalog(s)) "combined" else "single"}")

    internal fun catalogMetadataCache(s: AppSettings): app.plasmatv.tv.data.home.CatalogMetadataCache {
        val started = catalogCacheReset.revision
        return app.plasmatv.tv.data.home.CatalogMetadataCache(
            catalogStore, "${selectedCatalog(s).id}/${s.language}/${TmdbConfig.DEFAULT_REGION}${s.tmdbApiCacheSuffix()}/ratings-v3-${if (combinedCatalog(s)) "combined" else "single"}",
            app.plasmatv.tv.data.tmdbImageCandidates(s).firstOrNull()?.toString(),
            writeIfCurrent = { write -> catalogCacheReset.writeIfCurrent(started, write) },
        )
    }

    private val catalogs = CatalogAdapters(
        listOf(CatalogRegistration<AppSettings>(AdapterInfo(MediaId.TMDB, "TMDB"),
            // The manifest issuance joins the key so a newer verified manifest rebuilds the catalog with its hosts.
            configKey = { s -> app.plasmatv.tv.data.tmdbConfigurationKey(s, tmdbCredentials.effective(s.tmdbKey)) to s.kinopoiskKey.takeIf { combinedCatalog(s) } },
            create = { s ->
                val credential = tmdbCredentials.effective(s.tmdbKey)
                if (credential.isBlank()) throw CatalogException(CatalogError.NotConfigured)
                TmdbCatalogProvider(app.plasmatv.tv.data.tmdbConfigFrom(s, credential),
                    httpClient, ioDispatcher,
                    genreStore = app.plasmatv.tv.data.home.RoomGenreStore(catalogStore, "genres:${s.language}${s.tmdbApiCacheSuffix()}"),
                    kinopoiskHome = s.kinopoiskKey.takeIf { combinedCatalog(s) }?.let {
                        app.plasmatv.providers.catalog.tmdb.KinopoiskHomeProvider(it, httpClient, ioDispatcher, english = s.language.startsWith("en"))
                    })
            }),
            CatalogRegistration<AppSettings>(AdapterInfo(app.plasmatv.providers.catalog.tmdb.KinopoiskHomeProvider.NAMESPACE, "Кинопоиск"),
                configKey = { s -> s.kinopoiskKey to s.language },
                create = { s ->
                    app.plasmatv.providers.catalog.tmdb.KinopoiskHomeProvider(s.kinopoiskKey, httpClient, ioDispatcher, english = s.language.startsWith("en"))
                })),
        cacheScope = { if (currentProfile.id.value != null) profileWork().scope else appScope },
        checkConfig = { s ->
            if (s.profileId != null && s.profileId != currentProfile.id.value) throw CancellationException("Profile changed")
        },
    )
    private fun combinedCatalog(s: AppSettings) = app.plasmatv.tv.data.CatalogAvailability.combined(
        tmdbCredentials.effective(s.tmdbKey).isNotBlank(), s.kinopoiskKey.isNotBlank())
    internal fun tmdbDataRoute(s: AppSettings): kotlinx.coroutines.flow.StateFlow<okhttp3.HttpUrl?>? =
        if (tmdbCredentials.effective(s.tmdbKey).isBlank()) null
        else (catalogs.raw(MediaId.TMDB, s) as? TmdbCatalogProvider)?.lastRequestedRoute

    /**
     * Active route determination for the settings card (206): AUTO enumerates the current candidates
     * with the app's own race, DIRECT and CHOSEN probe their single host. The winner is recorded
     * into the same state the card observes, so the card and the catalog share one route; the
     * credential reaches only the API host, never an image host.
     */
    internal suspend fun resolveTmdbRoute(kind: TmdbKind, s: AppSettings): okhttp3.HttpUrl? {
        if (kind == TmdbKind.DATA) {
            val credential = tmdbCredentials.effective(s.tmdbKey)
            if (credential.isBlank()) return null
            val config = tmdbConfigFrom(s, credential)
            val winner = TmdbRouteResolver.resolve(httpClient, kind, config.apiCandidates,
                config.apiMode == TmdbSourceMode.AUTO, credential)
            winner?.let { url -> (catalogs.raw(MediaId.TMDB, s) as? TmdbCatalogProvider)?.recordProbedRoute(url) }
            return winner
        }
        val routing = tmdbImageRouting(s)
        val winner = TmdbRouteResolver.resolve(httpClient, kind, routing.candidates, routing.failover, "")
        winner?.let { url -> tmdbImages.recordProbedRoute(routing, url) }
        return winner
    }

    private fun configuredCatalogNamespaces(): kotlinx.coroutines.flow.Flow<Set<String>> =
        settings.settings.map(::configuredCatalogNamespaces).distinctUntilChanged()

    internal fun configuredCatalogNamespaces(s: AppSettings): Set<String> = buildSet {
        if (tmdbCredentials.effective(s.tmdbKey).isNotBlank()) add(MediaId.TMDB)
        if (s.kinopoiskKey.isNotBlank()) add(MediaId.KINOPOISK)
    }

    fun selectedCatalog(s: AppSettings) = catalogs.selected(app.plasmatv.tv.data.CatalogAvailability.activeNamespace(
        tmdbCredentials.effective(s.tmdbKey).isNotBlank(), s.kinopoiskKey.isNotBlank()))

    suspend fun catalog() = catalog(settings.current())
    fun catalog(s: AppSettings) = catalogs.catalog(s, selectedCatalog(s).id)

    /** Optional metadata fetched only after a detail screen has a base card. */
    internal suspend fun enrichCatalogDetails(s: AppSettings, base: MediaDetails): MediaDetails {
        val imdb = app.plasmatv.core.model.media.verifiedImdbId(base.imdbId ?: base.summary.externalImdbId)
        if (imdb != null) recordCatalogIdentity { mediaIdentity.recordVerified(base.id, imdb) }
        val tmdb = if (tmdbCredentials.effective(s.tmdbKey).isNotBlank())
            catalogs.raw(MediaId.TMDB, s) as? TmdbCatalogProvider else null
        val kp = if (s.kinopoiskKey.isNotBlank())
            catalogs.raw(MediaId.KINOPOISK, s) as? app.plasmatv.providers.catalog.tmdb.KinopoiskHomeProvider else null
        val result = app.plasmatv.providers.catalog.tmdb.CatalogDetailEnrichment(tmdb, kp).enrich(base)
        result.verifiedCounterpart?.let { other ->
            recordCatalogIdentity { mediaIdentity.recordVerifiedPair(base.id, imdb, other.id, other.externalImdbId) }
        }
        return result.details
    }

    private suspend fun recordCatalogIdentity(write: suspend () -> Unit) {
        try { write() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** Previously verified equivalent movie only. Never copy a foreign episode
     * plan onto the original source or replace the saved namespace. */
    internal suspend fun fallbackCatalogDetails(s: AppSettings, id: MediaId): MediaDetails? {
        if (id.type != app.plasmatv.core.model.media.MediaType.MOVIE) return null
        return kotlinx.coroutines.withTimeoutOrNull(4_000L) {
            try {
                val index = mediaIdentity.snapshot()
                val alternate = index.aliases(id).singleOrNull { it.namespace != id.namespace } ?: return@withTimeoutOrNull null
                val imdb = index.observations[id.key]?.singleOrNull() ?: return@withTimeoutOrNull null
                val details = catalog(s).details(alternate)
                if (details.id != alternate || app.plasmatv.core.model.media.verifiedImdbId(details.imdbId) != imdb)
                    return@withTimeoutOrNull null
                details.copy(summary = details.summary.copy(id = id, searchAliases = emptySet()),
                    seasons = emptyList(), lastAiredEpisode = null, collection = null)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
    }

    internal suspend fun detailsWithFallback(id: MediaId): MediaDetails {
        val s = settings.current()
        return try { catalog(s).details(id) }
        catch (e: CatalogException) { fallbackCatalogDetails(s, id) ?: throw e }
    }
    fun catalogConfiguration(s: AppSettings) = "${selectedCatalog(s).id}/${s.language}/${s.tmdbSources}/${s.serviceManifest?.issued}" to (tmdbCredentials.effective(s.tmdbKey) + "\u0000" + s.kinopoiskKey)

    /** Single reset point for all catalog/language-dependent caches on catalog configuration change. */
    internal val catalogCacheReset by lazy {
        app.plasmatv.tv.data.CatalogCacheReset(catalogs, catalogStore) {
            work?.recommendations?.clearCatalogCaches()
        }
    }

    /** SeriesAiringCache owns 24h Room freshness across Watch Next, home and the phone remote; fetches share the catalog cache. */
    internal suspend fun freshAiringDetails(media: MediaId, config: AppSettings? = null): MediaDetails {
        val s = config ?: settings.current()
        return catalogs.freshDetails(media.namespace, s, media, app.plasmatv.tv.data.recommendations.SeriesAiringCache.TTL_MS)
            ?: throw CatalogException(CatalogError.Unsupported)
    }

    /** A stream is being prepared or played: the recommendations stay quiet (see [RecoScheduler]). */
    val playbackActivity = PlaybackActivity()

    /** Titles related to a title, for the recommendations: reuses cached details when available, else light endpoint. */
    private suspend fun relatedSource(): RelatedTitlesSource {
        val s = settings.current()
        return RelatedTitlesSource { id ->
            catalogs.relatedSource(id.namespace, s)?.related(id).orEmpty()
        }
    }

    private suspend fun collectionSource(): CollectionSource {
        val s = settings.current()
        val tmdb = catalogs.collectionSource(MediaId.TMDB, s)
            ?: throw CatalogException(CatalogError.Unsupported)
        return object : CollectionSource {
            override suspend fun collectionIdOf(id: MediaId): Long? =
                if (id.namespace == MediaId.TMDB) tmdb.collectionIdOf(id) else null
            override suspend fun partsOf(collectionId: Long): List<MediaId> = tmdb.partsOf(collectionId)
        }
    }

    private class ProfileWork(
        val id: ProfileId,
        val scope: CoroutineScope,
        val recommendations: RecommendationsRepository,
        val watchStates: StateFlow<Map<String, app.plasmatv.design.WatchState>>,
        val models: MutableSet<Job> = java.util.concurrent.ConcurrentHashMap.newKeySet(),
    )

    private var work: ProfileWork? = null

    /** Stop foreground model loads before accepting another profile. Normal navigation still owns their lifespan. */
    internal fun cancelWithProfile(job: Job) {
        val owner = profileWork()
        owner.models += job
        job.invokeOnCompletion { owner.models.remove(job) }
    }

    val recommendations get() = profileWork().recommendations

    @Synchronized
    private fun profileWork(): ProfileWork {
        val id = currentProfile.requireId()
        work?.takeIf { it.id == id }?.let { return it }
        val scope = CoroutineScope(appScope.coroutineContext + SupervisorJob(appScope.coroutineContext[Job]))
        val boundHistory = history.forProfile(id)
        val reco = RecommendationsRepository(
            boundHistory, favorites.entriesFor(id), settings.settingsFor(id),
            RoomRecoStore(database::dao, ioDispatcher, id.value), ::relatedSource,
            { media ->
                val s = settings.current()
                val details = catalog(s).details(media)
                work?.recommendations?.noteDetails(details, language = s.language)
                details.summary.genres
            },
            ::collectionSource, scope, playbackActivity,
            catchingUp = freshness.state.map { it == app.plasmatv.core.sync.SyncFreshness.CatchingUp },
            profileGeneration = { currentProfile.id.value ?: Unit },
        )
        return ProfileWork(id, scope, reco, boundHistory.observeWatchStates()
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())).also {
            work = it
            reco.start()
        }
    }

    @Synchronized
    private fun cancelProfileWork() {
        work?.models?.forEach { it.cancel() }
        work?.scope?.cancel()
        work = null
        catalogs.reset()
    }

    private val searchServers = SearchServerAdapters(listOf(
        JacredSearchAdapters(httpClient, ioDispatcher),
        JackettSearchAdapters(httpClient, ioDispatcher),
    ))
    internal suspend fun probeSearchServer(server: SearchServer, apiKey: String) = searchServers.open(server, apiKey).probe()
    fun searchServerAcceptsApiKey(type: SearchServerType) = searchServers.acceptsApiKey(type)

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val searchCoordinator: SearchCoordinator = DefaultSearchCoordinator(
        endpoints = ::coordinatorEndpoints,
        requestScope = appScope,
        runtime = object : SearchRuntimeStore {
            override suspend fun read() = settings.searchDeviceState.first()
            override suspend fun update(transform: (SearchRuntimeState) -> SearchRuntimeState) =
                settings.updateSearchDeviceState(transform)
        },
        online = {
            connectivity?.let { manager ->
                manager.activeNetwork?.let(manager::getNetworkCapabilities)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true
        },
    )

    private suspend fun coordinatorEndpoints(): List<SearchEndpoint> =
        searchEndpoints(settings.current().searchServers.servers)

    internal suspend fun searchEndpoints(servers: List<SearchServer>): List<SearchEndpoint> {
        val keys = settings.searchServerKeysFor(servers.filterNot { it.isBuiltin })
        return searchServers.endpoints(servers, keys)
    }

    private val embeddedConfiguration = kotlinx.coroutines.sync.Mutex()
    private val embeddedEngine by lazy {
        app.plasmatv.engine.embedded.EmbeddedTorrentEngine(applicationContext,
            app.plasmatv.core.torrentsearch.HttpTorrentFileFetcher(httpClient, ioDispatcher)) {
            embeddedConfiguration.lock()
            try {
                val current = settings.current()
                val port = current.enginePort.takeIf { it > 0 } ?: java.net.ServerSocket(0).use { it.localPort }
                if (current.enginePort != port) settings.set(app.plasmatv.tv.data.SettingKeys.ENGINE_PORT, port.toString())
                current.engine.options(port, current.enginePortMapping)
            } finally { embeddedConfiguration.unlock() }
        }
    }

    suspend fun torrentEngine(): TorrentEngine = torrentEngine(settings.current())

    fun torrentEngine(s: AppSettings): TorrentEngine {
        if (s.engineMode != "external") return embeddedEngine
        val url = s.torrServerUrl.toHttpUrlOrNull() ?: throw TorrentEngineException(TorrentEngineError.Unreachable)
        return TorrServerEngine(
            TorrServerConfig(url, s.torrServerUser.takeUnless { s.torrServerPasswordNeedsReentry }?.ifBlank { null }, s.torrServerPassword.ifBlank { null }),
            torrServerClient,
            ioDispatcher,
            torrentFiles = app.plasmatv.core.torrentsearch.HttpTorrentFileFetcher(httpClient, ioDispatcher),
        )
    }

    suspend fun isTorrServerConfigured(): Boolean = settings.current().let { it.engineMode != "external" || it.torrServerUrl.toHttpUrlOrNull() != null }

    /**
     * Эффективный endpoint TorrServer по настройкам [s]: правило учётных данных то же, что у
     * [torrentEngine] (в том числе повторный ввод пароля). Снимок экрана «Параметры TorrServer»
     * привязан к цели: запись уходит только на адрес, с которого модель читалась (REV-PQ1 P0).
     */
    fun torrServerTarget(s: AppSettings) = TorrServerTarget(
        url = s.torrServerUrl,
        user = s.torrServerUser.takeUnless { s.torrServerPasswordNeedsReentry }?.ifBlank { null },
        password = s.torrServerPassword.ifBlank { null },
    )

    /**
     * A60-6 (пункт 2): кеш короткой свежести чтений настроек TorrServer по цели (адрес/учётные
     * данные). Повторные чтения подряд в пределах окна не ходят на сервер повторно; запись, сброс и
     * смена цели инвалидируют кеш.
     */
    internal val torrServerSettingsCache = FreshReadCache<TorrServerSettings>(FRESH_READ_WINDOW_MS)

    /**
     * Клиент экрана «Параметры TorrServer» для конкретного endpoint'а [target]: не читает текущие
     * настройки — снимок пишется только на адрес, с которого он прочитан (REV-PQ1 P0). Клиент
     * [torrServerClient] с увеличенным таймаутом чтения, тот же, что у [torrentEngine].
     */
    fun torrServerSettingsClient(target: TorrServerTarget): TorrServerSettingsClient {
        val url = target.url.toHttpUrlOrNull() ?: throw TorrentEngineException(TorrentEngineError.Unreachable)
        return TorrServerSettingsClient(
            TorrServerConfig(url, target.user, target.password),
            torrServerClient,
            ioDispatcher,
        )
    }

    // Run last: the command bridge accesses services declared below the first init block.
    init { remoteServer.attachBackend(remoteBackend) }
}
