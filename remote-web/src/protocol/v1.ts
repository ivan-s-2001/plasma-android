// Protocol v1. Long values use JSON numbers; producers must stay within JS safe integers.
export type JsonPrimitive = string | number | boolean | null;
export type JsonObject = { [key: string]: JsonValue };
export type JsonElement = JsonValue;
export type JsonValue = JsonPrimitive | JsonValue[] | JsonObject;

export type ErrorCode = "BAD_REQUEST" | "UNAUTHORIZED" | "FORBIDDEN_ORIGIN" | "CSRF" | "NOT_FOUND" | "UNSUPPORTED" | "CONFIRMATION_REQUIRED" | "STALE_PLAYBACK_SESSION" | "PROFILE_CHANGED" | "NO_ACTIVE_PROFILE" | "PIN_INCORRECT" | "PIN_LOCKED" | "PROFILE_LIMIT" | "LAST_PROFILE" | "NOT_CONFIGURED" | "UNREACHABLE" | "TIMEOUT" | "PAYLOAD_TOO_LARGE" | "RATE_LIMITED" | "INTERNAL";
export type MediaType = "movie" | "tv";
export type OperationState = "running" | "succeeded" | "failed" | "cancelled";
export type ConnectionStatus = "notConfigured" | "connecting" | "connected" | "unreachable";
export type PlaybackAction = "play" | "pause" | "seek" | "seekBy" | "audio" | "subtitles" | "next" | "stop";
export type SettingScope = "SHARED" | "PROFILE" | "DEVICE";
export type SettingType = "text" | "boolean" | "integer" | "decimal" | "choice" | "secret" | "list" | "address" | "json";
export type CatalogSort = "FOR_YOU" | "POPULAR" | "RATING" | "NEWEST";
export type SettingsTestTarget = "torrServer" | "search";
export type ConnectionReason = "ok" | "passwordRequired" | "invalidCredentials" | "notConfigured" | "unreachable" | "timeout" | "unsupported";
export interface LocalizedText {
  ru: string;
  en: string;
}

export interface SettingSection {
  id: string;
  label: LocalizedText;
  order: number;
  status?: ConnectionReason | null;
}

export interface CatalogGenre {
  id: string;
  label: string;
}

export interface CatalogFilters {
  yearFrom?: number | null;
  yearTo?: number | null;
  country?: string | null;
  minRating?: number | null;
  runtimeFrom?: number | null;
  runtimeTo?: number | null;
}

export interface RemoteError {
  code: ErrorCode;
  message: string;
  retryAfterMs?: number | null;
}

export interface EpisodeRef {
  season: number;
  episode: number;
}

export interface WatchProgress {
  positionMs: number;
  durationMs: number;
  watched: boolean;
  updatedAtMs?: number | null;
}

export interface MediaSummary {
  mediaKey: string;
  type: MediaType;
  title: string;
  year?: number | null;
  posterUrl?: string | null;
  progress?: WatchProgress | null;
  tmdbRating?: number | null;
}

export interface MediaDetails {
  media: MediaSummary;
  backdropUrl?: string | null;
  overview: string;
  genres: Array<string>;
  durationMs?: number | null;
  tmdbRating?: number | null;
  imdbRating?: number | null;
  favorite: boolean;
  seasons: Array<number>;
  similar: Array<MediaSummary>;
}

export interface Episode {
  ref: EpisodeRef;
  title: string;
  stillUrl?: string | null;
  durationMs?: number | null;
  progress?: WatchProgress | null;
  airDate?: string | null;
}

export interface Release {
  releaseId: string;
  sourceId: string;
  infoHash?: string | null;
  title: string;
  tags: Array<string>;
  seeds?: number | null;
  sizeBytes?: number | null;
  trackers?: Array<string> | null;
  quality?: string | null;
  voices?: Array<string> | null;
}

export interface ReleaseFile {
  fileId: string;
  path: string;
  sizeBytes: number;
  episode?: EpisodeRef | null;
  progress?: WatchProgress | null;
}

export interface Profile {
  id: string;
  name: string;
  color: string;
  hasPin: boolean;
  language?: string | null;
}

export interface ProfileSnapshot {
  activeId: string | null;
  revision: number;
  profiles: Array<Profile>;
}

export interface Track {
  id: string;
  label: string;
  language?: string | null;
  selected: boolean;
  supported: boolean;
}

export interface PlaybackStats {
  bufferMs: number;
  downloadBytesPerSecond: number;
  seeds?: number | null;
}

export interface PlaybackState {
  sessionId: string;
  media: MediaSummary;
  episode?: EpisodeRef | null;
  episodeTitle?: string | null;
  positionMs: number;
  durationMs: number;
  paused: boolean;
  audio: Array<Track>;
  subtitles: Array<Track>;
  stats: PlaybackStats;
  backdropUrl?: string | null;
}

