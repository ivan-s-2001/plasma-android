package app.plasmatv.remote.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

import kotlinx.serialization.KSerializer

class CommandDefinition<A : CommandArgs, R : CommandResult>(val args: KSerializer<A>, val result: KSerializer<R>)

object ProtocolRegistry {
    val commands: Map<String, CommandDefinition<out CommandArgs, out CommandResult>> = mapOf(
        "search.servers.list" to CommandDefinition(SearchServersArgs.serializer(), SearchServersResult.serializer()),
        "search.servers.add" to CommandDefinition(SearchServersArgs.serializer(), SearchServersResult.serializer()),
        "search.servers.update" to CommandDefinition(SearchServersArgs.serializer(), SearchServersResult.serializer()),
        "search.servers.remove" to CommandDefinition(SearchServersArgs.serializer(), SearchServersResult.serializer()),
        "search.servers.reorder" to CommandDefinition(SearchServersArgs.serializer(), SearchServersResult.serializer()),
        "search.servers.select" to CommandDefinition(SearchServersArgs.serializer(), SearchServersResult.serializer()),
        "search.servers.test" to CommandDefinition(SearchServersArgs.serializer(), SearchServersResult.serializer()),
        "catalog.search" to CommandDefinition(CatalogSearchArgs.serializer(), CatalogSearchResult.serializer()),
        "catalog.browse" to CommandDefinition(CatalogBrowseArgs.serializer(), CatalogBrowseResult.serializer()),
        "catalog.genres" to CommandDefinition(CatalogGenresArgs.serializer(), CatalogGenresResult.serializer()),
        "catalog.details" to CommandDefinition(CatalogDetailsArgs.serializer(), CatalogDetailsResult.serializer()),
        "catalog.season" to CommandDefinition(CatalogSeasonArgs.serializer(), CatalogSeasonResult.serializer()),
        "releases.search" to CommandDefinition(ReleasesSearchArgs.serializer(), ReleasesSearchResult.serializer()),
        "releases.files" to CommandDefinition(ReleasesFilesArgs.serializer(), ReleasesFilesResult.serializer()),
        "play.auto" to CommandDefinition(PlayAutoArgs.serializer(), PlayAutoResult.serializer()),
        "play.release" to CommandDefinition(PlayReleaseArgs.serializer(), PlayReleaseResult.serializer()),
        "playback.command" to CommandDefinition(PlaybackCommandArgs.serializer(), PlaybackCommandResult.serializer()),
        "library.continue" to CommandDefinition(LibraryContinueArgs.serializer(), LibraryContinueResult.serializer()),
        "library.favorites" to CommandDefinition(LibraryFavoritesArgs.serializer(), LibraryFavoritesResult.serializer()),
        "library.history" to CommandDefinition(LibraryHistoryArgs.serializer(), LibraryHistoryResult.serializer()),
        "favorite.toggle" to CommandDefinition(FavoriteToggleArgs.serializer(), FavoriteToggleResult.serializer()),
        "history.remove" to CommandDefinition(HistoryRemoveArgs.serializer(), HistoryRemoveResult.serializer()),
        "history.markWatched" to CommandDefinition(HistoryMarkWatchedArgs.serializer(), HistoryMarkWatchedResult.serializer()),
        "profiles.list" to CommandDefinition(ProfilesListArgs.serializer(), ProfilesListResult.serializer()),
        "profiles.switch" to CommandDefinition(ProfilesSwitchArgs.serializer(), ProfilesSwitchResult.serializer()),
        "profiles.create" to CommandDefinition(ProfilesCreateArgs.serializer(), ProfilesCreateResult.serializer()),
        "profiles.update" to CommandDefinition(ProfilesUpdateArgs.serializer(), ProfilesUpdateResult.serializer()),
        "profiles.delete" to CommandDefinition(ProfilesDeleteArgs.serializer(), ProfilesDeleteResult.serializer()),
        "profiles.clearPin" to CommandDefinition(ProfilesClearPinArgs.serializer(), ProfilesClearPinResult.serializer()),
        "settings.schema" to CommandDefinition(SettingsSchemaArgs.serializer(), SettingsSchemaResult.serializer()),
        "settings.get" to CommandDefinition(SettingsGetArgs.serializer(), SettingsGetResult.serializer()),
        "settings.update" to CommandDefinition(SettingsUpdateArgs.serializer(), SettingsUpdateResult.serializer()),
        "secret.set" to CommandDefinition(SecretSetArgs.serializer(), SecretSetResult.serializer()),
        "secret.clear" to CommandDefinition(SecretClearArgs.serializer(), SecretClearResult.serializer()),
        "settings.test" to CommandDefinition(SettingsTestArgs.serializer(), SettingsTestResult.serializer()),
        "sync.connect" to CommandDefinition(SyncConnectArgs.serializer(), SyncConnectResult.serializer())
    )
    val events: Map<String, KSerializer<out EventData>> = mapOf(
        "playback.state" to PlaybackStateEvent.serializer(),
        "playback.position" to PlaybackPositionEvent.serializer(),
        "profile.changed" to ProfileChangedEvent.serializer(),
        "library.changed" to LibraryChangedEvent.serializer(),
        "settings.changed" to SettingsChangedEvent.serializer(),
        "operation.progress" to OperationProgressEvent.serializer(),
        "operation.done" to OperationDoneEvent.serializer(),
        "session.revoked" to SessionRevokedEvent.serializer()
    )
}
