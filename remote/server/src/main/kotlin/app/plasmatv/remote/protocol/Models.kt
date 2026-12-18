package app.plasmatv.remote.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

interface CommandArgs
interface CommandResult
interface EventData

@Serializable
enum class ErrorCode { BAD_REQUEST, UNAUTHORIZED, FORBIDDEN_ORIGIN, CSRF, NOT_FOUND, UNSUPPORTED, CONFIRMATION_REQUIRED, STALE_PLAYBACK_SESSION, PROFILE_CHANGED, NO_ACTIVE_PROFILE, PIN_INCORRECT, PIN_LOCKED, PROFILE_LIMIT, LAST_PROFILE, NOT_CONFIGURED, UNREACHABLE, TIMEOUT, PAYLOAD_TOO_LARGE, RATE_LIMITED, INTERNAL }

@Serializable
enum class MediaType { movie, tv }

@Serializable
enum class OperationState { running, succeeded, failed, cancelled }

@Serializable
enum class ConnectionStatus { notConfigured, connecting, connected, unreachable }

@Serializable
enum class PlaybackAction { play, pause, seek, seekBy, audio, subtitles, next, stop }

@Serializable
enum class SettingScope { SHARED, PROFILE, DEVICE }

@Serializable
enum class SettingType { text, boolean, integer, decimal, choice, secret, list, address, json }

@Serializable
enum class CatalogSort { FOR_YOU, POPULAR, RATING, NEWEST }

@Serializable
enum class SettingsTestTarget { torrServer, search }

@Serializable
enum class ConnectionReason { ok, passwordRequired, invalidCredentials, notConfigured, unreachable, timeout, unsupported }

@Serializable
data class LocalizedText(
    val ru: String,
    val en: String
)

@Serializable
data class SettingSection(
    val id: String,
    val label: LocalizedText,
    val order: Int,
    val status: ConnectionReason? = null
)

@Serializable
data class CatalogGenre(
    val id: String,
    val label: String
)

@Serializable
data class CatalogFilters(
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val country: String? = null,
    val minRating: Double? = null,
    val runtimeFrom: Int? = null,
    val runtimeTo: Int? = null
)

@Serializable
data class RemoteError(
    val code: ErrorCode,
    val message: String,
    val retryAfterMs: Long? = null
)

@Serializable
data class EpisodeRef(
    val season: Int,
    val episode: Int
)

@Serializable
data class WatchProgress(
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean,
    val updatedAtMs: Long? = null
)

@Serializable
data class MediaSummary(
    val mediaKey: String,
    val type: MediaType,
    val title: String,
    val year: Int? = null,
    val posterUrl: String? = null,
    val progress: WatchProgress? = null,
    val tmdbRating: Double? = null
)

@Serializable
data class MediaDetails(
    val media: MediaSummary,
    val backdropUrl: String? = null,
    val overview: String,
    val genres: List<String>,
    val durationMs: Long? = null,
    val tmdbRating: Double? = null,
    val imdbRating: Double? = null,
    val favorite: Boolean,
    val seasons: List<Int>,
    val similar: List<MediaSummary>
)

@Serializable
data class Episode(
    val ref: EpisodeRef,
    val title: String,
    val stillUrl: String? = null,
    val durationMs: Long? = null,
    val progress: WatchProgress? = null,
    val airDate: String? = null
)

@Serializable
data class Release(
    val releaseId: String,
    val sourceId: String,
    val infoHash: String? = null,
    val title: String,
    val tags: List<String>,
    val seeds: Int? = null,
    val sizeBytes: Long? = null,
    val trackers: List<String>? = null,
    val quality: String? = null,
    val voices: List<String>? = null
)

@Serializable
data class ReleaseFile(
    val fileId: String,
    val path: String,
    val sizeBytes: Long,
    val episode: EpisodeRef? = null,
    val progress: WatchProgress? = null
)

