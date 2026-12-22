package app.plasmatv.tv.data.history

import app.plasmatv.tv.data.profile.CurrentProfile
import app.plasmatv.core.sync.profileSection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaIdentityIndex
import app.plasmatv.tv.data.MediaIdentityRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.tv.playback.TrackPreference
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import androidx.room.withTransaction
import app.plasmatv.core.sync.Address
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What a viewing is about. Only movies and confirmed episodes get a watched mark. */
sealed interface Viewing {
    val key: String
    /** Same title from another source may be offered as a continuation. */
    val comparableAcrossSources: Boolean

    data class Movie(val id: MediaId) : Viewing {
        init { require(id.type == MediaType.MOVIE) }
        override val key get() = id.key
        override val comparableAcrossSources get() = true
    }

    data class Episode(val ref: EpisodeRef) : Viewing {
        override val key get() = episodeKey(ref)
        override val comparableAcrossSources get() = true
    }

    /** Explicit file playback, outside the series history. */
    data class FileOnly(val series: MediaId) : Viewing {
        override val key get() = "file:${series.key}"
        override val comparableAcrossSources get() = false
    }

    /** A series file not (yet) confirmed as an episode: progress only, per file. */
    data class SeriesFile(val series: MediaId) : Viewing {
        init { require(series.type == MediaType.SERIES) }
        override val key get() = series.key
        override val comparableAcrossSources get() = false
    }
}

/** Portable episode identity: `tmdb:tv:1399/s1e2` (specials are season 0). */
fun episodeKey(ref: EpisodeRef): String = "${ref.series.key}/s${ref.season}e${ref.episode}"

data class ManualEpisodeFile(val episodes: List<EpisodeRef>, val revision: Long)

fun parseEpisodeKey(key: String): EpisodeRef? {
    val series = MediaId.parse(key.substringBefore('/')) ?: return null
    val m = Regex("s(\\d+)e(\\d+)").matchEntire(key.substringAfter('/', "")) ?: return null
    return runCatching { EpisodeRef(series, m.groupValues[1].toInt(), m.groupValues[2].toInt()) }.getOrNull()
}

/** One save of a running viewing. Positions are player positions, never wall-clock based. */
data class ProgressUpdate(
    val viewing: Viewing,
    val source: SourceKey,
    val filePath: String,
    val title: String?,
    val positionMs: Long,
    val durationMs: Long,
    val ended: Boolean,
    val generation: Int,
    val sessionId: String,
    val sequence: Long,
    /** Public magnet only; null for credentialed `.torrent` sources. */
    val magnet: String? = null,
)

