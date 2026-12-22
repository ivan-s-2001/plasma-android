package app.plasmatv.tv.data.history

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.plasmatv.core.sync.LEGACY_PROFILE_ID
import kotlinx.coroutines.flow.Flow

/** Latest state of one viewing: a media item ([entityKey], e.g. `tmdb:movie:1`) from one source. */
@Entity(
    tableName = "playback_progress",
    primaryKeys = ["profileId", "entity_key", "source_key"],
    indices = [Index("profileId"), Index("profileId", "info_hash"), Index("profileId", "entity_key", "updated_at_ms")],
)
data class ProgressEntity(
    @ColumnInfo(name = "entity_key") val entityKey: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    /** Duplicated from [sourceKey] for per-torrent queries (file list badges). */
    @ColumnInfo(name = "info_hash") val infoHash: String,
    @ColumnInfo(name = "file_path") val filePath: String,
    /** Display cache only; never identity. */
    val title: String?,
    @ColumnInfo(name = "position_ms") val positionMs: Long,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    val finished: Boolean,
    /** Viewing generation: «watch again» starts a new one, so the position may legitimately drop. */
    val generation: Int,
    @ColumnInfo(name = "session_id") val sessionId: String,
    /** Order of saves inside one session. */
    val sequence: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
    /** Public magnet of the source (never a credentialed URL), to reopen it from history. */
    @ColumnInfo(name = "magnet", defaultValue = "NULL") val magnet: String? = null,
    val profileId: String = LEGACY_PROFILE_ID,
)

/** Watched state of a media item. Separate from progress: a progress tick never clears it. */
@Entity(tableName = "watched", primaryKeys = ["profileId", "entity_key"], indices = [Index("profileId")])
data class WatchedEntity(
    @ColumnInfo(name = "entity_key") val entityKey: String,
    val watched: Boolean,
    val generation: Int,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
    val profileId: String = LEGACY_PROFILE_ID,
)

/** Register names of the shared history sections (the field of a captured change). */
internal object SyncField {
    const val PROGRESS = "progress"
    const val WATCHED = "watched"
    const val TRACKS = "tracks"
    const val EPISODE_FILE = "episodeFile"
}

/** Remembered audio/subtitle choice per media (a series shares one). Device-independent values only. */
@Entity(tableName = "track_preference", primaryKeys = ["profileId", "entity_key"], indices = [Index("profileId")])
data class TrackPreferenceEntity(
    @ColumnInfo(name = "entity_key") val entityKey: String,
    @ColumnInfo(name = "audio_language") val audioLanguage: String?,
    @ColumnInfo(name = "audio_label") val audioLabel: String?,
    @ColumnInfo(name = "text_language") val textLanguage: String?,
    @ColumnInfo(name = "text_label") val textLabel: String?,
    @ColumnInfo(name = "text_off") val textOff: Boolean,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
    val profileId: String = LEGACY_PROFILE_ID,
)

/** A file of a torrent confirmed by the user as a specific episode of a series. */
@Entity(tableName = "episode_file", primaryKeys = ["series_key", "source_key"], indices = [Index("series_key", "season", "episode")])
data class EpisodeFileEntity(
    @ColumnInfo(name = "series_key") val seriesKey: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    val season: Int,
    val episode: Int,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)

/** Local multi-episode binding. The provider's numerical file ID can change. */
@Entity(tableName = "manual_episode_file", primaryKeys = ["info_hash", "file_path"])
data class ManualEpisodeFileEntity(
    @ColumnInfo(name = "info_hash") val infoHash: String,
    @ColumnInfo(name = "file_path") val filePath: String,
    @ColumnInfo(name = "series_key") val seriesKey: String,
    val episodes: String,
    val revision: Long,
)

/**
 * Device-only cache of the recommendations (docs/29-recommendations.md): the last result and the
 * TMDB answers it was built from. Never synced and never part of the sync journal.
 */
@Entity(tableName = "reco_cache", primaryKeys = ["profileId", "key"], indices = [Index("profileId")])
data class RecoCacheEntity(
    val key: String,
    val json: String,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
    val profileId: String = LEGACY_PROFILE_ID,
)

@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val color: String,
    val pin: String?,
    val createdAt: Long,
    val schemaVersion: Int,
    val revision: String,
) {
    override fun toString() = "ProfileEntity($id)"
}

