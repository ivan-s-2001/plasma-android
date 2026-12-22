package app.plasmatv.tv.data.recommendations

import app.plasmatv.tv.data.currentArtwork
import app.plasmatv.tv.data.tmdbImageBase
import app.plasmatv.tv.data.tmdbApiCacheSuffix

import app.plasmatv.core.catalog.BackgroundCatalogLoad
import app.plasmatv.core.model.media.Catalog
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogSort
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.Page
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.recommendations.CollectionSource
import app.plasmatv.core.model.recommendations.RecommendationEngine
import app.plasmatv.core.model.recommendations.Recommendations
import app.plasmatv.core.model.recommendations.RelatedTitlesSource
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.FavoriteEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import app.plasmatv.tv.data.history.HistoryDao
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.RecoCacheEntity
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.data.history.WatchedEntity
import android.util.Log
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Room-backed [RecoStore]; the table is device-only and never enters the sync journal. */
internal class RoomRecoStore(private val dao: () -> HistoryDao, private val io: CoroutineDispatcher,
                             private val profileId: String) : RecoStore {
    override suspend fun get(key: String) = withContext(io) { dao().recoCache(key, profileId)?.let { it.json to it.updatedAtMs } }
    override suspend fun put(key: String, json: String, atMs: Long) = withContext(io) { dao().putRecoCache(RecoCacheEntity(key, json, atMs, profileId)) }
    override suspend fun delete(key: String) = withContext(io) { dao().deleteRecoCache(key, profileId) }
    override suspend fun prune(prefix: String, olderThanMs: Long) = withContext(io) { dao().pruneRecoCache(prefix, olderThanMs, profileId) }
    override suspend fun trimNewest(prefix: String, limit: Int) = withContext(io) { dao().trimRecoCache(prefix, limit, profileId) }
    override suspend fun deleteByPrefix(prefix: String) = withContext(io) { dao().deleteRecoCacheByPrefix(prefix, profileId) }
    override suspend fun clear() = withContext(io) { dao().deleteProfileCache(profileId) }
}

/** A personal part of the catalog sort and the number TMDB reports for the query. */
class ForYouPart(val items: List<MediaSummary>, val totalResults: Int?, val refreshError: CatalogError? = null)

/** Numbers behind the recommendations for the debug block in «О приложении» and for measuring on a TV. */
class RecoDebug(
    val profileExists: Boolean,
    /** Anchors with their decayed weights, strongest first. */
    val anchors: List<Pair<String, Double>>,
    val seenCount: Int,
    val genreTop: List<Pair<String, Double>>,
    val shownCount: Int,
    val poolCount: Int,
    val computedAtMs: Long?,
    val lastDurationMs: Long?,
    val lastRequests: Int?,
    val playing: Boolean,
    val collectionsKnown: Int = 0,
    val collectionsPending: Boolean = false,
)

/**
 * «Рекомендуем вам» and the «Для вас» sort (docs/29-recommendations.md). Everything is computed on the
 * device from the history and bookmarks that sync already carries; only the two settings are shared.
 *
 * When it runs is [RecoScheduler]'s business: not while a stream plays, after it with a grace, once after launch with a
 * short delay, at once after a setting. A calculation is needed when the profile changed in a way that matters, a setting
 * changed, or the result is older than [STALE_MS]; at most every [MIN_INTERVAL_MS] otherwise. [latest] is the last stored
 * result and [visible] its row without what the user has seen since: screens decide when to show a new one (never under focus).
 */