/** An unfinished viewing for «Продолжить просмотр»: the latest per movie/series. */
data class ContinueEntry(
    val media: MediaId,
    val episode: EpisodeRef?,
    val source: SourceKey,
    val filePath: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtMs: Long,
    val magnet: String?,
    /** Display cache from the time of viewing. */
    val title: String? = null,
) {
    val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

@Serializable
internal data class ProgressPayload(
    val source: String,
    val positionMs: Long,
    val durationMs: Long,
    val finished: Boolean,
    val generation: Int,
    val session: String,
    val sequence: Long,
    // Schema 2: enough to show and reopen the viewing on another device.
    val filePath: String = "",
    val title: String? = null,
    val magnet: String? = null,
)

@Serializable internal data class WatchedPayload(val watched: Boolean, val generation: Int)

@Serializable
internal data class TracksPayload(
    val audioLanguage: String?, val audioLabel: String?,
    val textLanguage: String?, val textLabel: String?, val textOff: Boolean,
)

@Serializable internal data class EpisodeFilePayload(val source: String, val season: Int?, val episode: Int?)

/**
 * Local watch history. Offline first: every write is local and never waits for the network.
 * Each state change and its sync journal entry are one transaction (docs/14-sync.md).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchHistory(
    internal val db: HistoryDatabase,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val current: CurrentProfile = CurrentProfile(),
    private val identity: MediaIdentityRepository = MediaIdentityRepository(db),
    private val configuredNamespaces: () -> Flow<Set<String>> = { flowOf(setOf(MediaId.TMDB, MediaId.KINOPOISK)) },
) {
    private val dao get() = db.dao()
    private val eventLog = RoomSyncEventLog(db)

    internal class UserChange(val media: MediaId, val profile: String)
    internal data class UserChangeEvent(val change: UserChange, val rolledBack: Boolean = false)
    private val userChanges = MutableSharedFlow<UserChangeEvent>()
    internal val localChanges = userChanges.asSharedFlow()

    private suspend fun <T> userChange(media: MediaId?, profile: String, write: suspend () -> T): T {
        val change = media?.let { UserChange(identity.snapshot().canonical(it), profile) } ?: return write()
        try {
            userChanges.emit(UserChangeEvent(change))
            return write()
        } catch (e: Exception) {
            withContext(NonCancellable) { userChanges.emit(UserChangeEvent(change, rolledBack = true)) }
            throw e
        }
    }

    /** Capture the history namespace at session creation; final position saves may outlive the UI. */
    internal fun forPlayback() = forProfile(current.requireId())
    internal fun forProfile(id: app.plasmatv.core.model.profile.ProfileId) =
        WatchHistory(db, ioDispatcher, clock, CurrentProfile(id), identity, configuredNamespaces)

    private fun <T> scoped(empty: T, observe: (String) -> Flow<T>): Flow<T> =
        current.id.flatMapLatest { id -> if (id == null) flowOf(empty) else observe(id.value) }


    suspend fun resume(viewing: Viewing, source: SourceKey, fromStart: Boolean = false): ResumeDecision = withContext(ioDispatcher) {
        val profile = current.requireId().value
        val ids = identity.snapshot()
        suspend fun sameFor(key: String) = ids.aliasesForExactFile(key)
            .mapNotNull { dao.progress(it, source.value, profile) }.maxByOrNull { it.updatedAtMs }
        // Progress recorded before the file was confirmed as an episode still resumes it.
        val same = (sameFor(viewing.key)
            ?: (viewing as? Viewing.Episode)?.let { sameFor(Viewing.FileOnly(it.ref.series).key)
                ?: sameFor(it.ref.series.key) }
            ?: (viewing as? Viewing.FileOnly)?.let { sameFor(it.series.key) })?.toSaved()
        val other = if (viewing.comparableAcrossSources) ids.aliasesForEntity(viewing.key)
            .mapNotNull { dao.latestOtherSource(it, source.value, profile) }.maxByOrNull { it.updatedAtMs }?.toSaved() else null
        if (fromStart) {
            val markGeneration = ids.aliasesForEntity(viewing.key).mapNotNull { dao.watched(it, profile)?.generation }.maxOrNull() ?: 0
            val generation = maxOf(same?.generation ?: 0, other?.generation ?: 0, markGeneration)
            ResumeDecision.FromStart(generation + 1)
        } else ProgressPolicy.decide(same, other)
    }

    suspend fun record(update: ProgressUpdate, additionalEpisodes: List<EpisodeRef> = emptyList(), flush: Boolean = update.ended) = withContext(ioDispatcher) {
        val profile = current.requireId().value
        db.withTransaction {
            recordViewing(update, profile, flush)
            for (episode in additionalEpisodes) recordViewing(update.copy(viewing = Viewing.Episode(episode)), profile, flush)
        }
    }

    private suspend fun recordViewing(update: ProgressUpdate, profile: String, flush: Boolean) {
        val now = clock()
        val finished = ProgressPolicy.isFinished(update.positionMs, update.durationMs, update.ended)
        val key = update.viewing.key
        val progress = ProgressEntity(
            entityKey = key,
            profileId = profile,
            sourceKey = update.source.value,
            infoHash = update.source.value.substringAfter("btih:").substringBefore('/'),
            filePath = update.filePath,
            title = update.title,
            positionMs = update.positionMs.coerceAtLeast(0),
            durationMs = update.durationMs.coerceAtLeast(0),
            finished = finished,
            generation = update.generation,
            sessionId = update.sessionId,
            sequence = update.sequence,
            updatedAtMs = now,
            magnet = update.magnet?.takeIf { it.startsWith("magnet:?", ignoreCase = true) && it.length <= 4096 },
        )
        val ops = mutableListOf(op(key, SyncField.PROGRESS,
            json.encodeToString(ProgressPayload.serializer(), ProgressPayload(progress.sourceKey, progress.positionMs,
                progress.durationMs, finished, update.generation, update.sessionId, update.sequence,
                progress.filePath)),
            subKey = progress.sourceKey, profileId = profile))
        val watched = mutableListOf<WatchedEntity>()
        if (finished && update.viewing.comparableAcrossSources) {
            val previous = dao.watched(key, profile)
            if (previous == null || !previous.watched || previous.generation < update.generation) {
                watched += WatchedEntity(key, true, update.generation, now, profile)
                ops += op(key, SyncField.WATCHED, json.encodeToString(WatchedPayload.serializer(), WatchedPayload(true, update.generation)), profileId = profile)
            }
        }
        dao.record(progress, watched, ops, deviceId(), now, eventLog, flush)
    }

    /** Manual mark/unmark of a movie or episode. Returns the committed mark for conditional undo. */
    suspend fun setWatched(entityKey: String, watched: Boolean): WatchedEntity = withContext(ioDispatcher) {
        val profile = current.requireId().value
        val media = parseEpisodeKey(entityKey)?.series ?: MediaId.parse(entityKey)
        userChange(media, profile) {
            db.withTransaction {
                val previous = identity.snapshot().aliasesForEntity(entityKey).mapNotNull { dao.watched(it, profile) }
                    .maxByOrNull { it.updatedAtMs }
                writeWatched(entityKey, watched, previous, profile)
            }
        }
    }

    /** Undo only while this mark is still current, so a later local or synced change wins. */
    suspend fun undoWatched(mark: WatchedEntity) = withContext(ioDispatcher) {
        if (!mark.watched || current.id.value?.value != mark.profileId) return@withContext
        val media = parseEpisodeKey(mark.entityKey)?.series ?: MediaId.parse(mark.entityKey)
        userChange(media, mark.profileId) {
            db.withTransaction {
                if (current.id.value?.value == mark.profileId &&
                    identity.snapshot().aliasesForEntity(mark.entityKey).mapNotNull { dao.watched(it, mark.profileId) }
                        .maxByOrNull { it.updatedAtMs } == mark)
                    writeWatched(mark.entityKey, false, mark, mark.profileId)
            }
        }
    }

    private suspend fun writeWatched(entityKey: String, watched: Boolean, previous: WatchedEntity?, profile: String): WatchedEntity {
        val now = maxOf(clock(), (previous?.updatedAtMs ?: 0L) + 1L)
        val generation = previous?.generation ?: 0
        val mark = WatchedEntity(entityKey, watched, generation, now, profile)
        dao.recordWatched(listOf(mark),
            listOf(op(entityKey, SyncField.WATCHED, json.encodeToString(WatchedPayload.serializer(), WatchedPayload(watched, generation)), profileId = profile)),
            deviceId(), now, eventLog)
        return mark
    }

    fun observeTorrent(infoHashHex: String): Flow<Map<SourceKey, SavedProgress>> =
        scoped(emptyList()) { dao.observeTorrent(infoHashHex, it) }.map { rows ->
            // Several media may have used one torrent; show the latest per file.
            rows.groupBy { it.sourceKey }.mapValues { (_, v) -> v.maxBy { it.updatedAtMs }.toSaved() }
                .mapKeys { SourceKey(it.key) }
        }.flowOn(ioDispatcher)

    /**
     * Latest viewing per movie/series; listed only when that latest viewing is unfinished and past
     * the resume threshold (a finished movie never reappears because of an older source) and no
     * newer manual «просмотрено» mark overrides it (7.3a, 11-decisions 2026-11-17).
     */
    fun observeContinue(limit: Int = 20): Flow<List<ContinueEntry>> =
        combine(observeAll(), identity.identities, configuredNamespaces()) { (rows, watched), ids, configured ->
            continueEntries(rows.take(200), watched, limit, ids, configured)
        }.flowOn(ioDispatcher)

    /** Series whose latest viewing is finished or manually marked, newest first (see [WatchStates.upNextSeeds]). */
    fun observeUpNext(limit: Int = 10): Flow<List<UpNextSeed>> =
        combine(observeAll(), identity.identities, configuredNamespaces()) { (rows, watched), ids, configured ->
            WatchStates.upNextSeeds(rows.take(200), watched, ids, configured).take(limit)
        }.flowOn(ioDispatcher)

    /** Everything the recommendations are built from, in one read. */
    fun observeAll(): Flow<Pair<List<ProgressEntity>, List<WatchedEntity>>> =
        scoped(emptyList<ProgressEntity>() to emptyList<WatchedEntity>()) { profile ->
            val rows = db.invalidationTracker.createFlow("playback_progress", "watched").map {
                db.withTransaction { dao.progressForProfile(profile) to dao.marksForProfile(profile) }
            }
            combine(rows, identity.identities, configuredNamespaces()) { (progress, marks), ids, configured ->
                reconcileHistory(progress, marks, ids, configured)
            }
        }.flowOn(ioDispatcher)

    /** Latest viewing of a movie or of any episode of a series, finished or not. */
    suspend fun latestFor(media: MediaId): ContinueEntry? = withContext(ioDispatcher) {
        val profile = current.requireId().value
        val candidates = if (media.type == MediaType.MOVIE) identity.snapshot().aliases(media) else setOf(media)
        candidates.mapNotNull { dao.latestFor(it.key, profile) }
            .maxByOrNull { it.updatedAtMs }?.let(::entryOf)?.forMedia(media)
    }

    /**
     * The same as [latestFor], reactive: a background sync exchange lands while the card is open
     * (щель 4 исследования, DETAILS-REACTIVE-LAST). Reuses [HistoryDao.observeAllProgress] (newest first);
     * the first matching row is the latest viewing of the title or of any of its episodes.
     */
    fun observeLatestFor(media: MediaId): Flow<ContinueEntry?> =
        scoped(emptyList<ProgressEntity>()) { dao.observeAllProgress(it) }
            .combine(identity.identities) { rows, ids ->
                val candidates = if (media.type == MediaType.MOVIE) ids.aliases(media) else setOf(media)
                candidates.mapNotNull { latestForOf(rows, it) }.maxByOrNull { it.updatedAtMs }?.forMedia(media)
            }.flowOn(ioDispatcher)

    /** Card statuses of everything in the history (18-design-system.md 7.3a), see [WatchStates]. */
    fun observeWatchStates(): Flow<Map<String, app.plasmatv.design.WatchState>> =
        observeAll().combine(identity.identities) { (progress, watched), ids ->
            WatchStates.of(progress, watched).flatMap { (key, state) ->
                val media = MediaId.parse(key)
                if (media?.type == MediaType.SERIES) listOf(key to state)
                else ids.aliasesForEntity(key).map { it to state }
            }.toMap()
        }.flowOn(ioDispatcher)

    /** «История»: one entry per movie/series, newest first. */
    fun observeHistory(): Flow<List<HistoryEntry>> =
        combine(observeAll(), identity.identities, configuredNamespaces()) { (progress, watched), ids, configured ->
            WatchStates.history(progress, watched, ids, configured)
        }
            .flowOn(ioDispatcher)

    /** «Убрать из истории»: every viewing of [media] (all episodes of a series), on all devices. Watched marks stay. */
    suspend fun removeFromHistory(media: MediaId, episode: EpisodeRef? = null) = withContext(ioDispatcher) {
        require(episode == null || episode.series == media)
        val profile = current.requireId().value
        userChange(media, profile) {
            db.withTransaction {
                captureSharedRemoval(dao, eventLog, progressAddresses(media, episode, profile),
                    clearSection = null, device = deviceId(), now = clock())
            }
        }
    }

    /** Reset all episode positions and marks of this series in the active profile, on all devices. */
    suspend fun resetSeriesViewing(series: MediaId) = withContext(ioDispatcher) {
        require(series.type == MediaType.SERIES)
        val profile = current.requireId().value
        userChange(series, profile) {
            db.withTransaction {
                val aliases = identity.snapshot().aliases(series)
                val marks = dao.marksForProfile(profile).filter { parseEpisodeKey(it.entityKey)?.series in aliases }
                val addresses = progressAddresses(series, null, profile) +
                    marks.map { Address(profileSection(profile, SyncField.WATCHED), it.entityKey) }
                captureSharedRemoval(dao, eventLog, addresses, clearSection = null, device = deviceId(), now = clock())
            }
        }
    }

    private suspend fun progressAddresses(media: MediaId, episode: EpisodeRef?, profile: String): List<Address> {
        val aliases = if (episode == null) identity.snapshot().aliases(media) else setOf(media)
        val rows = aliases.flatMap { alias ->
            val same = dao.progressOf(episode?.copy(series = alias)?.let(::episodeKey) ?: alias.key, profile)
            if (episode == null && media.type == MediaType.SERIES) same + dao.progressOf(Viewing.FileOnly(alias).key, profile) else same
        }
        return rows.map { Address(profileSection(profile, SyncField.PROGRESS), it.entityKey, source = it.sourceKey) }.distinct()
    }

    /** «Очистить историю»: all positions on all devices. Watched marks stay on the cards. */
    suspend fun clearHistory() = withContext(ioDispatcher) {
        db.withTransaction { captureSharedRemoval(dao, eventLog, emptyList(), profileSection(current.requireId().value, SyncField.PROGRESS), deviceId(), clock()) }
    }

    /** Watched episodes of a series: `EpisodeRef` → watched. */
    fun observeWatchedEpisodes(series: MediaId): Flow<Map<EpisodeRef, Boolean>> =
        scoped(emptyList()) { dao.observeWatchedWithPrefix("${series.key}/", it) }.map { marks ->
            marks.mapNotNull { row -> parseEpisodeKey(row.entityKey)?.let { it to row.watched } }.toMap()
        }.distinctUntilChanged().flowOn(ioDispatcher)

    suspend fun trackPreference(media: MediaId): TrackPreference? = withContext(ioDispatcher) {
        val profile = current.requireId().value
        identity.snapshot().aliases(media).mapNotNull { dao.trackPreference(it.key, profile) }
            .maxByOrNull { it.updatedAtMs }?.let { TrackPreference(it.audioLanguage, it.audioLabel, it.textLanguage, it.textLabel, it.textOff) }
    }

    suspend fun saveTrackPreference(media: MediaId, pref: TrackPreference) = withContext(ioDispatcher) {
        val now = clock()
        val profile = current.requireId().value
        dao.recordTracks(
            TrackPreferenceEntity(media.key, pref.audioLanguage, pref.audioLabel, pref.textLanguage, pref.textLabel, pref.textOff, now, profile),
            op(media.key, SyncField.TRACKS, json.encodeToString(TracksPayload.serializer(),
                TracksPayload(pref.audioLanguage, pref.audioLabel, pref.textLanguage, pref.textLabel, pref.textOff)),
                profileId = profile),
            deviceId(), now, eventLog)
    }

    /** Confirmed episode↔file mappings of a series. */
    fun observeEpisodeFiles(series: MediaId): Flow<Map<SourceKey, EpisodeRef>> =
        dao.observeEpisodeFiles(series.key).map { rows ->
            rows.mapNotNull { r -> runCatching { SourceKey(r.sourceKey) to EpisodeRef(series, r.season, r.episode) }.getOrNull() }.toMap()
        }.flowOn(ioDispatcher)

    suspend fun episodeFor(series: MediaId, source: SourceKey): EpisodeRef? = withContext(ioDispatcher) {
        dao.episodeFile(series.key, source.value)?.let { runCatching { EpisodeRef(series, it.season, it.episode) }.getOrNull() }
    }

    fun observeManualEpisodeFiles(series: MediaId, hash: InfoHash): Flow<Map<String, ManualEpisodeFile>> =
        dao.observeManualEpisodeFiles(hash.hex, series.key).map { rows ->
            rows.associate { row ->
                row.filePath to ManualEpisodeFile(row.episodes.split(',').mapNotNull(::parseEpisodeKey), row.revision)
            }
        }.flowOn(ioDispatcher)

    /** Commits a whole selection or restores parser results on removal. Cancellation rolls back both writes. */
    suspend fun saveManualEpisodeFile(series: MediaId, hash: InfoHash, file: TorrentFile, episodes: List<EpisodeRef>?) =
        withContext(ioDispatcher) {
            require(episodes == null || episodes.isNotEmpty() && episodes.all { it.series == series })
            db.withTransaction {
                if (episodes == null) {
                    dao.deleteManualEpisodeFile(hash.hex, file.path, series.key)
                    val source = SourceKey.torrent(hash, file.id)
                    if (dao.episodeFile(series.key, source.value) != null) confirmEpisodeFiles(series, mapOf(source to null))
                } else {
                    val revision = dao.latestBindingRevision(hash.hex) + 1
                    val refs = episodes.distinct().sortedWith(compareBy({ it.season }, { it.episode }))
                    dao.putManualEpisodeFile(ManualEpisodeFileEntity(hash.hex, file.path, series.key,
                        refs.joinToString(",", transform = ::episodeKey), revision))
                }
            }
        }

    /** User confirmation: value null removes a mapping. One transaction for the whole torrent. */
    suspend fun confirmEpisodeFiles(series: MediaId, mapping: Map<SourceKey, EpisodeRef?>) = withContext(ioDispatcher) {
        val now = clock()
        val mapped = mapping.mapNotNull { (source, ref) -> ref?.let { EpisodeFileEntity(series.key, source.value, it.season, it.episode, now) } }
        val cleared = mapping.filterValues { it == null }.keys.map { it.value }
        val ops = mapping.map { (source, ref) ->
            op(series.key, SyncField.EPISODE_FILE,
                json.encodeToString(EpisodeFilePayload.serializer(), EpisodeFilePayload(source.value, ref?.season, ref?.episode)),
                subKey = source.value)
        }
        dao.recordEpisodeFiles(series.key, mapped, cleared, ops, deviceId(), now, eventLog)
    }

    private suspend fun deviceId() = dao.deviceId { UUID.randomUUID().toString() }

    private fun op(entity: String, field: String, payload: String, subKey: String = "", profileId: String = app.plasmatv.core.sync.LEGACY_PROFILE_ID) =
        PendingOp(UUID.randomUUID().toString(), entity, field, payload, subKey, profileId)

    private fun ProgressEntity.toSaved() =
        SavedProgress(entityKey, SourceKey(sourceKey), positionMs, durationMs, finished, generation, updatedAtMs)

    private companion object {
        val json = Json { encodeDefaults = true }
    }
}