@Entity(tableName = "local_meta")
data class MetaEntity(@PrimaryKey val key: String, val value: String)

/** An outbox op before a counter is assigned. */
class PendingOp(
    val opId: String, val entityKey: String, val field: String, val payload: String,
    val subKey: String = "", val profileId: String = LEGACY_PROFILE_ID,
)

@Dao
abstract class HistoryDao {
    @Query("SELECT * FROM playback_progress WHERE profileId = :profileId AND (entity_key = :entity AND source_key = :source)")
    abstract suspend fun progress(entity: String, source: String, profileId: String = LEGACY_PROFILE_ID): ProgressEntity?

    @Query("SELECT * FROM playback_progress WHERE profileId = :profileId AND (entity_key = :entity AND source_key != :source) ORDER BY updated_at_ms DESC LIMIT 1")
    abstract suspend fun latestOtherSource(entity: String, source: String, profileId: String = LEGACY_PROFILE_ID): ProgressEntity?

    @Query("SELECT * FROM playback_progress WHERE profileId = :profileId ORDER BY updated_at_ms DESC, entity_key, source_key")
    abstract fun observeAllProgress(profileId: String = LEGACY_PROFILE_ID): Flow<List<ProgressEntity>>

    @Query("SELECT * FROM playback_progress WHERE profileId = :profileId ORDER BY updated_at_ms DESC LIMIT :limit")
    abstract fun observeRecent(limit: Int, profileId: String = LEGACY_PROFILE_ID): Flow<List<ProgressEntity>>

    @Query("SELECT * FROM playback_progress WHERE profileId = :profileId AND (entity_key = :entity OR entity_key LIKE :entity || '/%') ORDER BY updated_at_ms DESC LIMIT 1")
    abstract suspend fun latestFor(entity: String, profileId: String = LEGACY_PROFILE_ID): ProgressEntity?

    @Query("SELECT * FROM playback_progress WHERE profileId = :profileId AND (info_hash = :infoHash)")
    abstract fun observeTorrent(infoHash: String, profileId: String = LEGACY_PROFILE_ID): Flow<List<ProgressEntity>>

    @Query("SELECT * FROM watched WHERE profileId = :profileId AND (entity_key = :entity)")
    abstract suspend fun watched(entity: String, profileId: String = LEGACY_PROFILE_ID): WatchedEntity?

    @Query("SELECT value FROM local_meta WHERE key = :key")
    abstract suspend fun meta(key: String): String?

    @Query("SELECT value FROM local_meta WHERE key = :key")
    abstract fun observeMeta(key: String): Flow<String?>

    @Upsert abstract suspend fun putMeta(meta: MetaEntity)

    @Query("SELECT * FROM reco_cache WHERE profileId = :profileId AND (`key` = :key)")
    abstract suspend fun recoCache(key: String, profileId: String = LEGACY_PROFILE_ID): RecoCacheEntity?
    @Upsert abstract suspend fun putRecoCache(entry: RecoCacheEntity)
    @Query("DELETE FROM reco_cache WHERE profileId = :profileId AND (`key` = :key)")
    abstract suspend fun deleteRecoCache(key: String, profileId: String = LEGACY_PROFILE_ID)
    @Query("DELETE FROM reco_cache WHERE profileId = :profileId AND (`key` LIKE :prefix || '%' AND updated_at_ms < :olderThanMs)")
    abstract suspend fun pruneRecoCache(prefix: String, olderThanMs: Long, profileId: String = LEGACY_PROFILE_ID)

    @Query("""
        DELETE FROM reco_cache WHERE profileId = :profileId AND substr(`key`, 1, length(:prefix)) = :prefix
        AND `key` IN (SELECT `key` FROM reco_cache
            WHERE profileId = :profileId AND substr(`key`, 1, length(:prefix)) = :prefix
            ORDER BY updated_at_ms DESC, `key` ASC LIMIT -1 OFFSET :limit)
    """)
    abstract suspend fun trimRecoCache(prefix: String, limit: Int, profileId: String)
    @Query("DELETE FROM reco_cache WHERE profileId = :profileId AND (`key` LIKE :prefix || '%')")
    abstract suspend fun deleteRecoCacheByPrefix(prefix: String, profileId: String = LEGACY_PROFILE_ID)
    @Upsert protected abstract suspend fun putProgress(progress: ProgressEntity)
    @Upsert protected abstract suspend fun putWatched(watched: WatchedEntity)

