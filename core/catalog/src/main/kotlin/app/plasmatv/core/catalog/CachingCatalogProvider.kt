package app.plasmatv.core.catalog

import app.plasmatv.core.model.media.CatalogEntryState
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.CatalogFilter
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.media.CatalogSection
import app.plasmatv.core.model.media.DeferredCollectionCatalog
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.Genre
import app.plasmatv.core.model.media.MediaCollection
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.Page
import app.plasmatv.core.model.media.Subgenre
import app.plasmatv.core.model.media.isTransient
import app.plasmatv.core.model.media.mergeSearchResults
import app.plasmatv.core.network.NetworkCounters
import app.plasmatv.core.network.NetworkCounters.Operation
import app.plasmatv.core.network.NetworkCounters.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Session (process-lifetime) cache over a [CatalogProvider], in memory only.
 *
 * - Item data (details, season episodes, genres) stays until evicted; lists (rows, browse, search)
 *   are fresh for [listTtlMs].
 * - Concurrent reads of one key share a single request. The request runs in [scope], so a screen
 *   that leaves cancels only its own wait, never the load other screens are awaiting; when the last
 *   reader leaves, a request that only [ReleaseWhenUnused] readers asked for is cancelled (nobody needs the answer,
 *   the connection is freed). A request that any other reader asked for runs to its end and is cached, even if
 *   that reader gave up (a timeout of its own): its next ask finds the answer.
 * - Network failures and timeouts return expired pages with [Page.refreshError]. The cache keeps
 *   their original expiry. Other errors and cancellations propagate; the next read retries.
 *
 * The instance belongs to one provider configuration; a new credential creates a new provider and,
 * with it, an empty cache.
 */