/**
 * «Продолжить просмотр» (11-decisions 2026-11-17): the latest viewing per movie/series, listed only
 * when that viewing is unfinished and past the resume threshold (a finished movie never reappears
 * because of an older source) and no newer manual «просмотрено» mark overrides it
 * ([WatchStates.markedWatched] — the same rule as the card status, 7.3a). Unmarking leaves the row.
 */
internal fun continueEntries(rows: List<ProgressEntity>, watched: List<WatchedEntity>, limit: Int,
    ids: MediaIdentityIndex = MediaIdentityIndex(),
    configured: Set<String> = setOf(MediaId.TMDB, MediaId.KINOPOISK)): List<ContinueEntry> {
    val marks = watched.associateBy { it.entityKey }
    return rows.sortedByDescending { it.updatedAtMs }
        .mapNotNull { row -> entryOf(row)?.let { row to it } }
        .distinctBy { (_, entry) -> ids.canonical(entry.media) }
        .filter { (row, entry) ->
            // Without a configured original series provider, history still opens the verified
            // alternate title. A continuation must wait until episode correspondence is known.
            (entry.media.type != MediaType.SERIES || ids.navigation(entry.media, configured) == entry.media) &&
                entry.positionMs >= ProgressPolicy.MIN_RESUME_MS && !rowsFinished(rows, entry) &&
                !WatchStates.markedWatched(row, marks[row.entityKey])
        }
        .map { (_, entry) -> entry }
        .take(limit)
}