    @Query("SELECT * FROM track_preference WHERE profileId = :profileId AND (entity_key = :entity)")
    abstract suspend fun trackPreference(entity: String, profileId: String = LEGACY_PROFILE_ID): TrackPreferenceEntity?

    @Query("SELECT * FROM episode_file WHERE series_key = :series")
    abstract fun observeEpisodeFiles(series: String): Flow<List<EpisodeFileEntity>>

    @Query("SELECT * FROM episode_file WHERE series_key = :series AND source_key = :source")
    abstract suspend fun episodeFile(series: String, source: String): EpisodeFileEntity?

    @Query("SELECT * FROM manual_episode_file WHERE info_hash = :hash AND series_key = :series")
    abstract fun observeManualEpisodeFiles(hash: String, series: String): Flow<List<ManualEpisodeFileEntity>>

    @Query("SELECT COALESCE(MAX(revision), 0) FROM manual_episode_file WHERE info_hash = :hash")
    abstract suspend fun latestBindingRevision(hash: String): Long

    @Upsert abstract suspend fun putManualEpisodeFile(binding: ManualEpisodeFileEntity)

    @Query("DELETE FROM manual_episode_file WHERE info_hash = :hash AND file_path = :path AND series_key = :series")
    abstract suspend fun deleteManualEpisodeFile(hash: String, path: String, series: String)

    @Query("SELECT * FROM watched WHERE profileId = :profileId")
    abstract fun observeAllWatched(profileId: String = LEGACY_PROFILE_ID): Flow<List<WatchedEntity>>

    @Query("SELECT * FROM playback_progress WHERE profileId = :profileId AND (entity_key = :entity OR entity_key LIKE :entity || '/%')")
    abstract suspend fun progressOf(entity: String, profileId: String = LEGACY_PROFILE_ID): List<ProgressEntity>

    @Query("SELECT * FROM playback_progress WHERE profileId = :profileId ORDER BY updated_at_ms DESC, entity_key, source_key")
    abstract suspend fun progressForProfile(profileId: String): List<ProgressEntity>

    @Query("SELECT * FROM watched WHERE profileId = :profileId")
    abstract suspend fun marksForProfile(profileId: String): List<WatchedEntity>

    @Query("SELECT * FROM watched WHERE profileId = :profileId AND (entity_key LIKE :prefix || '%')")
    abstract fun observeWatchedWithPrefix(prefix: String, profileId: String = LEGACY_PROFILE_ID): Flow<List<WatchedEntity>>

    @Upsert protected abstract suspend fun putTrackPreference(pref: TrackPreferenceEntity)
    @Upsert protected abstract suspend fun putEpisodeFiles(files: List<EpisodeFileEntity>)

    @Query("DELETE FROM episode_file WHERE series_key = :series AND source_key = :source")
    protected abstract suspend fun deleteEpisodeFile(series: String, source: String)

    /** Device identity for the change journal; created once, kept across app updates. */
    @Transaction
    open suspend fun deviceId(newId: () -> String): String =
        meta(META_DEVICE_ID) ?: newId().also { putMeta(MetaEntity(META_DEVICE_ID, it)) }

    /** State and journal in one transaction: either both are stored or neither. */
    @Transaction
    internal open suspend fun record(progress: ProgressEntity, watched: List<WatchedEntity>, ops: List<PendingOp>, deviceId: String, nowMs: Long, log: RoomSyncEventLog, flush: Boolean) {
        val previous = progress(progress.entityKey, progress.sourceKey, progress.profileId)
        putProgress(progress)
        if (!flush && watched.isEmpty() && previous != null && previous.updatedAtMs < nowMs && hasSyncState()) {
            val op = ops.single()
            putProgressDraft(ProgressDraft(op.profileId, op.entityKey, op.subKey, op.opId, op.payload, deviceId, nowMs))
            bumpRevision(PROGRESS_REVISION)
            return
        }
        watched.forEach { putWatched(it) }
        captureSharedChanges(this, log, ops, deviceId, nowMs, flush)
    }