@Serializable
data class Profile(
    val id: String,
    val name: String,
    val color: String,
    val hasPin: Boolean,
    val language: String? = null
)

@Serializable
data class ProfileSnapshot(
    val activeId: String?,
    val revision: Long,
    val profiles: List<Profile>
)

@Serializable
data class Track(
    val id: String,
    val label: String,
    val language: String? = null,
    val selected: Boolean,
    val supported: Boolean
)

@Serializable
data class PlaybackStats(
    val bufferMs: Long,
    val downloadBytesPerSecond: Long,
    val seeds: Int? = null
)

@Serializable
data class PlaybackState(
    val sessionId: String,
    val media: MediaSummary,
    val episode: EpisodeRef? = null,
    val episodeTitle: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val paused: Boolean,
    val audio: List<Track>,
    val subtitles: List<Track>,
    val stats: PlaybackStats,
    val backdropUrl: String? = null
)

@Serializable
data class Connections(
    val torrServer: ConnectionStatus,
    val search: ConnectionStatus,
    val sync: ConnectionStatus
)

@Serializable
data class Revisions(
    val catalog: Long,
    val library: Long,
    val settings: Long
)

@Serializable
data class BackendSnapshot(
    val profile: ProfileSnapshot,
    val playback: PlaybackState?,
    val connections: Connections,
    val revisions: Revisions,
    val tvName: String? = null,
    val preparationOperation: Operation? = null
)

@Serializable
data class StateSnapshot(
    val profile: ProfileSnapshot,
    val playback: PlaybackState?,
    val connections: Connections,
    val revisions: Revisions,
    val epoch: String,
    val sequence: Long,
    val tvName: String? = null,
    val preparationOperation: Operation? = null
)

@Serializable
data class SecretStatus(
    val set: Boolean,
    val needsReentry: Boolean = false
)

@Serializable
data class SettingOption(
    val value: JsonPrimitive,
    val label: LocalizedText
)

@Serializable
data class SettingField(
    val key: String,
    val version: Int,
    val section: String,
    val label: LocalizedText,
    val type: SettingType,
    val scope: SettingScope,
    val isSecret: Boolean,
    val remoteWritable: Boolean,
    val secretStatus: SecretStatus? = null,
    val options: List<SettingOption>,
    val minimum: Double? = null,
    val maximum: Double? = null,
    val description: LocalizedText? = null
)

@Serializable
data class SettingsValues(
    val revision: Long,
    val values: Map<String,JsonElement>,
    val secrets: Map<String,SecretStatus>
)

@Serializable
data class OperationProgress(
    val stage: String,
    val fraction: Double? = null
)

@Serializable(with = OperationResultSerializer::class)
data class OperationResult(
    val commandType: String,
    val result: CommandResult
)

@Serializable
data class Operation(
    val operationId: String,
    val state: OperationState,
    val progress: OperationProgress? = null,
    val result: OperationResult? = null,
    val error: RemoteError? = null
)

@Serializable
data class CatalogSearchArgs(
    val query: String,
    val type: MediaType? = null,
    val page: Int? = null
) : CommandArgs

@Serializable
data class CatalogSearchResult(
    val items: List<MediaSummary>,
    val page: Int,
    val totalPages: Int
) : CommandResult

@Serializable
data class CatalogBrowseArgs(
    val type: MediaType,
    val genre: String? = null,
    val filters: CatalogFilters? = null,
    val sort: CatalogSort? = null,
    val page: Int? = null
) : CommandArgs

@Serializable
data class CatalogBrowseResult(
    val items: List<MediaSummary>,
    val page: Int,
    val totalPages: Int
) : CommandResult

@Serializable
data class CatalogGenresArgs(
    val type: MediaType
) : CommandArgs

@Serializable
data class CatalogGenresResult(
    val genres: List<CatalogGenre>
) : CommandResult

@Serializable
data class CatalogDetailsArgs(
    val mediaKey: String
) : CommandArgs

@Serializable
data class CatalogDetailsResult(
    val details: MediaDetails
) : CommandResult