class CachingCatalogProvider(
    private val delegate: CatalogProvider,
    private val scope: CoroutineScope,
    private val listTtlMs: Long = LIST_TTL_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val counters: NetworkCounters = NetworkCounters.shared,
    private val maxBackgroundConcurrency: Int = DEFAULT_BACKGROUND_CONCURRENCY,
) : CatalogProvider {

    override val capabilities get() = delegate.capabilities

    private class Entry(val value: Any, val updatedAtMs: Long, var stale: Boolean = false, var background: Boolean = false)

    internal val lock = Any()
    private var generation = 0L
    private val entries = LinkedHashMap<Any, Entry>(16, 0.75f, true)
    private val gateCounter = AtomicLong(0L)
    private val gateSignal = MutableStateFlow(0L)
    private var foregroundActive = 0
    private var backgroundActive = 0

    private fun notifyGate() {
        gateSignal.value = gateCounter.incrementAndGet()
    }

    private fun putEntryLocked(key: Key, entry: Entry) {
        if (maxEntries <= 0) return
        val existing = entries[key]
        if (existing != null) {
            if (!existing.background) entry.background = false
            entries[key] = entry
            return
        }
        if (entries.size < maxEntries) {
            entries[key] = entry
            return
        }
        val eldestBackground = entries.entries.firstOrNull { it.value.background }?.key
        if (eldestBackground != null) {
            entries.remove(eldestBackground)
            entries[key] = entry
        } else if (!entry.background) {
            val eldest = entries.keys.firstOrNull()
            if (eldest != null) entries.remove(eldest)
            entries[key] = entry
        }
    }

    /**
     * A request in [scope] and how many readers wait for it. [keep]: a reader that did not ask for release joined,
     * so the request is never stopped for want of readers. Otherwise the last reader to leave stops it.
     * [background]: only [BackgroundCatalogLoad] readers have asked for it so far; joining from foreground promotes it.
     */
    private class Pending(
        val deferred: Deferred<Any>,
        val generation: Long,
        val previous: Entry?,
        var completionState: CatalogEntryState<Any>? = null,
        var readers: Int = 0,
        var keep: Boolean = false,
        var background: Boolean = false,
        val partial: CompletableDeferred<Any> = CompletableDeferred(),
    )
    private val requests = mutableMapOf<Key, Pending>()

    private class PublishedUpdate(
        val generation: Long,
        val pending: Pending,
        val state: CatalogEntryState<Any>,
    )

    private class KeyObservers {
        var count = 0
        val trigger = MutableStateFlow(0L)
        val latest = MutableStateFlow<PublishedUpdate?>(null)
    }
    private val observers = mutableMapOf<Key, KeyObservers>()

    /**
     * Advance the cache generation, drop all cached entries, and cancel in-flight loads.
     * Any load that was already finishing under an earlier generation is prevented from writing back.
     */
    fun invalidateAll() {
        val (toCancel, activeObservers) = synchronized(lock) {
            generation++
            entries.clear()
            val pending = requests.values.toList().also { requests.clear() }
            pending to observers.values.toList()
        }
        activeObservers.forEach { it.latest.value = null }
        toCancel.forEach { it.deferred.cancel(CatalogCacheInvalidatedException()) }
    }

    override fun homeSections(): List<CatalogSection> = delegate.homeSections()
    override suspend fun extraHomeSections(): List<CatalogSection> = runBackground { delegate.extraHomeSections() }

    override val searchSuggestionsSectionId: String? get() = delegate.searchSuggestionsSectionId

    override suspend fun details(id: MediaId): MediaDetails = details(id, maxAgeMs = null)

    /**
     * Reads [MediaDetails] through the shared cache, treating entries older than [maxAgeMs] as expired.
     * Network failures propagate without returning stale data.
     */
    suspend fun details(id: MediaId, maxAgeMs: Long?): MediaDetails =
        cachedWithPending(Key.Details(id), maxAgeMs) { pending -> loadDetails(id, pending) }

    /**
     * Returns fresh cached [MediaDetails] or joins an already in-flight load for [id], without starting a new request.
     * Returns null when [id] is absent or when an in-flight load fails with [CatalogException].
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun peekOrJoinDetails(id: MediaId): MediaDetails? {
        val context = currentCoroutineContext()
        context.ensureActive()
        val background = context[BackgroundCatalogLoadKey] != null
        val key = Key.Details(id)
        val pending = synchronized(lock) {
            val entry = entries[key]
            if (entry != null && isFresh(entry, null)) {
                if (!background) entry.background = false
                return entry.value as MediaDetails
            }
            val running = requests[key]?.takeUnless { it.deferred.isCompleted || it.deferred.isCancelled || it.generation != generation }
                ?: return null
            running.readers++
            if (context[ReleaseWhenUnusedKey] == null) running.keep = true
            if (!background && running.background) {
                running.background = false
                notifyGate()
            }
            running
        }
        return try {
            pending.deferred.await() as MediaDetails
        } catch (_: CatalogException) {
            null
        } finally {
            releasePending(pending)
        }
    }

    /** Runs a light raw background request under the same foreground-priority and concurrency gate. */
    suspend fun <T> runBackground(block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        while (true) {
            val seq = gateSignal.value
            val entered = synchronized(lock) {
                if (foregroundActive == 0 && backgroundActive < maxBackgroundConcurrency) {
                    backgroundActive++
                    true
                } else false
            }
            if (entered) break
            gateSignal.first { it != seq }
        }
        return try {
            block()
        } finally {
            synchronized(lock) { backgroundActive-- }
            notifyGate()
        }
    }

    /**
     * Holds a gate slot (foreground or bounded background) ONLY for the duration of a single leaf network call,
     * never while awaiting another single-flight key.
     */
    private suspend fun <T> runLeaf(pending: Pending, block: suspend () -> T): T {
        var acquiredAsForeground = false
        var acquiredAsBackground = false
        while (true) {
            val seq = gateSignal.value
            val entered = synchronized(lock) {
                if (!pending.background) {
                    foregroundActive++
                    acquiredAsForeground = true
                    true
                } else if (foregroundActive == 0 && backgroundActive < maxBackgroundConcurrency) {
                    backgroundActive++
                    acquiredAsBackground = true
                    true
                } else false
            }
            if (entered) break
            gateSignal.first { it != seq }
        }
        return try {
            block()
        } finally {
            synchronized(lock) {
                if (acquiredAsForeground) foregroundActive--
                if (acquiredAsBackground) backgroundActive--
            }
            notifyGate()
        }
    }

    override suspend fun collection(collectionId: Long): MediaCollection =
        cached(Key.Collection(collectionId), null) { delegate.collection(collectionId) }

    private suspend fun loadDetails(id: MediaId, pending: Pending): MediaDetails {
        if (delegate !is DeferredCollectionCatalog) return runLeaf(pending) { delegate.details(id) }
        val base = runLeaf(pending) { delegate.detailsWithoutCollection(id) }
        val ref = base.collection ?: return base
        // A first-time screen can display the card now; optional collection parts follow.
        // Synchronous details() readers still receive the completed collection and share this load.
        pending.partial.complete(base)
        // Permit is already released before awaiting the nested collection key (prevents gate deadlock).
        val loaded = try {
            if (synchronized(lock) { pending.background }) withContext(BackgroundCatalogLoad) { collection(ref.id) }
            else collection(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: CatalogException) {
            ref
        }
        return base.copy(collection = loaded)
    }

    /** Item data like [details]: kept until evicted. A missing id is cached too (wrapped), so it is not asked again. */
    override suspend fun imdbId(id: MediaId): String? =
        cached(Key.ImdbId(id), null) { Known(delegate.imdbId(id)) }.value

    private class Known(val value: String?)

    override suspend fun episodes(series: MediaId, season: Int): List<EpisodeSummary> =
        cached(Key.Episodes(series, season), null) { delegate.episodes(series, season) }

    override suspend fun genres(type: MediaType): List<Genre> = cached(Key.Genres(type), null) { delegate.genres(type) }

    /** Built-in provider data (no network), forwarded as is, like [homeSections]. */
    override suspend fun subgenres(type: MediaType, genreId: String): List<Subgenre> =
        delegate.subgenres(type, genreId)

    override suspend fun section(sectionId: String, page: Int): Page<MediaSummary> =
        cachedPage(Key.Section(sectionId, page)) { delegate.section(sectionId, page) }

    override suspend fun discover(filter: CatalogFilter, page: Int): Page<MediaSummary> =
        cachedPage(Key.Discover(filter, page)) { delegate.discover(filter, page) }

    override suspend fun search(query: String, page: Int): Page<MediaSummary> =
        cachedPage(Key.Search(query.trim(), page)) { delegate.search(query, page) }

    override suspend fun searchSuggestions(page: Int): Page<MediaSummary> {
        val sectionId = delegate.searchSuggestionsSectionId
        return if (sectionId != null) {
            cachedPage(Key.Section(sectionId, page), Operation.CATALOG_SUGGESTIONS) { delegate.section(sectionId, page) }
        } else {
            cachedPage(Key.Suggestions(page)) { delegate.searchSuggestions(page) }
        }
    }

    override fun observeSection(sectionId: String, page: Int): Flow<CatalogEntryState<Page<MediaSummary>>> =
        observe(Key.Section(sectionId, page), listTtlMs) { delegate.section(sectionId, page) }

    override fun observeDiscover(filter: CatalogFilter, page: Int): Flow<CatalogEntryState<Page<MediaSummary>>> =
        observe(Key.Discover(filter, page), listTtlMs) { delegate.discover(filter, page) }

    override fun observeSearch(query: String, page: Int): Flow<CatalogEntryState<Page<MediaSummary>>> =
        observe(Key.Search(query.trim(), page), listTtlMs) { delegate.search(query, page) }

    override fun observeSearchSuggestions(page: Int): Flow<CatalogEntryState<Page<MediaSummary>>> {
        val sectionId = delegate.searchSuggestionsSectionId
        return if (sectionId != null) {
            observe(Key.Section(sectionId, page), listTtlMs, Operation.CATALOG_SUGGESTIONS) { delegate.section(sectionId, page) }
        } else {
            observe(Key.Suggestions(page), listTtlMs) { delegate.searchSuggestions(page) }
        }
    }

    override fun observeDetails(id: MediaId): Flow<CatalogEntryState<MediaDetails>> =
        observeWithPending(Key.Details(id), null) { pending -> loadDetails(id, pending) }

    override fun observeEpisodes(series: MediaId, season: Int): Flow<CatalogEntryState<List<EpisodeSummary>>> =
        observe(Key.Episodes(series, season), null) { delegate.episodes(series, season) }

    override fun invalidateSection(sectionId: String, page: Int) = invalidate(Key.Section(sectionId, page))
    override fun invalidateDiscover(filter: CatalogFilter, page: Int) = invalidate(Key.Discover(filter, page))
    override fun invalidateSearch(query: String, page: Int) = invalidate(Key.Search(query.trim(), page))
    override fun invalidateSearchSuggestions(page: Int) {
        val sectionId = delegate.searchSuggestionsSectionId
        invalidate(if (sectionId != null) Key.Section(sectionId, page) else Key.Suggestions(page))
    }
    override fun invalidateDetails(id: MediaId) = invalidate(Key.Details(id))
    override fun invalidateEpisodes(series: MediaId, season: Int) = invalidate(Key.Episodes(series, season))

    private fun invalidate(key: Key) {
        val signal = synchronized(lock) {
            entries[key]?.stale = true
            observers[key]
        }
        signal?.trigger?.let { it.value = it.value + 1 }
    }

    private fun isFresh(entry: Entry, ttlMs: Long?): Boolean {
        val partial = (entry.value as? Page<*>)?.partialError != null
        val effective = if (partial) minOf(ttlMs ?: PARTIAL_LIST_TTL_MS, PARTIAL_LIST_TTL_MS) else ttlMs
        return !entry.stale && (effective == null || nowMs() - entry.updatedAtMs < effective)
    }

    /** Keep last usable cards when a source fails mid-refresh; do not retain an ever-growing page. */
    @Suppress("UNCHECKED_CAST")
    private fun preservePartial(previous: Any?, current: Any): Any {
        if (previous !is Page<*> || current !is Page<*> || current.partialError == null) return current
        val old = previous as Page<MediaSummary>
        val new = current as Page<MediaSummary>
        return new.copy(items = mergeSearchResults(new.items, old.items).take(maxOf(old.items.size, new.items.size)),
            totalPages = maxOf(old.totalPages, new.totalPages), totalResults = null)
    }

    private fun acquirePendingLocked(
        key: Key,
        releasable: Boolean,
        background: Boolean,
        load: suspend (Pending) -> Any,
    ): Pair<Pending, Boolean> {
        val currentGen = generation
        // A request that is being stopped (its last reader left) is not shared: the new reader starts its own.
        val running = requests[key]?.takeUnless { it.deferred.isCompleted || it.deferred.isCancelled || it.generation != currentGen }
        val joined = running != null
        val request = running ?: run {
            val previousEntry = entries[key]
            lateinit var created: Pending
            created = Pending(scope.async<Any>(start = CoroutineStart.LAZY) {
                try {
                    val loaded = load(created)
                    ensureActive()
                    val result = preservePartial(previousEntry?.value, loaded)
                    val publish = synchronized(lock) {
                        if (generation == currentGen) {
                            val at = nowMs()
                            if (result !is Page<*> || result.refreshError == null) {
                                putEntryLocked(key, Entry(result, at, background = created.background))
                            }
                            val state = CatalogEntryState<Any>(
                                value = result,
                                updatedAtMs = entries[key]?.updatedAtMs ?: at,
                                refreshing = false,
                                refreshError = (result as? Page<*>)?.refreshError,
                            )
                            created.completionState = state
                            observers[key]?.let { it to PublishedUpdate(currentGen, created, state) }
                        } else null
                    }
                    publish?.let { (obs, update) -> obs.latest.value = update }
                    result
                } catch (failure: CatalogException) {
                    val publish = synchronized(lock) {
                        if (generation == currentGen) {
                            val current = entries[key] ?: created.previous
                            val state = CatalogEntryState<Any>(
                                value = current?.value,
                                updatedAtMs = current?.updatedAtMs,
                                refreshing = false,
                                refreshError = failure.error,
                            )
                            created.completionState = state
                            observers[key]?.let { it to PublishedUpdate(currentGen, created, state) }
                        } else null
                    }
                    publish?.let { (obs, update) -> obs.latest.value = update }
                    throw failure
                }
            }, currentGen, previousEntry, background = background)
            requests[key] = created
            created.deferred.invokeOnCompletion {
                synchronized(lock) { requests.remove(key, created) }
            }
            created
        }
        request.readers++
        if (!releasable) request.keep = true
        if (!background && request.background) {
            request.background = false
            notifyGate()
        }
        return request to joined
    }

    private fun releasePending(pending: Pending) {
        // The last reader gone (screen left, wait cancelled) and none of them wanted the answer kept: the network call stops.
        synchronized(lock) {
            if (--pending.readers == 0 && !pending.keep && !pending.deferred.isCompleted) {
                pending.deferred.cancel()
            }
        }
    }

    private fun <T : Any> observe(
        key: Key,
        ttlMs: Long?,
        operation: Operation = key.operation,
        load: suspend () -> T,
    ): Flow<CatalogEntryState<T>> = observeWithPending(key, ttlMs, operation) { pending -> runLeaf(pending, load) }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> observeWithPending(
        key: Key,
        ttlMs: Long?,
        operation: Operation = key.operation,
        load: suspend (Pending) -> T,
    ): Flow<CatalogEntryState<T>> = flow {
        val obs = synchronized(lock) {
            observers.getOrPut(key) { KeyObservers() }.also { it.count++ }
        }
        try {
            coroutineScope {
                val observeJob = currentCoroutineContext()[Job]
                obs.trigger.transformLatest<Long, TaggedEmission<T>> {
                    val context = currentCoroutineContext()
                    context.ensureActive()
                    val releasable = context[ReleaseWhenUnusedKey] != null
                    val background = context[BackgroundCatalogLoadKey] != null
                    val startedNs = System.nanoTime()
                    val snapshot = synchronized(lock) {
                        val gen = generation
                        val entry = entries[key]
                        if (entry != null && isFresh(entry, ttlMs)) {
                            if (!background) entry.background = false
                            ObserveSnapshot.Fresh(gen, entry.value as T, entry.updatedAtMs, obs.latest.value)
                        } else {
                            val (pending, joined) = acquirePendingLocked(key, releasable, background, load)
                            ObserveSnapshot.Loading(gen, entry?.value as T?, entry?.updatedAtMs, pending, joined)
                        }
                    }
                    when (snapshot) {
                        is ObserveSnapshot.Fresh -> {
                            counters.record(operation, Outcome.HIT, startedNs)
                            emit(TaggedEmission(snapshot.generation, CatalogEntryState(value = snapshot.value, updatedAtMs = snapshot.updatedAtMs, refreshing = false)))
                            collectUpdates(obs, snapshot.generation) { update ->
                                update !== snapshot.initialUpdate
                            }
                        }
                        is ObserveSnapshot.Loading -> {
                            emit(TaggedEmission(snapshot.generation, CatalogEntryState(value = snapshot.previous, updatedAtMs = snapshot.previousAtMs, refreshing = true)))
                            var outcome = if (snapshot.joined) Outcome.JOIN else Outcome.MISS
                            var completed = false
                            try {
                                if (snapshot.previous == null && key is Key.Details) {
                                    val partial = select<T?> {
                                        snapshot.pending.deferred.onAwait { null }
                                        snapshot.pending.partial.onAwait { it as T }
                                    }
                                    if (partial != null) emit(TaggedEmission(snapshot.generation, CatalogEntryState(
                                        value = partial, updatedAtMs = nowMs(), refreshing = true)))
                                }
                                val result = snapshot.pending.deferred.await() as T
                                val state = synchronized(lock) {
                                    if (generation != snapshot.generation) return@transformLatest
                                    snapshot.pending.completionState as CatalogEntryState<T>?
                                        ?: CatalogEntryState(value = result, updatedAtMs = entries[key]?.updatedAtMs ?: nowMs(), refreshing = false)
                                }
                                if (result is Page<*> && (result.refreshError != null || result.partialError != null)) outcome = Outcome.STALE
                                counters.record(operation, outcome, startedNs)
                                emit(TaggedEmission(snapshot.generation, state))
                                completed = true
                            } catch (e: CancellationException) {
                                counters.record(operation, Outcome.CANCEL, startedNs)
                                if (currentCoroutineContext().isActive) {
                                    observeJob?.cancel(e)
                                }
                                throw e
                            } catch (failure: CatalogException) {
                                val state = synchronized(lock) {
                                    if (generation != snapshot.generation) return@transformLatest
                                    snapshot.pending.completionState as CatalogEntryState<T>? ?: run {
                                        val current = entries[key]
                                        CatalogEntryState(
                                            value = current?.value as T? ?: snapshot.previous,
                                            updatedAtMs = current?.updatedAtMs ?: snapshot.previousAtMs,
                                            refreshing = false,
                                            refreshError = failure.error,
                                        )
                                    }
                                }
                                val failOutcome = if (state.value != null && failure.error.isTransient) Outcome.STALE else Outcome.ERROR
                                counters.record(operation, failOutcome, startedNs)
                                emit(TaggedEmission(snapshot.generation, state))
                                completed = true
                            } finally {
                                releasePending(snapshot.pending)
                            }
                            if (completed) {
                                collectUpdates(obs, snapshot.generation) { update ->
                                    update.pending !== snapshot.pending
                                }
                            }
                        }
                    }
                }.collect { tagged ->
                    if (synchronized(lock) { generation == tagged.generation }) {
                        emit(tagged.state)
                    }
                }
            }
        } finally {
            synchronized(lock) {
                if (--obs.count == 0) observers.remove(key, obs)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> FlowCollector<TaggedEmission<T>>.collectUpdates(
        obs: KeyObservers,
        expectedGeneration: Long,
        shouldEmit: (PublishedUpdate) -> Boolean,
    ) {
        obs.latest
            .takeWhile { synchronized(lock) { generation == expectedGeneration } }
            .collect { update ->
                if (update != null && update.generation == expectedGeneration && shouldEmit(update)) {
                    if (synchronized(lock) { generation == expectedGeneration }) {
                        emit(TaggedEmission(expectedGeneration, update.state as CatalogEntryState<T>))
                    }
                }
            }
    }

    private class TaggedEmission<out T>(val generation: Long, val state: CatalogEntryState<T>)

    private sealed interface ObserveSnapshot<out T> {
        class Fresh<T>(
            val generation: Long,
            val value: T,
            val updatedAtMs: Long,
            val initialUpdate: PublishedUpdate?,
        ) : ObserveSnapshot<T>
        class Loading<T>(val generation: Long, val previous: T?, val previousAtMs: Long?, val pending: Pending, val joined: Boolean) : ObserveSnapshot<T>
    }

    private suspend fun cachedPage(
        key: Key,
        operation: Operation = key.operation,
        load: suspend () -> Page<MediaSummary>,
    ): Page<MediaSummary> =
        cached(key, listTtlMs, { previous, failure ->
            if (failure.error.isTransient) previous.copy(refreshError = failure.error)
            else throw failure
        }, operation, load)

    private suspend fun <T : Any> cached(
        key: Key,
        ttlMs: Long?,
        fallback: ((T, CatalogException) -> T)? = null,
        operation: Operation = key.operation,
        load: suspend () -> T,
    ): T = cachedWithPending(key, ttlMs, fallback, operation) { pending -> runLeaf(pending, load) }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> cachedWithPending(
        key: Key,
        ttlMs: Long?,
        fallback: ((T, CatalogException) -> T)? = null,
        operation: Operation = key.operation,
        load: suspend (Pending) -> T,
    ): T {
        var outcome = Outcome.MISS
        return counters.measure(operation, { outcome }) {
            val context = currentCoroutineContext()
            context.ensureActive()
            val releasable = context[ReleaseWhenUnusedKey] != null
            val background = context[BackgroundCatalogLoadKey] != null
            val (previous, pending) = synchronized(lock) {
                val entry = entries[key]
                if (entry != null && isFresh(entry, ttlMs)) {
                    if (!background) entry.background = false
                    outcome = Outcome.HIT
                    return@measure entry.value as T
                }
                val (request, joined) = acquirePendingLocked(key, releasable, background, load)
                if (joined) outcome = Outcome.JOIN
                entry to request
            }
            try {
                (pending.deferred.await() as T).also {
                    if (it is Page<*> && (it.refreshError != null || it.partialError != null)) outcome = Outcome.STALE
                }
            } catch (failure: CatalogException) {
                if (previous == null || fallback == null) throw failure
                fallback(previous.value as T, failure).also { outcome = Outcome.STALE }
            } finally {
                releasePending(pending)
            }
        }
    }

    private sealed class Key(val operation: Operation) {
        data class Details(val id: MediaId) : Key(Operation.CATALOG_DETAILS)
        data class Collection(val id: Long) : Key(Operation.CATALOG_COLLECTION)
        data class ImdbId(val id: MediaId) : Key(Operation.CATALOG_IMDB_ID)
        data class Episodes(val series: MediaId, val season: Int) : Key(Operation.CATALOG_EPISODES)
        data class Genres(val type: MediaType) : Key(Operation.CATALOG_GENRES)
        data class Section(val id: String, val page: Int) : Key(Operation.CATALOG_SECTION)
        data class Discover(val filter: CatalogFilter, val page: Int) : Key(Operation.CATALOG_DISCOVER)
        data class Search(val query: String, val page: Int) : Key(Operation.CATALOG_SEARCH)
        data class Suggestions(val page: Int) : Key(Operation.CATALOG_SUGGESTIONS)
    }

    companion object {
        const val LIST_TTL_MS = 60L * 60 * 1000
        const val PARTIAL_LIST_TTL_MS = 30_000L
        /** Details with credits and recommendations are tens of KB; 300 entries stay within a few MB. */
        const val MAX_ENTRIES = 300
        /** OkHttp default maxRequestsPerHost is 5; cap background loads to 2 so first-screen requests keep >= 3 slots. */
        const val DEFAULT_BACKGROUND_CONCURRENCY = 2
    }
}

/**
 * Put in the context of a read ([kotlinx.coroutines.withContext]) by a reader whose answer is worth nothing once it has
 * left (a screen that was closed). If every reader of a request has it, the request stops with the last of them.
 * Readers without it (background work that asks again after a timeout of its own) keep the request alive.
 */
object ReleaseWhenUnused : AbstractCoroutineContextElement(ReleaseWhenUnusedKey)

object ReleaseWhenUnusedKey : CoroutineContext.Key<ReleaseWhenUnused>

/**
 * Marks a background catalog load (Watch Next, recommendations, collection indexing):
 * - yields to active foreground requests and runs with bounded concurrency;
 * - never evicts foreground entries from the in-memory LRU;
 * - promotes to foreground automatically if a foreground reader hits or joins the same key.
 */
object BackgroundCatalogLoad : AbstractCoroutineContextElement(BackgroundCatalogLoadKey)

object BackgroundCatalogLoadKey : CoroutineContext.Key<BackgroundCatalogLoad>

/**
 * Cancellation cause used by [CachingCatalogProvider.invalidateAll] so active observers can distinguish
 * cache eviction/invalidation from caller coroutine cancellation.
 */
class CatalogCacheInvalidatedException : CancellationException("Catalog cache invalidated")

fun Throwable.isCatalogCacheInvalidated(): Boolean {
    var cur: Throwable? = this
    while (cur != null) {
        if (cur is CatalogCacheInvalidatedException) return true
        cur = cur.cause
    }
    return false
}