    @Transaction
    internal open suspend fun recordTracks(pref: TrackPreferenceEntity, op: PendingOp, deviceId: String, nowMs: Long, log: RoomSyncEventLog) {
        putTrackPreference(pref)
        captureSharedChanges(this, log, listOf(op), deviceId, nowMs)
    }

    /** [mapped]: confirmed episodes; [cleared]: source keys whose mapping the user removed. */
    @Transaction
    internal open suspend fun recordEpisodeFiles(series: String, mapped: List<EpisodeFileEntity>, cleared: List<String>, ops: List<PendingOp>, deviceId: String, nowMs: Long, log: RoomSyncEventLog) {
        cleared.forEach { deleteEpisodeFile(series, it) }
        putEpisodeFiles(mapped)
        captureSharedChanges(this, log, ops, deviceId, nowMs)
    }

    @Transaction
    internal open suspend fun recordWatched(watched: List<WatchedEntity>, ops: List<PendingOp>, deviceId: String, nowMs: Long, log: RoomSyncEventLog) {
        watched.forEach { putWatched(it) }
        captureSharedChanges(this, log, ops, deviceId, nowMs)
    }

    @Upsert abstract suspend fun putProgressRemote(progress: ProgressEntity)
    @Upsert abstract suspend fun putWatchedRemote(watched: WatchedEntity)
    @Upsert abstract suspend fun putTrackPreferenceRemote(pref: TrackPreferenceEntity)
    @Upsert abstract suspend fun putEpisodeFileRemote(file: EpisodeFileEntity)
    @Query("DELETE FROM episode_file WHERE series_key = :series AND source_key = :source")
    abstract suspend fun deleteEpisodeFileRemote(series: String, source: String)

    @Query("SELECT * FROM profiles ORDER BY createdAt, id") abstract fun observeProfiles(): Flow<List<ProfileEntity>>
    @Query("SELECT * FROM profiles ORDER BY createdAt, id") abstract suspend fun profiles(): List<ProfileEntity>
    @Query("SELECT * FROM profiles WHERE id = :id") abstract suspend fun profile(id: String): ProfileEntity?
    @Upsert abstract suspend fun putProfile(profile: ProfileEntity)
    @Query("DELETE FROM profiles WHERE id = :id") abstract suspend fun deleteProfile(id: String)
    @Query("DELETE FROM reco_cache WHERE profileId = :id") abstract suspend fun deleteProfileCache(id: String)

    @Query("SELECT * FROM playback_progress") abstract suspend fun allProgress(): List<ProgressEntity>
    @Query("SELECT * FROM watched") abstract suspend fun allWatched(): List<WatchedEntity>
    @Query("SELECT * FROM track_preference") abstract suspend fun allTracks(): List<TrackPreferenceEntity>
    @Query("SELECT * FROM episode_file") abstract suspend fun allMappings(): List<EpisodeFileEntity>
    @Query("DELETE FROM playback_progress") abstract suspend fun clearProgress()
    @Query("DELETE FROM watched") abstract suspend fun clearWatched()
    @Query("DELETE FROM track_preference") abstract suspend fun clearTracks()
    @Query("DELETE FROM episode_file") abstract suspend fun clearMappings()
    @Query("DELETE FROM playback_progress WHERE profileId = :profile AND entity_key = :entity AND source_key = :source")
    internal abstract suspend fun deleteProgressRow(profile: String, entity: String, source: String)
    @Query("DELETE FROM watched WHERE profileId = :profile AND entity_key = :entity")
    internal abstract suspend fun deleteWatchedRow(profile: String, entity: String)
    @Query("DELETE FROM track_preference WHERE profileId = :profile AND entity_key = :entity")
    internal abstract suspend fun deleteTrackRow(profile: String, entity: String)

    @Query("SELECT EXISTS(SELECT 1 FROM sync_state_chunks WHERE chunkIndex = 0)")
    internal abstract suspend fun hasSyncState(): Boolean

    @Upsert internal abstract suspend fun putProgressDraft(draft: ProgressDraft)
    @Query("SELECT * FROM sync_progress_drafts ORDER BY changedAt, opId")
    internal abstract suspend fun progressDrafts(): List<ProgressDraft>
    @Query("DELETE FROM sync_progress_drafts") internal abstract suspend fun clearProgressDrafts()