export interface Connections {
  torrServer: ConnectionStatus;
  search: ConnectionStatus;
  sync: ConnectionStatus;
}

export interface Revisions {
  catalog: number;
  library: number;
  settings: number;
}

export interface BackendSnapshot {
  profile: ProfileSnapshot;
  playback: PlaybackState | null;
  connections: Connections;
  revisions: Revisions;
  tvName?: string | null;
  preparationOperation?: Operation | null;
}

export interface StateSnapshot {
  profile: ProfileSnapshot;
  playback: PlaybackState | null;
  connections: Connections;
  revisions: Revisions;
  epoch: string;
  sequence: number;
  tvName?: string | null;
  preparationOperation?: Operation | null;
}

export interface SecretStatus {
  set: boolean;
  needsReentry?: boolean;
}

export interface SettingOption {
  value: JsonPrimitive;
  label: LocalizedText;
}

export interface SettingField {
  description?: LocalizedText | null;
  key: string;
  version: number;
  section: string;
  label: LocalizedText;
  type: SettingType;
  scope: SettingScope;
  isSecret: boolean;
  remoteWritable: boolean;
  secretStatus?: SecretStatus | null;
  options: Array<SettingOption>;
  minimum?: number | null;
  maximum?: number | null;
}

export interface SettingsValues {
  revision: number;
  values: Record<string, JsonElement>;
  secrets: Record<string, SecretStatus>;
}

export interface OperationProgress {
  stage: string;
  fraction?: number | null;
}

export type OperationResult = { [K in CommandType]: { commandType: K; result: CommandMap[K]["result"] } }[CommandType];

export interface Operation {
  operationId: string;
  state: OperationState;
  progress?: OperationProgress | null;
  result?: OperationResult | null;
  error?: RemoteError | null;
}

export interface CatalogSearchArgs {
  query: string;
  type?: MediaType | null;
  page?: number | null;
}

export interface CatalogSearchResult {
  items: Array<MediaSummary>;
  page: number;
  totalPages: number;
}

export interface CatalogBrowseArgs {
  type: MediaType;
  genre?: string | null;
  filters?: CatalogFilters | null;
  sort?: CatalogSort | null;
  page?: number | null;
}

export interface CatalogBrowseResult {
  items: Array<MediaSummary>;
  page: number;
  totalPages: number;
}

export interface CatalogGenresArgs {
  type: MediaType;
}

export interface CatalogGenresResult {
  genres: Array<CatalogGenre>;
}

export interface CatalogDetailsArgs {
  mediaKey: string;
}

export interface CatalogDetailsResult {
  details: MediaDetails;
}

export interface CatalogSeasonArgs {
  mediaKey: string;
  season: number;
}

export interface CatalogSeasonResult {
  episodes: Array<Episode>;
}

export interface ReleasesSearchArgs {
  mediaKey: string;
  episode?: EpisodeRef | null;
  sourceId?: string | null;
}

export interface ReleasesSearchResult {
  items: Array<Release>;
}

export interface ReleasesFilesArgs {
  releaseId: string;
  sourceId: string;
  mediaKey: string;
}

export interface ReleasesFilesResult {
  infoHash: string;
  files: Array<ReleaseFile>;
}

export interface PlayAutoArgs {
  mediaKey: string;
  episode?: EpisodeRef | null;
}

export interface PlayAutoResult {
  sessionId: string;
}

export interface PlayReleaseArgs {
  mediaKey: string;
  releaseId: string;
  sourceId: string;
  infoHash?: string | null;
  fileId: string;
  episode?: EpisodeRef | null;
}

export interface PlayReleaseResult {
  sessionId: string;
}

export interface PlaybackCommandArgs {
  sessionId: string;
  action: PlaybackAction;
  positionMs?: number | null;
  offsetMs?: number | null;
  trackId?: string | null;
}

export interface PlaybackCommandResult {
  applied: boolean;
}

export interface LibraryContinueArgs {
  page?: number | null;
}

export interface LibraryContinueResult {
  items: Array<LibraryItem>;
  page: number;
  totalPages: number;
}

export interface LibraryFavoritesArgs {
  page?: number | null;
}

export interface LibraryFavoritesResult {
  items: Array<LibraryItem>;
  page: number;
  totalPages: number;
}

export interface LibraryHistoryArgs {
  page?: number | null;
}

export interface LibraryHistoryResult {
  items: Array<LibraryItem>;
  page: number;
  totalPages: number;
}