@Serializable
data class CatalogSeasonArgs(
    val mediaKey: String,
    val season: Int
) : CommandArgs

@Serializable
data class CatalogSeasonResult(
    val episodes: List<Episode>
) : CommandResult

@Serializable
data class ReleasesSearchArgs(
    val mediaKey: String,
    val episode: EpisodeRef? = null,
    val sourceId: String? = null
) : CommandArgs

@Serializable
data class ReleasesSearchResult(
    val items: List<Release>
) : CommandResult

@Serializable
data class ReleasesFilesArgs(
    val releaseId: String,
    val sourceId: String,
    val mediaKey: String
) : CommandArgs

@Serializable
data class ReleasesFilesResult(
    val infoHash: String,
    val files: List<ReleaseFile>
) : CommandResult

@Serializable
data class PlayAutoArgs(
    val mediaKey: String,
    val episode: EpisodeRef? = null
) : CommandArgs

@Serializable
data class PlayAutoResult(
    val sessionId: String
) : CommandResult

@Serializable
data class PlayReleaseArgs(
    val mediaKey: String,
    val releaseId: String,
    val sourceId: String,
    val infoHash: String? = null,
    val fileId: String,
    val episode: EpisodeRef? = null
) : CommandArgs

@Serializable
data class PlayReleaseResult(
    val sessionId: String
) : CommandResult

@Serializable
data class PlaybackCommandArgs(
    val sessionId: String,
    val action: PlaybackAction,
    val positionMs: Long? = null,
    val offsetMs: Long? = null,
    val trackId: String? = null
) : CommandArgs

@Serializable
data class PlaybackCommandResult(
    val applied: Boolean
) : CommandResult

@Serializable
data class LibraryContinueArgs(
    val page: Int? = null
) : CommandArgs

@Serializable
data class LibraryContinueResult(
    val items: List<LibraryItem>,
    val page: Int,
    val totalPages: Int
) : CommandResult

@Serializable
data class LibraryFavoritesArgs(
    val page: Int? = null
) : CommandArgs

@Serializable
data class LibraryFavoritesResult(
    val items: List<LibraryItem>,
    val page: Int,
    val totalPages: Int
) : CommandResult

@Serializable
data class LibraryHistoryArgs(
    val page: Int? = null
) : CommandArgs

@Serializable
data class LibraryHistoryResult(
    val items: List<LibraryItem>,
    val page: Int,
    val totalPages: Int
) : CommandResult

@Serializable
data class LibraryItem(
    val media: MediaSummary,
    val episode: EpisodeRef? = null,
    val newEpisodes: Int? = null,
    val backdropUrl: String? = null,
    val addedAtMs: Long? = null,
    val episodeAirDate: String? = null
)

@Serializable
data class FavoriteToggleArgs(
    val mediaKey: String
) : CommandArgs

@Serializable
data class FavoriteToggleResult(
    val favorite: Boolean
) : CommandResult

@Serializable
data class HistoryRemoveArgs(
    val mediaKey: String,
    val episode: EpisodeRef? = null
) : CommandArgs

@Serializable
data class HistoryRemoveResult(
    val removed: Boolean
) : CommandResult

@Serializable
data class HistoryMarkWatchedArgs(
    val mediaKey: String,
    val episode: EpisodeRef? = null,
    val watched: Boolean
) : CommandArgs

@Serializable
data class HistoryMarkWatchedResult(
    val updated: Boolean
) : CommandResult

@Serializable
class ProfilesListArgs : CommandArgs

@Serializable
data class ProfilesListResult(
    val profile: ProfileSnapshot
) : CommandResult

@Serializable
data class ProfilesSwitchArgs(
    val profileId: String,
    val pin: String? = null
) : CommandArgs {
    override fun toString(): String = "ProfilesSwitchArgs(<redacted>)"
}

@Serializable
data class ProfilesSwitchResult(
    val profile: ProfileSnapshot
) : CommandResult