class RecommendationsRepository internal constructor(
    private val historyFlow: Flow<Pair<List<ProgressEntity>, List<WatchedEntity>>>,
    private val favorites: Flow<List<FavoriteEntry>>,
    private val settings: Flow<AppSettings>,
    private val store: RecoStore,
    private val source: suspend () -> RelatedTitlesSource,
    private val genresOf: suspend (MediaId) -> List<String>?,
    /** Where collections are learned from (TMDB); asked only by [CollectionResolver] in the background. */
    private val collections: suspend () -> CollectionSource,
    private val scope: CoroutineScope,
    private val playback: PlaybackActivity,
    /** «Догоняем» (решение владельца 2026-12-16, [app.plasmatv.core.sync.SyncFreshnessTracker]): первый
      *  пересчёт процесса ждёт его конца, чтобы не считаться по устаревшей истории до прихода обмена. */
    private val catchingUp: Flow<Boolean> = flowOf(false),
    private val clock: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val profileGeneration: () -> Any = { Unit },
) {
    internal constructor(
        history: WatchHistory,
        favorites: Flow<List<FavoriteEntry>>,
        settings: Flow<AppSettings>,
        store: RecoStore,
        source: suspend () -> RelatedTitlesSource,
        genresOf: suspend (MediaId) -> List<String>?,
        collections: suspend () -> CollectionSource,
        scope: CoroutineScope,
        playback: PlaybackActivity,
        catchingUp: Flow<Boolean> = flowOf(false),
        clock: () -> Long = System::currentTimeMillis,
        monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
        profileGeneration: () -> Any = { Unit },
    ) : this(history.observeAll(), favorites, settings, store, source, genresOf, collections, scope, playback, catchingUp, clock, monotonicMs, profileGeneration)
    @Volatile private var latestConfigKey: String = ""
    @Volatile private var latestLanguage: String? = null
    /** Franchises learned so far, kept for good: lets anchors merge and caps a franchise in the row. */
    val collectionIndex = CollectionIndex(store, clock)
    private val kick = MutableStateFlow(0)
    private var kickScheduled = false
    private var collectionsPending = false
    /** Series data of «Продолжить просмотр»: a day on the device, guarded by active configuration generation. */
    val airing = SeriesAiringCache(
        store,
        clock = clock,
        configGeneration = { latestConfigKey to profileGeneration() },
        language = { latestLanguage },
    )

    private val _latest = MutableStateFlow<Recommendations?>(null)
    /** Last result; null without a profile, with the switch off, or before the first calculation ever finished. */
    val latest: StateFlow<Recommendations?> = _latest.asStateFlow()
    private val _initialEvaluationComplete = MutableStateFlow(false)
    /** Includes a valid cached result and a completed attempt that kept the cache. */
    val initialEvaluationComplete: StateFlow<Boolean> = _initialEvaluationComplete.asStateFlow()
    private val _available = MutableStateFlow<Boolean?>(null)
    /** «Для вас» can be chosen: switch on and a profile exists. Null until the history was read once. */
    val available: StateFlow<Boolean?> = _available.asStateFlow()
    private val _debug = MutableStateFlow<RecoDebug?>(null)
    val debug: StateFlow<RecoDebug?> = _debug.asStateFlow()

    @Volatile private var seen: Set<MediaId> = emptySet()
    private var stored: StoredReco? = null
    private var lastRunMs = 0L
    private var lastDurationMs: Long? = null
    private var lastRequests: Int? = null
    /** Cards the app has loaded anyway (home, details): their genres and titles cost no request here. */
    private val known = java.util.concurrent.ConcurrentHashMap<MediaId, MediaSummary>()

    /** The sort the user picked this session; null: the default («Для вас» when available). Lives until the app exits. */
    @Volatile var sessionSort: CatalogSort? = null

    /** The row for the home screen: the last result without the titles seen since it was calculated. */
    fun visible(): List<MediaSummary> = _latest.value?.shown.orEmpty().filter { it.id !in seen }

    /** Remembers cards that were loaded for another reason; their genres replace extra requests in the next calculation. */
    fun noteTitles(items: Collection<MediaSummary>, language: String? = null) {
        val active = latestLanguage ?: return
        if (language != null && language != active) return
        items.filter { it.genres.isNotEmpty() }.forEach { known[it.id] = it }
    }

    /** Card details loaded for another reason: genres and the collection of a movie are learned without a request. */
    fun noteDetails(details: MediaDetails, language: String? = null) {
        noteTitles(listOf(details.summary), language)
        collectionIndex.noteDetails(details)
        scope.launch { collectionIndex.save() }
    }

    private data class ConfigSlice(
        val useHistory: Boolean,
        val resetAt: Long,
        val language: String,
        val tmdbSources: app.plasmatv.tv.data.TmdbSources,
        val catalogAdapter: String,
        val keyHash: Int,
        val manifestIssued: java.time.Instant?,
        val sourceScope: String,
    ) {
        val settingsKey: String get() = recoSettingsKey(useHistory, resetAt, language, manifestIssued) + sourceScope
        val configKey: String get() = "$catalogAdapter|$language|$tmdbSources|$keyHash|$manifestIssued$sourceScope"
    }

    private class Snapshot(
        val inputs: RecoInputs,
        val useHistory: Boolean,
        val signature: String,
        val settingsKey: String,
        val language: String,
        val configKey: String,
        val sourceScope: String,
        val manifestIssued: java.time.Instant?,
        val favoriteGenres: Map<MediaId, List<String>>,
    )

    fun start() {
        scope.launch {
            stored = store.get(RESULT_KEY)?.let { RecoJson.decode(it.first) }?.takeIf { it.version == RecoCalculator.ALGORITHM_VERSION }
            val initialSettings = settings.first()
            latestLanguage = initialSettings.language
            val initialConfig = ConfigSlice(
                initialSettings.recoUseHistory, initialSettings.recoResetAtMs, initialSettings.language,
                initialSettings.tmdbSources, initialSettings.catalogAdapter, 31 * initialSettings.tmdbKey.hashCode() + initialSettings.kinopoiskKey.hashCode(),
                initialSettings.serviceManifest?.issued, initialSettings.tmdbApiCacheSuffix(),
            )
            latestConfigKey = initialConfig.configKey
            if (initialSettings.recoUseHistory && stored?.signature?.substringAfter('#') == initialConfig.settingsKey) {
                _latest.value = stored?.toRecommendations()?.takeIf { it.shown.isNotEmpty() }
            }
            collectionIndex.load()
            publishDebug(null)
            // [kick] re-reads the same state: the follow-up round of the collection stage runs through the same gates as any other.
            val snapshots = combine(historyFlow, favorites,
                settings.map {
                    ConfigSlice(it.recoUseHistory, it.recoResetAtMs, it.language, it.tmdbSources, it.catalogAdapter, 31 * it.tmdbKey.hashCode() + it.kinopoiskKey.hashCode(), it.serviceManifest?.issued, it.tmdbApiCacheSuffix())
                }.distinctUntilChanged(), kick) { (progress, watched), favs, cfg, _ ->
                if (latestConfigKey.isNotEmpty() && latestConfigKey != cfg.configKey) clearCatalogCaches()
                latestLanguage = cfg.language
                latestConfigKey = cfg.configKey
                val inputs = RecoActivities.build(progress, watched, favs, cfg.resetAt)
                Snapshot(
                    inputs = inputs,
                    useHistory = cfg.useHistory,
                    signature = signature(inputs, cfg.useHistory, cfg.resetAt, cfg.language, cfg.manifestIssued) + cfg.sourceScope,
                    settingsKey = cfg.settingsKey,
                    language = cfg.language,
                    configKey = cfg.configKey,
                    sourceScope = cfg.sourceScope,
                    manifestIssued = cfg.manifestIssued,
                    favoriteGenres = favs.associate { it.summary.id to it.summary.genres },
                )
            }
            // Something is stored: the launch is busy enough, the new calculation can wait a little.
            RecoScheduler<Snapshot>(playback.playing, monotonicMs, startDelayMs = if (stored != null) STARTUP_DELAY_MS else 0)
                .run(snapshots, ::local, { s -> stored?.signature?.substringAfter('#')?.let { it != s.settingsKey } == true }, ::evaluate)
        }
    }

    /** Cheap and local: the catalog default and the row must not wait for the grace or the network. */
    private fun local(snapshot: Snapshot) {
        seen = snapshot.inputs.seen
        val profile = RecommendationEngine.profile(snapshot.inputs.activities, clock(), collectionIndex::collectionOf)
        _available.value = snapshot.useHistory && profile.exists
        if (!snapshot.useHistory) _latest.value = null
        publishDebug(profile)
    }

    private suspend fun evaluate(snapshot: Snapshot) {
        if (!snapshot.useHistory) {
            clear()
            _initialEvaluationComplete.value = true
            return
        }
        // Щель 1 исследования (§5.2, вариант 2; решение владельца 2026-12-16): первый пересчёт процесса не
        // должен успеть на устаревшей локальной истории до прихода обмена — иначе свежая история ждёт
        // MIN_INTERVAL_MS. «Догоняем» завершается успехом или ошибкой любого включённого маршрута,
        // поэтому ожидание завершается; пересчёт выполняется один раз, уже по свежей истории.
        if (lastRunMs == 0L && catchingUp.first()) catchingUp.first { !it }
        val now = clock()
        val previous = stored?.takeIf {
            snapshot.sourceScope.isEmpty() || it.signature.substringAfter('#') == snapshot.settingsKey
        }
        val upToDate = previous != null && previous.signature == snapshot.signature && now - previous.computedAtMs < STALE_MS
        val usable = if (!upToDate) {
            // A setting is an explicit action and applies at once; history changes wait for the interval.
            val settingsChanged = previous == null || previous.signature.substringAfter('#') != snapshot.settingsKey
            val wait = lastRunMs + MIN_INTERVAL_MS - now
            if (!settingsChanged && lastRunMs > 0 && wait > 0) delay(wait)
            lastRunMs = clock()
            calculate(snapshot, previous)
        } else true
        currentCoroutineContext().ensureActive()
        _initialEvaluationComplete.value = true
        if (!usable) return
        if (upToDate && !hasUnresolvedCollections(snapshot)) { collectionsPending = false; return }
        resolveCollections(snapshot)
        // The profile as the calculation saw it: with the collections learned meanwhile.
        publishDebug(RecommendationEngine.profile(snapshot.inputs.activities, clock(), collectionIndex::collectionOf))
    }

    /** One calculation with what is known; false when there is nothing to build on (no profile, no candidates). */
    private suspend fun calculate(snapshot: Snapshot, previous: StoredReco?): Boolean {
        val started = monotonicMs()
        val startedProfile = profileGeneration()
        fun isCurrentGeneration() = latestConfigKey == snapshot.configKey && profileGeneration() == startedProfile
        val calculator = RecoCalculator(
            store = store,
            source = RelatedTitlesSource { withContext(BackgroundCatalogLoad) { source().related(it) } },
            genresOf = { media -> withContext(BackgroundCatalogLoad) { genresOf(media) } },
            clock = clock,
            language = snapshot.language,
            isCurrentGeneration = ::isCurrentGeneration,
            manifestIssued = snapshot.manifestIssued,
            sourceScope = snapshot.sourceScope,
        )
        val outcome = try {
            calculator.compute(snapshot.inputs, snapshot.favoriteGenres + known.mapValues { it.value.genres }, previous, LocalDate.now(),
                snapshot.signature, collectionIndex::collectionOf)
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!isCurrentGeneration()) return false
            RecoOutcome.KeepPrevious
        } catch (_: Exception) { RecoOutcome.KeepPrevious }
        val took = monotonicMs() - started
        if (!isCurrentGeneration()) return false
        when (outcome) {
            is RecoOutcome.Computed -> {
                stored = outcome.result
                store.put(RESULT_KEY, RecoJson.encode(outcome.result), outcome.result.computedAtMs)
                _latest.value = outcome.result.toRecommendations()
                lastDurationMs = took; lastRequests = outcome.requests
                // Numbers only, no titles: this is how the time and the request count are measured on a TV.
                Log.i(TAG, "recalculated in $took ms, ${outcome.requests} TMDB requests, row ${_latest.value?.shown?.size}, pool ${_latest.value?.pool?.size}")
            }
            RecoOutcome.KeepPrevious -> Log.i(TAG, "kept the previous result (network) after $took ms")
            RecoOutcome.Nothing -> { clear(); return false }
        }
        publishDebug(null)
        return true
    }

    /**
     * The background stage (docs/29-recommendations.md, «Коллекции»): learns the collections of the strongest titles of the taste
     * and of the best candidates, [COLLECTION_BUDGET] requests per round. A round that learned something calculates again from
     * the cache (no requests) so the row uses it; more to learn schedules another round a little later.
     */
    /** Strongest titles of the taste, then the best candidates: the films whose collections matter most. Null without a result. */
    private fun collectionPriority(snapshot: Snapshot): List<MediaId>? {
        val result = _latest.value ?: return null
        val profile = RecommendationEngine.profile(snapshot.inputs.activities, clock())
        return profile.weights.filterValues { it > 0 }.entries.sortedByDescending { it.value }.take(TASTE_TITLES).map { it.key } +
            result.pool.take(CANDIDATE_TITLES).map { it.summary.id }
    }

    /** Local check, also after a restart: is there anything the background stage still has to learn? */
    private fun hasUnresolvedCollections(snapshot: Snapshot): Boolean {
        val priority = collectionPriority(snapshot) ?: return false
        return CollectionResolver(collectionIndex, NoSource).unresolved(priority) > 0
    }

    private suspend fun resolveCollections(snapshot: Snapshot) {
        val priority = collectionPriority(snapshot) ?: return
        val before = collectionIndex.size
        var interrupted = false
        val round = try { withContext(BackgroundCatalogLoad) { CollectionResolver(collectionIndex, collections()).resolve(priority, COLLECTION_BUDGET) } }
            catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                interrupted = true
                ResolveResult(requests = 0, unresolved = CollectionResolver(collectionIndex, NoSource).unresolved(priority), failed = false)
            } catch (_: Exception) { return }
        collectionsPending = round.unresolved > 0 && !round.failed
        if (round.requests > 0) Log.i(TAG, "collections: ${round.requests} TMDB requests, ${round.unresolved} still unknown, index ${collectionIndex.size} films")
        if (collectionIndex.size != before) calculate(snapshot, stored)
        if (collectionsPending && !kickScheduled) {
            kickScheduled = true
            val delayMs = if (interrupted) COLLECTION_RETRY_DELAY_MS else COLLECTION_ROUND_DELAY_MS
            scope.launch { delay(delayMs); kickScheduled = false; kick.value += 1 }
        }
    }

    private suspend fun clear() {
        stored = null
        _latest.value = null
        store.delete(RESULT_KEY)
        publishDebug(null)
    }

    /**
     * Drops all language/catalog-dependent caches of this profile: in-memory known titles,
     * stored/published recommendation result, cached related-title lists, and series airing cache.
     * User profile data (history, favorites, progress) and numeric collection IDs are untouched.
     */
    suspend fun clearCatalogCaches() {
        known.clear()
        stored = null
        _latest.value = null
        store.delete(RESULT_KEY)
        store.deleteByPrefix(RecoCalculator.RELATED_PREFIX)
        airing.clear()
        publishDebug(null)
    }

    private var lastProfile: app.plasmatv.core.model.recommendations.RecommendationProfile? = null

    private fun publishDebug(profile: app.plasmatv.core.model.recommendations.RecommendationProfile?) {
        if (profile != null) lastProfile = profile
        val p = lastProfile
        val result = _latest.value
        _debug.value = RecoDebug(
            profileExists = p?.exists == true,
            anchors = p?.anchors.orEmpty().map { (known[it.media]?.title?.let { title -> "$title · " } ?: "") + it.media.key to it.weight },
            seenCount = seen.size,
            genreTop = result?.genreProfile?.entries?.sortedByDescending { it.value }?.take(5)?.map { it.key to it.value }.orEmpty(),
            shownCount = result?.shown?.size ?: 0, poolCount = result?.pool?.size ?: 0,
            computedAtMs = stored?.computedAtMs, lastDurationMs = lastDurationMs, lastRequests = lastRequests, playing = playback.playing.value,
            collectionsKnown = collectionIndex.collections, collectionsPending = collectionsPending,
        )
    }

    /**
     * Anchors, bucketed weights and the settings: changes only when a ranking could change.
     * `seen` — хеш множества, а не размер (исследование §5.2 п.3): замена одного тайтла другим при том же
     * размере не меняет подпись, и устаревший пул продолжал бы скрывать новый тайтл и показывать снятый.
     */
    internal fun signature(inputs: RecoInputs, use: Boolean, resetAt: Long, language: String,
        manifestIssued: java.time.Instant? = null): String {
        val weights = inputs.activities.map { it.media.key + "=" + (RecommendationEngine.baseWeight(it, clock()) * 10).roundToInt() }.sorted()
        return "${weights.hashCode()}:${inputs.seen.hashCode()}#${recoSettingsKey(use, resetAt, language, manifestIssued)}"
    }

    /**
     * Personal part of the «Для вас» catalog sort: discover pages 1–3 of the current filter plus the
     * matching titles of the home calculation, ordered by the same score. Empty without a result.
     */
    suspend fun forYouPart(catalog: Catalog<AppSettings>, filter: CatalogFilter, genreName: String?): ForYouPart {
        val reco = _latest.value ?: return ForYouPart(emptyList(), null)
        val popular = filter.copy(sort = CatalogSort.POPULAR)
        val (first, more) = coroutineScope {
            val pages = (1..PERSONAL_PAGES).map { page -> async {
                try {
                    Result.success(catalog.discover(popular, page))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            } }.awaitAll()
            // The first page decides: its failure is the screen's error; later pages only add titles.
            pages.first().getOrThrow() to pages.drop(1).mapNotNull { it.getOrNull() }
        }
        val items = (first.items + more.flatMap { it.items })
        val ordered = RecommendationEngine.forCatalog(reco.pool, items, reco.genreProfile, filter, genreName, seen, LocalDate.now(), collectionIndex::collectionOf)
        val imageBase = settings.first().tmdbImageBase
        val refreshError = first.refreshError ?: more.firstNotNullOfOrNull { it.refreshError }
        return ForYouPart(ordered.map { it.currentArtwork(imageBase) }, first.totalResults, refreshError)
    }

    /** Share of each genre in the taste profile, or empty without a result: the catalog orders its genre chips by it. */
    fun genreProfile(): Map<String, Double> = _latest.value?.genreProfile.orEmpty()

    /** Never asked: [CollectionResolver.unresolved] only reads the index. */
    private object NoSource : CollectionSource {
        override suspend fun collectionIdOf(id: MediaId): Long? = null
        override suspend fun partsOf(collectionId: Long): List<MediaId> = emptyList()
    }

    private companion object {
        const val TAG = "PlasmaReco"
        const val RESULT_KEY = "result"
        const val PERSONAL_PAGES = 3
        const val STARTUP_DELAY_MS = 10_000L
        /** Collection stage: requests per round, titles looked at (taste first, then the best candidates), pause between rounds. */
        const val COLLECTION_BUDGET = 8
        const val TASTE_TITLES = 16
        const val CANDIDATE_TITLES = 30
        const val COLLECTION_ROUND_DELAY_MS = 2L * 60 * 1000
        const val COLLECTION_RETRY_DELAY_MS = 5_000L
        const val STALE_MS = 6L * 60 * 60 * 1000
        const val MIN_INTERVAL_MS = 10L * 60 * 1000
    }
}


private fun recoSettingsKey(use: Boolean, resetAt: Long, language: String, issued: java.time.Instant?): String =
    if (issued == null) "$use|$resetAt|$language" else "$use|$resetAt|$issued|$language"