export interface LibraryItem {
  media: MediaSummary;
  episode?: EpisodeRef | null;
  newEpisodes?: number | null;
  backdropUrl?: string | null;
  addedAtMs?: number | null;
  episodeAirDate?: string | null;
}

export interface FavoriteToggleArgs {
  mediaKey: string;
}

export interface FavoriteToggleResult {
  favorite: boolean;
}

export interface HistoryRemoveArgs {
  mediaKey: string;
  episode?: EpisodeRef | null;
}

export interface HistoryRemoveResult {
  removed: boolean;
}

export interface HistoryMarkWatchedArgs {
  mediaKey: string;
  episode?: EpisodeRef | null;
  watched: boolean;
}

export interface HistoryMarkWatchedResult {
  updated: boolean;
}

export interface ProfilesListArgs {
}

export interface ProfilesListResult {
  profile: ProfileSnapshot;
}

export interface ProfilesSwitchArgs {
  profileId: string;
  pin?: string | null;
}

export interface ProfilesSwitchResult {
  profile: ProfileSnapshot;
}

export interface ProfilesCreateArgs {
  name: string;
  color: string;
  language?: string | null;
  newPin?: string | null;
}

export interface ProfilesCreateResult {
  profile: ProfileSnapshot;
}

export interface ProfilesUpdateArgs {
  profileId: string;
  name: string;
  color: string;
  language?: string | null;
  pin?: string | null;
  newPin?: string | null;
}

export interface ProfilesUpdateResult {
  profile: ProfileSnapshot;
}

export interface ProfilesDeleteArgs {
  profileId: string;
  pin?: string | null;
}

export interface ProfilesDeleteResult {
  profile: ProfileSnapshot;
}

export interface ProfilesClearPinArgs {
  profileId: string;
}

export interface ProfilesClearPinResult {
  profile: ProfileSnapshot;
}

export interface SettingsSchemaArgs {
}

export interface SettingsSchemaResult {
  fields: Array<SettingField>;
  sections: Array<SettingSection>;
}

export interface SettingsGetArgs {
  keys?: Array<string> | null;
}

export interface SettingsGetResult {
  settings: SettingsValues;
}

export interface SettingsUpdateArgs {
  values: Record<string, JsonElement>;
}

export interface SettingsUpdateResult {
  settings: SettingsValues;
}

export interface SecretSetArgs {
  key: string;
  value: string;
}

export interface SecretSetResult {
  status: SecretStatus;
}

export interface SecretClearArgs {
  key: string;
}

export interface SecretClearResult {
  status: SecretStatus;
}

export interface SettingsTestArgs {
  target: SettingsTestTarget;
  sourceId?: string | null;
}

export interface SettingsTestResult {
  status: ConnectionStatus;
  reason: ConnectionReason;
  version?: string | null;
  latencyMs?: number | null;
  message?: LocalizedText | null;
}

export interface SyncConnectArgs {
  providerId: string;
}

export interface SyncConnectResult {
  authorizationUrl?: string | null;
  userCode?: string | null;
}

export interface PlaybackStateEvent {
  playback: PlaybackState | null;
}

export interface PlaybackPositionEvent {
  sessionId: string;
  positionMs: number;
  durationMs: number;
}

export interface ProfileChangedEvent {
  profile: ProfileSnapshot;
}

export interface LibraryChangedEvent {
  revision: number;
}

export interface SettingsChangedEvent {
  revision: number;
}

export interface OperationProgressEvent {
  operation: Operation;
}

export interface OperationDoneEvent {
  operation: Operation;
}

export interface SessionRevokedEvent {
  reason: string;
}

export interface CommandMap {
  "search.servers.list": { args: SearchServersArgs; result: SearchServersResult };
  "search.servers.add": { args: SearchServersArgs; result: SearchServersResult };
  "search.servers.update": { args: SearchServersArgs; result: SearchServersResult };
  "search.servers.remove": { args: SearchServersArgs; result: SearchServersResult };
  "search.servers.reorder": { args: SearchServersArgs; result: SearchServersResult };
  "search.servers.select": { args: SearchServersArgs; result: SearchServersResult };
  "search.servers.test": { args: SearchServersArgs; result: SearchServersResult };