@Serializable
data class ProfilesCreateArgs(
    val name: String,
    val color: String,
    val language: String? = null,
    val newPin: String? = null
) : CommandArgs {
    override fun toString(): String = "ProfilesCreateArgs(<redacted>)"
}

@Serializable
data class ProfilesCreateResult(
    val profile: ProfileSnapshot
) : CommandResult

@Serializable
data class ProfilesUpdateArgs(
    val profileId: String,
    val name: String,
    val color: String,
    val language: String? = null,
    val pin: String? = null,
    val newPin: String? = null
) : CommandArgs {
    override fun toString(): String = "ProfilesUpdateArgs(<redacted>)"
}

@Serializable
data class ProfilesUpdateResult(
    val profile: ProfileSnapshot
) : CommandResult

@Serializable
data class ProfilesDeleteArgs(
    val profileId: String,
    val pin: String? = null
) : CommandArgs {
    override fun toString(): String = "ProfilesDeleteArgs(<redacted>)"
}

@Serializable
data class ProfilesDeleteResult(
    val profile: ProfileSnapshot
) : CommandResult

@Serializable
data class ProfilesClearPinArgs(
    val profileId: String
) : CommandArgs

@Serializable
data class ProfilesClearPinResult(
    val profile: ProfileSnapshot
) : CommandResult

@Serializable
class SettingsSchemaArgs : CommandArgs

@Serializable
data class SettingsSchemaResult(
    val fields: List<SettingField>,
    val sections: List<SettingSection>
) : CommandResult

@Serializable
data class SettingsGetArgs(
    val keys: List<String>? = null
) : CommandArgs

@Serializable
data class SettingsGetResult(
    val settings: SettingsValues
) : CommandResult

@Serializable
data class SettingsUpdateArgs(
    val values: Map<String,JsonElement>
) : CommandArgs { override fun toString(): String = "SettingsUpdateArgs(<redacted>)" }

@Serializable
data class SettingsUpdateResult(
    val settings: SettingsValues
) : CommandResult

@Serializable
data class SecretSetArgs(
    val key: String,
    val value: String
) : CommandArgs {
    override fun toString(): String = "SecretSetArgs(<redacted>)"
}

@Serializable
data class SecretSetResult(
    val status: SecretStatus
) : CommandResult

@Serializable
data class SecretClearArgs(
    val key: String
) : CommandArgs

@Serializable
data class SecretClearResult(
    val status: SecretStatus
) : CommandResult

@Serializable
data class SettingsTestArgs(
    val target: SettingsTestTarget,
    val sourceId: String? = null
) : CommandArgs

@Serializable
data class SettingsTestResult(
    val status: ConnectionStatus,
    val reason: ConnectionReason,
    val version: String? = null,
    val latencyMs: Long? = null,
    val message: LocalizedText? = null
) : CommandResult

@Serializable
data class SyncConnectArgs(
    val providerId: String
) : CommandArgs

@Serializable
data class SyncConnectResult(
    val authorizationUrl: String? = null,
    val userCode: String? = null
) : CommandResult { override fun toString(): String = "SyncConnectResult(<redacted>)" }

@Serializable
data class PlaybackStateEvent(
    val playback: PlaybackState?
) : EventData

@Serializable
data class PlaybackPositionEvent(
    val sessionId: String,
    val positionMs: Long,
    val durationMs: Long
) : EventData

@Serializable
data class ProfileChangedEvent(
    val profile: ProfileSnapshot
) : EventData

@Serializable
data class LibraryChangedEvent(
    val revision: Long
) : EventData

@Serializable
data class SettingsChangedEvent(
    val revision: Long
) : EventData

@Serializable
data class OperationProgressEvent(
    val operation: Operation
) : EventData

@Serializable
data class OperationDoneEvent(
    val operation: Operation
) : EventData

@Serializable
data class SessionRevokedEvent(
    val reason: String
) : EventData