private fun rowsFinished(rows: List<ProgressEntity>, entry: ContinueEntry): Boolean =
    rows.first { entryOf(it)?.media == entry.media }.finished

private fun entryOf(row: ProgressEntity): ContinueEntry? {
    val episode = parseEpisodeKey(row.entityKey)
    val media = episode?.series ?: MediaId.parse(row.entityKey) ?: return null
    return ContinueEntry(media, episode, SourceKey(row.sourceKey), row.filePath, row.positionMs, row.durationMs, row.updatedAtMs, row.magnet, row.title)
}

/**
 * The latest viewing of [media] or any of its episodes among [rows] (newest first, as
 * [HistoryDao.observeAllProgress] orders them): the same predicate as [HistoryDao.latestFor]
 * (`entity_key = media` or `entity_key LIKE 'media/%'`), so the reactive card button and the
 * one-shot read agree.
 */
internal fun latestForOf(rows: List<ProgressEntity>, media: MediaId): ContinueEntry? {
    val prefix = media.key + "/"
    return rows.firstOrNull { it.entityKey == media.key || it.entityKey.startsWith(prefix) }?.let(::entryOf)
}


private fun ContinueEntry.forMedia(media: MediaId): ContinueEntry =
    copy(media = media, episode = episode?.copy(series = media))