  "catalog.search": { args: CatalogSearchArgs; result: CatalogSearchResult };
  "catalog.browse": { args: CatalogBrowseArgs; result: CatalogBrowseResult };
  "catalog.genres": { args: CatalogGenresArgs; result: CatalogGenresResult };
  "catalog.details": { args: CatalogDetailsArgs; result: CatalogDetailsResult };
  "catalog.season": { args: CatalogSeasonArgs; result: CatalogSeasonResult };
  "releases.search": { args: ReleasesSearchArgs; result: ReleasesSearchResult };
  "releases.files": { args: ReleasesFilesArgs; result: ReleasesFilesResult };
  "play.auto": { args: PlayAutoArgs; result: PlayAutoResult };
  "play.release": { args: PlayReleaseArgs; result: PlayReleaseResult };
  "playback.command": { args: PlaybackCommandArgs; result: PlaybackCommandResult };
  "library.continue": { args: LibraryContinueArgs; result: LibraryContinueResult };
  "library.favorites": { args: LibraryFavoritesArgs; result: LibraryFavoritesResult };
  "library.history": { args: LibraryHistoryArgs; result: LibraryHistoryResult };
  "favorite.toggle": { args: FavoriteToggleArgs; result: FavoriteToggleResult };
  "history.remove": { args: HistoryRemoveArgs; result: HistoryRemoveResult };
  "history.markWatched": { args: HistoryMarkWatchedArgs; result: HistoryMarkWatchedResult };
  "profiles.list": { args: ProfilesListArgs; result: ProfilesListResult };
  "profiles.switch": { args: ProfilesSwitchArgs; result: ProfilesSwitchResult };
  "profiles.create": { args: ProfilesCreateArgs; result: ProfilesCreateResult };
  "profiles.update": { args: ProfilesUpdateArgs; result: ProfilesUpdateResult };
  "profiles.delete": { args: ProfilesDeleteArgs; result: ProfilesDeleteResult };
  "profiles.clearPin": { args: ProfilesClearPinArgs; result: ProfilesClearPinResult };
  "settings.schema": { args: SettingsSchemaArgs; result: SettingsSchemaResult };
  "settings.get": { args: SettingsGetArgs; result: SettingsGetResult };
  "settings.update": { args: SettingsUpdateArgs; result: SettingsUpdateResult };
  "secret.set": { args: SecretSetArgs; result: SecretSetResult };
  "secret.clear": { args: SecretClearArgs; result: SecretClearResult };
  "settings.test": { args: SettingsTestArgs; result: SettingsTestResult };
  "sync.connect": { args: SyncConnectArgs; result: SyncConnectResult };
}
export type CommandType = keyof CommandMap;
export type Command<T extends CommandType = CommandType> = { [K in T]: { id: string; type: K; args: CommandMap[K]["args"]; confirmed?: boolean; expectedProfileRevision?: number } }[T];
export type CommandOutcome<T extends CommandType = CommandType> = ({ id: string } & ({ result: CommandMap[T]["result"]; operationId?: never; error?: never } | { operationId: string; result?: never; error?: never })) | { id: string | null; error: RemoteError; result?: never; operationId?: never };
export interface EventMap {
  "playback.state": PlaybackStateEvent;
  "playback.position": PlaybackPositionEvent;
  "profile.changed": ProfileChangedEvent;
  "library.changed": LibraryChangedEvent;
  "settings.changed": SettingsChangedEvent;
  "operation.progress": OperationProgressEvent;
  "operation.done": OperationDoneEvent;
  "session.revoked": SessionRevokedEvent;
}
export type DomainEventType = Exclude<keyof EventMap, "session.revoked">;
export type BackendEvent = { [K in DomainEventType]: { type: K; data: EventMap[K] } }[DomainEventType];
export type DomainRemoteEvent = { [K in DomainEventType]: { epoch: string; sequence: number; type: K; data: EventMap[K] } }[DomainEventType];
export interface SessionRevokedMessage { type: "session.revoked"; data: SessionRevokedEvent; epoch?: never; sequence?: never }
export type RemoteEvent = DomainRemoteEvent | SessionRevokedMessage;

export interface SearchServersArgs { id?: string | null; name?: string | null; url?: string | null; serverType?: string | null; enabled?: boolean | null; order?: Array<string> | null; }
export interface SearchServerView { id: string; name: string; url: string; serverType: string; builtin: boolean; enabled: boolean; position: number; keyStatus: SecretStatus; }
export interface SearchServersResult { servers: Array<SearchServerView>; sourceId?: string | null; status?: ConnectionStatus | null; }
/** POST /api/pair: no session or CSRF header required; use one credential from the TV. */
export interface PairCodeRequest {
  code: string;
}
export interface PairTokenRequest {
  token: string;
}
export type PairRequest = PairCodeRequest | PairTokenRequest;
/** HTTP 200 also sets the HttpOnly session cookie. Clients obtain CSRF from GET /api/state. */
export interface PairResponse {
  deviceId: string;
  /** Compatibility field returned by the TV; clients read X-CSRF-Token after pairing. */
  csrfToken: string;
}
export interface PairErrorResponse {
  id: null;
  error: RemoteError;
}