    @Query("INSERT OR REPLACE INTO local_meta (`key`, value) VALUES (:key, COALESCE((SELECT CAST(value AS INTEGER) FROM local_meta WHERE `key` = :key), 0) + 1)")
    internal abstract suspend fun bumpRevision(key: String)

    @Query("""
        SELECT COALESCE((SELECT CAST(value AS INTEGER) FROM local_meta WHERE `key` = 'sync.progressRevision'), 0) AS progress,
               COALESCE((SELECT CAST(value AS INTEGER) FROM local_meta WHERE `key` = 'sync.significantRevision'), 0) AS significant
    """)
    internal abstract fun observeSyncRevisions(): Flow<SyncRevisions>

    // Keep one snapshot across CursorWindows. Return unreadable state inside the read transaction
    // so a recoverable cursor error cannot mark an enclosing history write for rollback.
    @Transaction
    internal open suspend fun readableStateChunks(): List<ByteArray>? = try {
        syncStateChunks()
    } catch (e: android.database.sqlite.SQLiteBlobTooBigException) {
        null
    }

    @Query("SELECT bytes FROM sync_state_chunks WHERE chunkIndex >= 0 ORDER BY chunkIndex")
    internal abstract suspend fun syncStateChunks(): List<ByteArray>

    // Negative indexes preserve failed generations without reading their bytes into a CursorWindow.
    @Query("UPDATE sync_state_chunks SET chunkIndex = (SELECT base FROM (SELECT MIN(0, COALESCE(MIN(chunkIndex), 0)) AS base FROM sync_state_chunks LIMIT 1)) - chunkIndex - 1 WHERE chunkIndex >= 0")
    internal abstract suspend fun quarantineChunks()

    @Query("SELECT EXISTS(SELECT 1 FROM sync_state_chunks WHERE chunkIndex < 0)")
    internal abstract suspend fun hasQuarantinedState(): Boolean

    @Query("DELETE FROM local_meta WHERE `key` = :key")
    internal abstract suspend fun deleteRecoveryPart(key: String)

    @Query("DELETE FROM local_meta WHERE `key` GLOB 'sync.*-link.v3' OR `key` = 'sync.provider-status.v1'")
    internal abstract suspend fun unlinkSyncProviders()

    @Query("DELETE FROM sync_state_chunks WHERE chunkIndex >= :count")
    internal abstract suspend fun trimSyncStateChunks(count: Int)
    @Insert(onConflict = OnConflictStrategy.REPLACE) internal abstract suspend fun insertSyncStateChunks(chunks: List<SyncStateChunk>)

    private companion object {
        const val META_DEVICE_ID = "device_id"
    }
}

@Database(
    entities = [ProgressEntity::class, WatchedEntity::class, MetaEntity::class,
        TrackPreferenceEntity::class, EpisodeFileEntity::class, RecoCacheEntity::class,
        ManualEpisodeFileEntity::class, ProfileEntity::class, SyncStateChunk::class, ProgressDraft::class,
        SyncEventRow::class, SyncReceiptRow::class, SyncRouteHeadRow::class],
    version = 10,
)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun dao(): HistoryDao

    companion object {
        const val FILE_NAME = "history.db"

        @Volatile private var shared: HistoryDatabase? = null
        fun open(context: Context, name: String = FILE_NAME): HistoryDatabase {
            if (name != FILE_NAME) return build(context, name)
            return shared ?: synchronized(this) {
                shared ?: build(context, name).also { shared = it }
            }
        }

        private fun build(context: Context, name: String): HistoryDatabase =
            Room.databaseBuilder(context.applicationContext, HistoryDatabase::class.java, name)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("INSERT INTO local_meta (`key`, value) VALUES (?, '0')", arrayOf(RECOVERY_COUNT))
                    }
                })
                // Minimum supported database is v9 (decision 2026-12-16); older files are recreated.
                .fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4, 5, 6, 7, 8)
                .addMigrations(DropLamportJournalMigration)
                .build()
    }
}

/** v9 → v10: the prototype Lamport journal tables are gone; everything else of v9 is kept. */
internal object DropLamportJournalMigration : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS `sync_outbox`")
        db.execSQL("DROP TABLE IF EXISTS `sync_version`")
    }
}