/** Reconcile only the read model, so original sync and torrent keys are untouched. */
internal fun reconcileHistory(
    progress: List<ProgressEntity>, watched: List<WatchedEntity>, ids: MediaIdentityIndex,
    configured: Set<String> = setOf(MediaId.TMDB, MediaId.KINOPOISK),
): Pair<List<ProgressEntity>, List<WatchedEntity>> {
    if (!ids.hasAliases) return progress to watched
    // Movie identity is exact. Choose one movie navigation ID using available credentials,
    // keeping the most recently viewed/marked provider if possible. Series episode keys remain
    // provider-specific; a shared title ID is not a shared episode index.
    val movieIds = (progress.map { it.entityKey to it.updatedAtMs } + watched.map { it.entityKey to it.updatedAtMs })
        .mapNotNull { (key, time) -> MediaId.parse(key)?.takeIf { it.type == MediaType.MOVIE }?.let { it to time } }
        .groupBy { ids.canonical(it.first) }.mapValues { (_, rows) ->
            ids.navigation(rows.maxBy { it.second }.first, configured)
        }
    fun displayKey(key: String): String {
        val movie = MediaId.parse(key)?.takeIf { it.type == MediaType.MOVIE } ?: return key
        return movieIds[ids.canonical(movie)]?.key ?: key
    }
    val positions = progress.map { row -> row.copy(entityKey = displayKey(row.entityKey)) }
        .groupBy { Triple(it.profileId, it.entityKey, it.sourceKey) }.values.map { rows ->
            rows.maxWith(compareBy<ProgressEntity>({ it.updatedAtMs }, { it.generation }, { it.sequence }, { it.sessionId }))
        }.sortedByDescending { it.updatedAtMs }
    val marks = watched.map { row -> row.copy(entityKey = displayKey(row.entityKey)) }
        .groupBy { it.profileId to it.entityKey }.values.map { rows ->
            rows.maxWith(compareBy<WatchedEntity>({ it.updatedAtMs }, { it.generation }, { !it.watched }))
        }
    return positions to marks
}
