package app.plasmatv.tv.data

import android.content.Context
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import androidx.annotation.StringRes
import androidx.room.withTransaction
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.sync.Address
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.LEGACY_PROFILE_ID
import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.core.sync.profileSection
import app.plasmatv.tv.R
import app.plasmatv.tv.data.profile.CurrentProfile
import app.plasmatv.tv.data.profile.profileSection
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.plasmatv.core.model.source.BuiltinSearchServers
import app.plasmatv.core.model.source.SearchServer
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchRuntimeState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.serialization.json.*
import app.plasmatv.core.model.source.AutoPick
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Sync scope of a setting (docs/14-sync.md). Every key is registered explicitly; a new key never
 * becomes shared by accident. Secrets are always DEVICE and never exported or synced.
 */
enum class SettingScope { DEVICE, SHARED }

/** JSON form of a SHARED value. Addresses are [TEXT]; a [LIST] is passed to [SettingsRepository.setAll] as [encodeList]. */
enum class SettingType { BOOLEAN, TEXT, INT, LIST, JSON }

data class SettingMetadata(val section: String, val ru: String, val en: String,
                           val options: List<String> = emptyList(), val minimum: Int? = null, val maximum: Int? = null,
                           val optionText: (String) -> SettingText = SettingText::Literal)

/** Name of a setting option for the phone, worded as on the TV. */
sealed interface SettingText {
    /** A string of this app: Russian from `values`, English from `values-en`. [number] fills its argument. */
    data class Resource(@param:StringRes val id: Int, val number: Int? = null) : SettingText
    /** The same in every language: "4K", "1080p", a number. */
    data class Literal(val text: String) : SettingText
}

private fun qualityText(value: String): SettingText = VideoResolution.entries.firstOrNull { it.name == value }
    ?.let { SettingText.Literal(AutoPick.qualityLabel(it)) } ?: SettingText.Resource(R.string.profile_onb_quality_any)

private fun voiceText(value: String) = SettingText.Resource(voiceLongName(VoiceKind.valueOf(value)))

/** The full name of a translation kind, as a resource: both languages of the TV and of the phone use it. */
internal fun voiceLongName(kind: VoiceKind): Int = when (kind) {
    VoiceKind.DUB -> R.string.profile_onb_voice_dub
    VoiceKind.MVO -> R.string.setting_voice_mvo
    VoiceKind.DVO -> R.string.setting_voice_dvo
    VoiceKind.VO -> R.string.setting_voice_vo
    VoiceKind.AVO -> R.string.setting_voice_avo
    VoiceKind.AMATEUR -> R.string.setting_voice_amateur
    VoiceKind.ORIGINAL -> R.string.profile_onb_voice_original
}

internal val VOICE_LANGUAGE_TEXT = linkedMapOf("ru" to R.string.setting_language_ru, "uk" to R.string.setting_language_uk,
    "en" to R.string.setting_language_en)

private fun subtitleText(value: String) = SettingText.Resource(subtitleName(SubtitleDefault.valueOf(value)))

internal fun subtitleName(choice: SubtitleDefault): Int = when (choice) {
    SubtitleDefault.OFF -> R.string.profile_onb_subtitles_off
    SubtitleDefault.IF_AUDIO_DIFFERS -> R.string.profile_onb_subtitles_audio
    SubtitleDefault.ALWAYS -> R.string.profile_onb_subtitles_always
}

private fun interfaceLanguageText(value: String) = SettingText.Resource(
    if (value == "en-US") R.string.profile_onb_lang_en else R.string.profile_onb_lang_ru)

private fun screensaverText(value: String): SettingText = value.toInt().let {
    if (it <= 0) SettingText.Resource(R.string.setting_screensaver_off) else SettingText.Resource(R.string.setting_screensaver_after, it)
}

/** Explicit phone allowlist while Q15 is open. Service keys and the phone-remote section stay private. */
internal fun settingMetadata(name: String): SettingMetadata? = when (name) {
    "sync.plasma.url" -> SettingMetadata("SYNC", "Адрес Plasma Sync", "Plasma Sync address")
    "sync.plasma.password" -> SettingMetadata("SYNC", "Войти в Plasma Sync (пароль)", "Sign in to Plasma Sync (password)")
    "tmdb.proxyUrl" -> SettingMetadata("CATALOG", "Свой прокси TMDB", "Custom TMDB proxy")
    "torrserver.url" -> SettingMetadata("TORRSERVER", "Адрес", "Address")
    "torrserver.user" -> SettingMetadata("TORRSERVER", "Логин", "Username")
    "torrserver.password" -> SettingMetadata("TORRSERVER", "Пароль", "Password")
    "playback.playerPackage" -> SettingMetadata("PLAYBACK", "Плеер (пакет приложения)", "Player (application package)")
    "playback.frameRateAuto" -> SettingMetadata("PLAYBACK", "Авточастота экрана (AFR)", "Automatic frame rate (AFR)")
    "autopick.enabled" -> SettingMetadata("PLAYBACK", "Автовыбор", "Automatic selection")
    "autopick.quality" -> SettingMetadata("PLAYBACK", "Качество", "Quality", VideoResolution.entries.asReversed().map { it.name },
        optionText = ::qualityText)
    "autopick.voices" -> SettingMetadata("PLAYBACK", "Переводы", "Voices", VoiceKind.entries.map { it.name }, optionText = ::voiceText)
    "autopick.voiceLanguage" -> SettingMetadata("PLAYBACK", "Язык перевода", "Audio language", VOICE_LANGUAGE_TEXT.keys.toList(),
        optionText = { SettingText.Resource(VOICE_LANGUAGE_TEXT.getValue(it)) })
    "autopick.minSeeders" -> SettingMetadata("PLAYBACK", "Минимум сидов", "Minimum seeders", listOf("1", "3", "5", "10", "20", "50"), 0, 10000)
    "autopick.allowHdr" -> SettingMetadata("PLAYBACK", "Разрешить HDR", "Allow HDR")
    "autopick.subtitles" -> SettingMetadata("PLAYBACK", "Субтитры", "Subtitles", SubtitleDefault.entries.map { it.name },
        optionText = ::subtitleText)
    "ui.language" -> SettingMetadata("INTERFACE", "Язык интерфейса", "Interface language", listOf("ru-RU", "en-US"),
        optionText = ::interfaceLanguageText)
    "ui.reducedMotion" -> SettingMetadata("INTERFACE", "Меньше анимаций", "Reduce motion")
    "ui.screensaverMinutes" -> SettingMetadata("INTERFACE", "Заставка", "Screensaver", app.plasmatv.design.ScreensaverTiming.TIMEOUT_CHOICES.map { it.toString() }, minimum = 0, maximum = 1440,
        optionText = ::screensaverText)
    "reco.useHistory" -> SettingMetadata("INTERFACE", "Учитывать историю просмотров", "Use watch history")
    // "reco.resetAt" is not a field: on the TV it is the confirmed action «Сбросить рекомендации», not a value to type.
    else -> null
}

/** Contains only registry keys, never input values or the cause's message. */
internal class RemotePartialWrite(val applied: List<String>, val unapplied: List<String>) :
    java.io.IOException("Partial settings write")

class SettingDefinition(val name: String, val scope: SettingScope, val secret: Boolean = false, val address: Boolean = false,
                        val type: SettingType = if (address) SettingType.TEXT else SettingType.BOOLEAN,
                        val remote: SettingMetadata? = settingMetadata(name)) {
    val remoteWritable: Boolean get() = remote != null
}

/** Text form of a list setting for [SettingsRepository.setAll]. An empty list is stored ("any voice"); "" removes the value. */
fun encodeList(values: List<String>): String = Json.encodeToString(values)

object SettingKeys {
    val PLASMA_URL = SettingDefinition("sync.plasma.url", SettingScope.SHARED, address = true)
    val PLASMA_NAME = SettingDefinition("sync.plasma.name", SettingScope.SHARED, type = SettingType.JSON)
    // Write-only login action; never persisted by SettingsRepository.
    val PLASMA_PASSWORD = SettingDefinition("sync.plasma.password", SettingScope.DEVICE, secret = true)
    val PLASMA_TOKEN = SettingDefinition("sync.plasma.token", SettingScope.DEVICE, secret = true)
    /** Name under which this TV signs in to a Plasma Sync server; the TV model until edited. */
    val PLASMA_DEVICE_NAME = SettingDefinition("sync.plasma.deviceName", SettingScope.DEVICE, type = SettingType.TEXT)
    /** Address and server name this TV signed in with; [PLASMA_URL] is only a hint for other TVs. */
    val PLASMA_DEVICE_URL = SettingDefinition("sync.plasma.deviceUrl", SettingScope.DEVICE, type = SettingType.TEXT)
    val PLASMA_DEVICE_SERVER_NAME = SettingDefinition("sync.plasma.deviceServerName", SettingScope.DEVICE, type = SettingType.TEXT)
    val ENGINE_MODE = SettingDefinition("torrent.engine", SettingScope.DEVICE, type = SettingType.TEXT)
    val ENGINE_PORT = SettingDefinition("torrent.listenPort", SettingScope.DEVICE, type = SettingType.INT)
    val ENGINE_MAPPING = SettingDefinition("torrent.portMapping", SettingScope.DEVICE)
    val ENGINE_CACHE = SettingDefinition("torrent.memoryCacheMiB", SettingScope.DEVICE, type = SettingType.INT)
    val ENGINE_PROFILE = SettingDefinition("torrent.profile", SettingScope.DEVICE, type = SettingType.TEXT)
    val ENGINE_UPLOAD = SettingDefinition("torrent.upload", SettingScope.DEVICE)

    val REMOTE_ENABLED = SettingDefinition("remote.enabled", SettingScope.DEVICE)
    val TMDB_PROXY_URL = SettingDefinition("tmdb.proxyUrl", SettingScope.SHARED, address = true)
    // Source modes per kind (owner 2026-12-20, задача 202): "auto" / "direct" / "chosen"; the chosen
    // host travels with the mode. Missing values migrate to AUTO, the custom API URL is kept as before.
    val TMDB_API_MODE = SettingDefinition("tmdb.apiMode", SettingScope.SHARED, type = SettingType.TEXT)
    val TMDB_IMAGE_MODE = SettingDefinition("tmdb.imageMode", SettingScope.SHARED, type = SettingType.TEXT)
    val TMDB_API_HOST = SettingDefinition("tmdb.apiHost", SettingScope.SHARED, address = true)
    val TMDB_IMAGE_HOST = SettingDefinition("tmdb.imageHost", SettingScope.SHARED, address = true)
    /** Custom image address; HTTPS only like the API proxy, and it never receives the TMDB key. */
    val TMDB_IMAGE_URL = SettingDefinition("tmdb.imageUrl", SettingScope.SHARED, address = true)
    val TMDB_KEY = SettingDefinition("tmdb.credential", SettingScope.DEVICE, secret = true)
    val CATALOG_ADAPTER = SettingDefinition("catalog.adapter", SettingScope.DEVICE)
    val LAST_SEARCH_ADAPTER = SettingDefinition("search.lastAdapter", SettingScope.DEVICE)
    val JACRED = SearchEndpointKeys("jacred")
    val JACKETT = SearchEndpointKeys("jackett")
    val SEARCH_SERVERS = SettingDefinition("search.servers", SettingScope.SHARED, type = SettingType.JSON)
    // Server addresses are shared (owner 2026-11-23): local or public hosts. Their keys and passwords are not.
    val TORRSERVER_URL = SettingDefinition("torrserver.url", SettingScope.SHARED, address = true)
    val TORRSERVER_USER = SettingDefinition("torrserver.user", SettingScope.DEVICE, type = SettingType.TEXT)
    val TORRSERVER_PASSWORD = SettingDefinition("torrserver.password", SettingScope.DEVICE, secret = true)
    val NEXT_EPISODE_AUTO_PLAY = SettingDefinition("playback.nextEpisodeAutoPlay", SettingScope.SHARED)
    val POSTER_WATCH_STATUS = SettingDefinition("ui.posterWatchStatus", SettingScope.SHARED)
    val FRAME_RATE_AUTO = SettingDefinition("playback.frameRateAuto", SettingScope.DEVICE)
    val BUFFER_CUSTOM = SettingDefinition("playback.buffer.custom", SettingScope.DEVICE)
    val BUFFER_MIN = SettingDefinition("playback.buffer.minSec", SettingScope.DEVICE, type = SettingType.INT)
    val BUFFER_MAX = SettingDefinition("playback.buffer.maxSec", SettingScope.DEVICE, type = SettingType.INT)
    val BUFFER_START = SettingDefinition("playback.buffer.startSec", SettingScope.DEVICE, type = SettingType.INT)
    val BUFFER_REBUFFER = SettingDefinition("playback.buffer.rebufferSec", SettingScope.DEVICE, type = SettingType.INT)
    val BUFFER_BACK = SettingDefinition("playback.buffer.backSec", SettingScope.DEVICE, type = SettingType.INT)
    val BUFFER_TARGET = SettingDefinition("playback.buffer.targetMiB", SettingScope.DEVICE, type = SettingType.INT)
    val PLAYER_PACKAGE = SettingDefinition("playback.playerPackage", SettingScope.DEVICE, type = SettingType.TEXT)

    val RECENT_SEARCHES = SettingDefinition("ui.recentSearches", SettingScope.DEVICE)
    val REDUCED_MOTION = SettingDefinition("ui.reducedMotion", SettingScope.SHARED)
    /** «Интерфейс → Заставка», minutes; "0" is «Выкл», no value is the default. DEVICE: a bedroom TV and a living-room TV differ. */
    val SCREENSAVER_MINUTES = SettingDefinition("ui.screensaverMinutes", SettingScope.DEVICE, type = SettingType.INT)

    // «Смотреть» auto-pick (18-design-system.md 8.10): preferences are shared like the rest of the taste settings.
    val AUTOPICK_ENABLED = SettingDefinition("autopick.enabled", SettingScope.SHARED)
    val AUTOPICK_QUALITY = SettingDefinition("autopick.quality", SettingScope.SHARED, type = SettingType.LIST)
    val AUTOPICK_VOICES = SettingDefinition("autopick.voices", SettingScope.SHARED, type = SettingType.LIST)
    val AUTOPICK_LANGUAGE = SettingDefinition("autopick.voiceLanguage", SettingScope.SHARED, type = SettingType.TEXT)
    val AUTOPICK_MIN_SEEDERS = SettingDefinition("autopick.minSeeders", SettingScope.SHARED, type = SettingType.INT)
    val AUTOPICK_HDR = SettingDefinition("autopick.allowHdr", SettingScope.SHARED)
    val SUBTITLE_DEFAULT = SettingDefinition("autopick.subtitles", SettingScope.SHARED, type = SettingType.TEXT)
    val LANGUAGE = SettingDefinition("ui.language", SettingScope.SHARED, type = SettingType.TEXT)
    val AUTOPICK = listOf(AUTOPICK_ENABLED, AUTOPICK_QUALITY, AUTOPICK_VOICES, AUTOPICK_LANGUAGE, AUTOPICK_MIN_SEEDERS, AUTOPICK_HDR, SUBTITLE_DEFAULT)

    // Recommendations (docs/29-recommendations.md). The reset time is epoch milliseconds as text: a JSON int would be 32-bit here.
    val RECO_USE_HISTORY = SettingDefinition("reco.useHistory", SettingScope.SHARED)
    val RECO_RESET_AT = SettingDefinition("reco.resetAt", SettingScope.SHARED, type = SettingType.TEXT)
    val RECO = listOf(RECO_USE_HISTORY, RECO_RESET_AT)

    val ADDRESSES = listOf(TORRSERVER_URL)
    val ALL = listOf(PLASMA_URL, PLASMA_NAME, PLASMA_PASSWORD, PLASMA_TOKEN, PLASMA_DEVICE_NAME, PLASMA_DEVICE_URL, PLASMA_DEVICE_SERVER_NAME, ENGINE_MODE, ENGINE_PORT, ENGINE_MAPPING, ENGINE_CACHE, ENGINE_PROFILE, ENGINE_UPLOAD, RECENT_SEARCHES, REDUCED_MOTION, SCREENSAVER_MINUTES, TMDB_KEY, TMDB_PROXY_URL, TMDB_API_MODE, TMDB_IMAGE_MODE, TMDB_API_HOST, TMDB_IMAGE_HOST, TMDB_IMAGE_URL, CATALOG_ADAPTER, LAST_SEARCH_ADAPTER,
        SEARCH_SERVERS, JACRED.url, JACRED.apiKey, JACKETT.url, JACKETT.apiKey, TORRSERVER_URL, TORRSERVER_USER, TORRSERVER_PASSWORD,
        PLAYER_PACKAGE, NEXT_EPISODE_AUTO_PLAY, POSTER_WATCH_STATUS, FRAME_RATE_AUTO, BUFFER_CUSTOM, BUFFER_MIN, BUFFER_MAX, BUFFER_START,
        BUFFER_REBUFFER, BUFFER_BACK, BUFFER_TARGET, REMOTE_ENABLED) + AUTOPICK + RECO + LANGUAGE
}

class SearchEndpointKeys(val id: String) {
    val url = SettingDefinition("search.$id.url", SettingScope.SHARED, address = true)
    val apiKey = SettingDefinition("search.$id.apiKey", SettingScope.DEVICE, secret = true)
}

data class SearchEndpointSettings(val url: String, val apiKey: String, val label: String? = null) {
    override fun toString(): String = "SearchEndpointSettings(<redacted>)"
}

enum class SubtitleDefault { OFF, IF_AUDIO_DIFFERS, ALWAYS }

data class AppSettings(
    val tmdbKey: String,
    val catalogAdapter: String,
    val searchEndpoints: Map<String, SearchEndpointSettings>,
    val lastSearchAdapter: String,
    val torrServerUrl: String,
    val torrServerUser: String,
    val torrServerPassword: String,
    val reducedMotion: Boolean = false,
    /** Screensaver timeout in minutes; 0 is off. */
    val screensaverMinutes: Int = app.plasmatv.design.ScreensaverTiming.DEFAULT_TIMEOUT_MINUTES,
    val recentSearches: List<String> = emptyList(),
    val autoPick: AutoPickPreferences = AutoPickPreferences(),
    /** «Учитывать историю просмотров»: off hides the «Рекомендуем вам» row and the «Для вас» sort. */
    val recoUseHistory: Boolean = true,
    /** «Сбросить рекомендации»: only events after this time (epoch ms) shape the taste; 0 = never reset. */
    val recoResetAtMs: Long = 0,
    val language: String = "ru-RU",
    val subtitleDefault: SubtitleDefault? = null,
    val profileId: ProfileId? = null,
    val playerPackage: String? = null,
    val frameRateAuto: Boolean = true,
    val nextEpisodeAutoPlay: Boolean = true,
    val posterWatchStatus: Boolean = true,
    val searchServers: SearchServerSettings = SearchServerSettings(),
    val tmdbProxyUrl: String = "",
    /** Source modes per kind (owner 2026-12-20): AUTO keeps the previous order, DIRECT and CHOSEN do not fail over. */
    val tmdbApiMode: TmdbSourceMode = TmdbSourceMode.AUTO,
    val tmdbImageMode: TmdbSourceMode = TmdbSourceMode.AUTO,
    /** The chosen host per kind; used only while the matching mode is CHOSEN. */
    val tmdbApiHost: String = "",
    val tmdbImageHost: String = "",
    /** Custom HTTPS image address; first in AUTO, never receives the TMDB key. */
    val tmdbImageUrl: String = "",
    val serviceManifest: app.plasmatv.tv.data.services.ServiceManifest? = null,
    val plasmaSyncUrl: String = "",
    val plasmaSyncName: String? = null,
    val plasmaSyncDeviceName: String? = null,
    val plasmaSyncDeviceUrl: String = "",
    val plasmaSyncDeviceServerName: String? = null,
    val torrServerPasswordNeedsReentry: Boolean = false,
    val searchKeysNeedReentry: Set<SearchServerId> = emptySet(),
    val engineMode: String = "embedded",
    val enginePort: Int = 0,
    val enginePortMapping: Boolean = true,
    val engine: EngineSettings = EngineSettings(),
    val buffer: PlayerBuffer = PlayerBuffer(),
) {
    override fun toString(): String =
        "AppSettings(catalog=$catalogAdapter, search=${searchEndpoints.keys}, secrets=<redacted>)"

    companion object {
        const val DEFAULT_SEARCH_URL = "https://jac-red.ru/"
    }
}

/** JSON stored in the shared set for a setting edited as text; null removes it (back to the default). */
internal fun sharedValue(def: SettingDefinition, value: String): JsonElement? = when {
    value.isEmpty() -> null
    def.address -> JsonPrimitive(sharedAddress(value))
    def.type == SettingType.TEXT -> JsonPrimitive(value)
    def.type == SettingType.INT -> JsonPrimitive(value.toInt())
    def.type == SettingType.LIST -> JsonArray(Json.decodeFromString<List<String>>(value).map(::JsonPrimitive))
    def == SettingKeys.SEARCH_SERVERS -> sharedSearchServers(Json.parseToJsonElement(value)).toSharedValue()
    else -> JsonPrimitive(value.toBoolean())
}

/** Interface language of the profile (`ru-RU` / `en-US`); Russian when unset or unknown. */
internal fun interfaceLanguage(values: Map<String, JsonElement?>): String =
    (values[SettingKeys.LANGUAGE.name] as? JsonPrimitive)?.contentOrNull?.takeIf { it in setOf("ru-RU", "en-US") } ?: "ru-RU"

/**
 * Auto-pick preferences from the shared set. A missing or damaged value (e.g. written by a newer
 * build) falls back to its default instead of failing all settings. Until the user picks a translation
 * language, it follows the interface language; the default is derived, never stored.
 */
internal fun autoPickPreferences(values: Map<String, JsonElement?>): AutoPickPreferences {
    val defaults = AutoPickPreferences()
    fun primitive(def: SettingDefinition) = values[def.name] as? JsonPrimitive
    fun list(def: SettingDefinition) = (values[def.name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    val qualities = when (val stored = values[SettingKeys.AUTOPICK_QUALITY.name]) {
        is JsonArray -> if (stored.isEmpty()) emptySet() else {
            val names = list(SettingKeys.AUTOPICK_QUALITY).orEmpty()
            VideoResolution.entries.asReversed().filter { it.name in names }.toSet()
                .ifEmpty { defaults.qualities }
        }
        is JsonPrimitive -> if (stored.contentOrNull == "ANY") emptySet() else {
            VideoResolution.entries.filter { it.name == stored.contentOrNull }.toSet()
                .ifEmpty { defaults.qualities }
        }
        else -> defaults.qualities
    }
    return AutoPickPreferences(
        enabled = primitive(SettingKeys.AUTOPICK_ENABLED)?.booleanOrNull ?: defaults.enabled,
        qualities = qualities,
        voices = list(SettingKeys.AUTOPICK_VOICES)?.mapNotNullTo(LinkedHashSet()) { name -> VoiceKind.entries.firstOrNull { it.name == name } }
            ?: defaults.voices,
        voiceLanguage = primitive(SettingKeys.AUTOPICK_LANGUAGE)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: interfaceLanguage(values).substringBefore('-'),
        minSeeders = primitive(SettingKeys.AUTOPICK_MIN_SEEDERS)?.intOrNull?.coerceAtLeast(0) ?: defaults.minSeeders,
        allowHdr = primitive(SettingKeys.AUTOPICK_HDR)?.booleanOrNull ?: defaults.allowHdr,
    )
}

internal fun qualityNames(qualities: Set<VideoResolution>): List<String> =
    qualities.sortedByDescending { it.lines }.map { it.name }

internal fun toggleQuality(qualities: Set<VideoResolution>, quality: VideoResolution?): Set<VideoResolution> = when {
    quality == null -> emptySet()
    quality in qualities -> qualities - quality
    else -> qualities + quality
}

/** Empty means direct connection; credentials/query/fragment never survive saving. */
internal fun cleanTmdbProxy(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty()) return ""
    if (!Regex("https://[^/\\s?#]+.*", RegexOption.IGNORE_CASE).matches(value) ||
        value.any { it.isWhitespace() } || '\\' in value) return null
    return value.toHttpUrlOrNull()?.takeUnless { it.host in app.plasmatv.tv.data.services.manifestDeliveryHosts }
        ?.let { sharedAddress(value) }
}

/** The stored words of [TmdbSourceMode]; missing values migrate to AUTO. */
internal val TMDB_MODE_VALUES = setOf("auto", "direct", "chosen")

/** What leaves the device for a server address: no user info, query or fragment. */
internal fun sharedAddress(raw: String): String {
    val url = raw.trim().toHttpUrlOrNull() ?: return raw.trim()
    return url.newBuilder().username("").password("").query(null).fragment(null).build().toString()
}

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
)

/** Device-local settings in DataStore; secret values are stored as Keystore ciphertext. */
class SettingsRepository(
    context: Context,
    private val secrets: SecretStore,
    private val ioDispatcher: CoroutineDispatcher,
    private val profile: CurrentProfile = CurrentProfile(),
    private val database: app.plasmatv.tv.data.history.HistoryDatabase = app.plasmatv.tv.data.history.HistoryDatabase.open(context),
    /** The built-in JacRed list: the verified manifest when present, the APK fallback otherwise. */
    private val serviceManifests: Flow<app.plasmatv.tv.data.services.ServiceManifest?> = flowOf(null),
    private val builtinSearchServers: () -> List<app.plasmatv.core.model.source.SearchServer> = { BuiltinSearchServers.all },
) {
    private val store = context.applicationContext.settingsStore
    val remoteEnabled: Flow<Boolean> = store.data.map { it[stringPreferencesKey(SettingKeys.REMOTE_ENABLED.name)] == "true" }.distinctUntilChanged()
    private val shared = SharedData(database)
    private val searchStorage = SearchServerStorage(store, shared, database, secrets, builtinSearchServers)
    internal val searchDeviceState = searchStorage.deviceState.distinctUntilChanged().flowOn(ioDispatcher)

    internal suspend fun searchServerApiKeys(ids: Collection<SearchServerId>): Map<SearchServerId, String> = withContext(ioDispatcher) {
        searchServerKeysFor(current().searchServers.servers.filter { it.id in ids })
    }

    internal suspend fun searchServerKeysFor(servers: Collection<app.plasmatv.core.model.source.SearchServer>): Map<SearchServerId, String> = withContext(ioDispatcher) {
        val prefs = store.data.first()
        servers.associate { it.id to searchStorage.secret(prefs, it) }
    }

    internal suspend fun updateSearchDeviceState(update: (SearchRuntimeState) -> SearchRuntimeState) =
        withContext(ioDispatcher) { searchStorage.updateDeviceState(update) }

    internal suspend fun updateSearchServers(
        update: (SearchServerSettings) -> SearchServerSettings,
        secretChange: Pair<SearchServerId, String?>? = null,
    ) = withContext(ioDispatcher) { searchStorage.updateSettings(update, secretChange) }

    /** Validated remote writes capture the profile before suspending; never redirect to a new profile. */
    internal suspend fun setRemote(values: Map<SettingDefinition, String>, id: ProfileId?) = withContext(ioDispatcher) {
        require(SettingKeys.PLASMA_PASSWORD !in values && SettingKeys.PLASMA_TOKEN !in values)
        val values = values.mapValues { (def, value) ->
            if (def == SettingKeys.PLASMA_URL) requireNotNull(cleanPlasmaSyncAddress(value)) else value
        }
        val passwordAddress = values[SettingKeys.TORRSERVER_URL] ?: current().torrServerUrl
        require(values.keys.all { it.remoteWritable })
        val sharedValues = values.filterKeys { it.scope == SettingScope.SHARED }.map { (def, value) ->
            Address(if (def.name in SharedSchema.profileSettings) profileSection(checkNotNull(id).value, "settings") else "settings", def.name) to sharedValue(def, value)
        }.toMap()
        // Prepare all encryption and parsing before either store is touched.
        val local = values.filterKeys { it.scope == SettingScope.DEVICE }.mapValues { (def, value) ->
            if (value.isEmpty()) null else if (def.secret) secrets.encrypt(value) else value
        }
        withContext(kotlinx.coroutines.NonCancellable) {
        database.withTransaction {
            shared.core.changeAll(sharedValues.filterValues { it != null })
            shared.core.changeAll(sharedValues.filterValues { it == null }, delete = true)
        }
        try {
            store.edit { prefs ->
                // Remote addresses carry no credentials; discard any older full local copy.
                values.keys.filter { it.address }.forEach { prefs.remove(stringPreferencesKey(it.name)) }
                local.forEach { (def, value) ->
                    val key = stringPreferencesKey(def.name)
                    if (def == SettingKeys.TORRSERVER_PASSWORD) OriginSecrets.write(prefs, key, value, passwordAddress)
                    else if (value == null) prefs.remove(key) else prefs[key] = value
                }
                OriginSecrets.invalidate(prefs, stringPreferencesKey(SettingKeys.TORRSERVER_PASSWORD.name), passwordAddress)
            }
        } catch (_: java.io.IOException) {
            throw RemotePartialWrite(sharedValues.keys.map { it.entity }, (local.keys + values.keys.filter { it.address }).map { it.name }.distinct())
        }
        }
        Unit
    }

    private val sharedSettings = flow<List<Event>> {
        emitAll(shared.observe())
    }

    val settings: Flow<AppSettings> = settingsFor(profile.id)
    internal fun settingsFor(id: ProfileId): Flow<AppSettings> = settingsFor(flowOf(id))

    private fun settingsFor(profileIds: Flow<ProfileId?>): Flow<AppSettings> =
        combine(store.data, sharedSettings, profileIds, serviceManifests) { prefs, records, id, manifest ->
        val common = records.filter { it.address.section == "settings" && it.profileSection() == null && it.action == "put" }
        fun plain(def: SettingDefinition) = prefs[stringPreferencesKey(def.name)].orEmpty()
        val sharedValues = sharedSettingsValues(records, id)
        val searchServers = searchStorage.settings(common, manifest?.jacredServers())
        /** The full local address (with its credentials) is used while it matches the shared, stripped one. */
        fun address(def: SettingDefinition): String {
            val local = plain(def)
            val remote = (sharedValues[def.name] as? JsonPrimitive)?.contentOrNull ?: return local
            return if (local.isNotEmpty() && sharedAddress(local) == remote) local else remote
        }
        val passwordKey = stringPreferencesKey(SettingKeys.TORRSERVER_PASSWORD.name)
        val passwordUrl = address(SettingKeys.TORRSERVER_URL)
        val passwordNeedsReentry = OriginSecrets.needsReentry(prefs, passwordKey, passwordUrl)
        val invalidSearch = searchServers.servers.filter { searchStorage.needsReentry(prefs, it) }
        if (passwordNeedsReentry || invalidSearch.isNotEmpty()) {
            // Room and DataStore flows can briefly pair old addresses with new ciphertext.
            val committed = shared.core.nonProgressRecords()
            val committedUrl = committed.firstOrNull { it.address == Address("settings", SettingKeys.TORRSERVER_URL.name) && it.action == "put" }
                ?.value?.jsonPrimitive?.contentOrNull ?: plain(SettingKeys.TORRSERVER_URL)
            val committedServers = searchStorage.settings(committed).servers
            store.edit { latest ->
                if (secretOrigin(committedUrl) == secretOrigin(passwordUrl) && latest[passwordKey] == prefs[passwordKey])
                    OriginSecrets.invalidate(latest, passwordKey, passwordUrl)
                invalidSearch.filter { stale -> committedServers.any { it.id == stale.id && secretOrigin(it.baseUrl) == secretOrigin(stale.baseUrl) } }
                    .forEach { searchStorage.invalidate(latest, prefs, it) }
            }
        }
        readProfileSettings(
            prefs = prefs,
            records = records,
            id = id,
            recentSearches = decodeRecentSearches(id?.let { prefs[recentKey(it)] }.orEmpty()),
            decrypt = secrets::decrypt,
            searchServers = searchServers,
            legacySearchEndpoints = searchStorage.legacyEndpoints(searchServers, prefs),
            passwordNeedsReentry = passwordNeedsReentry,
            invalidSearchIds = invalidSearch.mapTo(mutableSetOf()) { it.id },
        ).copy(serviceManifest = manifest)
    }.distinctUntilChanged().flowOn(ioDispatcher)

    /** Read and write in one transaction: quick presses of the remote never act on a stale value. */
    internal suspend fun updatePlayerBuffer(update: (PlayerBuffer) -> PlayerBuffer) = withContext(ioDispatcher) {
        store.edit { prefs ->
            val current = PlayerBuffer.read { prefs[stringPreferencesKey(it.name)].orEmpty() }
            update(current).sanitized().stored().forEach { (def, value) -> prefs[stringPreferencesKey(def.name)] = value }
        }
        Unit
    }

    internal suspend fun updateRecentSearches(update: (List<String>) -> List<String>) = withContext(ioDispatcher) {
        val key = recentKey(profile.requireId())
        store.edit { prefs ->
            val next = update(decodeRecentSearches(prefs[key].orEmpty()))
            if (next.isEmpty()) prefs.remove(key) else prefs[key] = encodeList(next)
        }
        Unit
    }

    private fun decodeRecentSearches(raw: String): List<String> =
        if (raw.isEmpty()) emptyList() else try {
            Json.decodeFromString<List<String>>(raw)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }

    internal suspend fun language(id: ProfileId): String =
        shared.core.nonProgressRecords().filter {
            it.profileSection() == (id.value to "settings") && it.address.entity == SettingKeys.LANGUAGE.name
        }.maxByOrNull { it.changed }?.takeIf { it.action == "put" }?.value?.jsonPrimitive?.contentOrNull
            ?.takeIf { it in setOf("ru-RU", "en-US") } ?: "ru-RU"

    internal suspend fun setLanguage(id: ProfileId, language: String) {
        shared.set(profileSection(id.value, "settings"), SettingKeys.LANGUAGE.name, JsonPrimitive(language))
    }

    private fun recentKey(id: ProfileId) = stringPreferencesKey("profile/${id.value}/${SettingKeys.RECENT_SEARCHES.name}")

    internal suspend fun removeLocalProfile(id: ProfileId) {
        store.edit { it.remove(recentKey(id)) }
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun set(def: SettingDefinition, value: String) = setAll(mapOf(def to value))

    /** After a sign-in: the DEVICE address this TV works with, then the SHARED hint for a TV without one. */
    suspend fun setPlasmaSyncRoute(address: String, serverName: String?): Unit = withContext(ioDispatcher) {
        val url = requireNotNull(cleanPlasmaSyncAddress(address))
        val name = cleanPlasmaSyncName(serverName)
        store.edit { prefs ->
            prefs[stringPreferencesKey(SettingKeys.PLASMA_DEVICE_URL.name)] = url
            val nameKey = stringPreferencesKey(SettingKeys.PLASMA_DEVICE_SERVER_NAME.name)
            if (name == null) prefs.remove(nameKey) else prefs[nameKey] = name
        }
        setPlasmaSyncServer(url, name)
    }

    /** Saves an mDNS selection in SHARED settings. Manual addresses use the default display name. */
    suspend fun setPlasmaSyncServer(address: String, discoveredName: String?): Unit = withContext(ioDispatcher) {
        val url = requireNotNull(cleanPlasmaSyncAddress(address))
        val urlKey = Address("settings", SettingKeys.PLASMA_URL.name)
        val nameKey = Address("settings", SettingKeys.PLASMA_NAME.name)
        val name = cleanPlasmaSyncName(discoveredName)?.takeIf { url.isNotEmpty() }
        database.withTransaction {
            when {
                url.isEmpty() -> shared.core.changeAll(mapOf(urlKey to null, nameKey to null), delete = true)
                name == null -> {
                    shared.core.change(urlKey, JsonPrimitive(url))
                    shared.core.change(nameKey, null, delete = true)
                }
                else -> shared.core.changeAll(mapOf(
                    urlKey to JsonPrimitive(url),
                    nameKey to JsonObject(mapOf("url" to JsonPrimitive(url), "name" to JsonPrimitive(name))),
                ))
            }
        }
    }

    /** Main-safe, atomic update: encryption failure leaves the previous settings unchanged. */
    suspend fun setAll(values: Map<SettingDefinition, String>) = withContext(ioDispatcher) {
        require(SettingKeys.PLASMA_PASSWORD !in values && SettingKeys.PLASMA_TOKEN !in values && SettingKeys.PLASMA_NAME !in values)
        val values = values.mapValues { (def, value) ->
            if (def == SettingKeys.PLASMA_URL) requireNotNull(cleanPlasmaSyncAddress(value)) else value
        }
        val passwordAddress = values[SettingKeys.TORRSERVER_URL] ?: current().torrServerUrl
        val normalized = values.mapValues { (def, value) ->
            when (def) {
                SettingKeys.TMDB_PROXY_URL -> requireNotNull(cleanTmdbProxy(value)) { "Invalid TMDB proxy address" }
                SettingKeys.TMDB_IMAGE_URL -> requireNotNull(cleanTmdbProxy(value)) { "Invalid TMDB image address" }
                SettingKeys.TMDB_API_HOST -> requireNotNull(cleanTmdbProxy(value)) { "Invalid TMDB source host" }
                SettingKeys.TMDB_IMAGE_HOST -> requireNotNull(cleanTmdbProxy(value)) { "Invalid TMDB image source host" }
                SettingKeys.TMDB_API_MODE, SettingKeys.TMDB_IMAGE_MODE ->
                    value.lowercase().also { require(it in TMDB_MODE_VALUES) { "Invalid TMDB source mode" } }
                else -> value
            }
        }
        require(values.keys.all { it in SettingKeys.ALL })
        val search = normalized.filterKeys(searchStorage::handles)
        if (search.isNotEmpty()) searchStorage.updateLegacyEditors(search)
        val other = normalized - search.keys
        if (other.isEmpty()) return@withContext
        val id = profile.id.value
        val common = other.filterKeys { it.scope == SettingScope.SHARED }
        val updates = common.map { (def, value) ->
            val section = if (def.name in SharedSchema.profileSettings)
                profileSection(checkNotNull(id).value, "settings") else "settings"
            Address(section, def.name) to sharedValue(def, value)
        }
        shared.core.changeAll(updates.filter { it.second != null }.toMap())
        shared.core.changeAll(updates.filter { it.second == null }.toMap(), delete = true)
        // Addresses are also kept locally: the shared copy carries no user info or query parameters.
        val stored = other.filterKeys { it.scope == SettingScope.DEVICE || it.address && it != SettingKeys.PLASMA_URL }.mapValues { (def, value) ->
            when { value.isEmpty() -> null; def.secret -> secrets.encrypt(value); else -> value }
        }
        store.edit { prefs ->
            stored.forEach { (def, value) ->
                val key = if (def == SettingKeys.RECENT_SEARCHES) recentKey(checkNotNull(id)) else stringPreferencesKey(def.name)
                if (def == SettingKeys.TORRSERVER_PASSWORD) OriginSecrets.write(prefs, key, value, passwordAddress)
                else if (value == null) prefs.remove(key) else prefs[key] = value
            }
            OriginSecrets.invalidate(prefs, stringPreferencesKey(SettingKeys.TORRSERVER_PASSWORD.name), passwordAddress)
        }
    }
}

/** Relevant TMDB inputs; do not log this key (it includes the credential). */
internal fun tmdbConfigurationKey(settings: AppSettings, credential: String) =
    listOf(credential, settings.language, settings.tmdbProxyUrl, settings.tmdbApiMode, settings.tmdbApiHost,
        settings.tmdbImageMode, settings.tmdbImageHost, settings.tmdbImageUrl, settings.serviceManifest)

/** Old installs have no mode. A present but invalid mode cannot enable failover. */
internal fun tmdbMode(value: JsonElement?): TmdbSourceMode = when {
    value == null -> TmdbSourceMode.AUTO
    else -> when ((value as? JsonPrimitive)?.contentOrNull?.lowercase()) {
        "auto" -> TmdbSourceMode.AUTO
        "direct" -> TmdbSourceMode.DIRECT
        else -> TmdbSourceMode.CHOSEN
    }
}

/** The provider config of the current settings: modes, chosen hosts and the custom image URL travel together. */
internal fun tmdbConfigFrom(s: AppSettings, credential: String): TmdbConfig =
    TmdbConfig(credential, language = s.language, proxyUrl = s.tmdbProxyUrl,
        apiHosts = s.serviceManifest?.tmdbApi?.mapNotNull { it.url.toHttpUrlOrNull() }.orEmpty(),
        imageHosts = s.serviceManifest?.tmdbImage?.mapNotNull { it.url.toHttpUrlOrNull() }.orEmpty(),
        apiMode = s.tmdbApiMode, imageMode = s.tmdbImageMode, imageUrl = s.tmdbImageUrl,
        chosenApiHost = s.tmdbApiHost, chosenImageHost = s.tmdbImageHost)

/** AUTO retains the 1.1.0 persisted cache keys. Strict API results are scoped to the pinned route. */
internal fun AppSettings.tmdbApiCacheSuffix(): String =
    when (tmdbApiMode) {
        TmdbSourceMode.AUTO -> ""
        else -> "/${tmdbApiMode.name}/${tmdbConfigFrom(this, "").apiCandidates.singleOrNull()?.toString().orEmpty()}"
    }

internal fun sharedSettingsValues(records: List<Event>, id: ProfileId?): Map<String, JsonElement?> {
    val common = records.filter { it.address.section == "settings" && it.profileSection() == null && it.action == "put" }
    val personal = records.filter { id != null && it.profileSection() == (id.value to "settings") }
        .groupBy { it.address.entity }.values.mapNotNull { it.maxByOrNull { event -> event.changed } }
        .filter { it.action == "put" }
    return (common + personal).associate { it.address.entity to it.value }
}

internal fun readProfileSettings(
    prefs: Preferences,
    records: List<Event>,
    id: ProfileId?,
    recentSearches: List<String> = emptyList(),
    decrypt: (String) -> String? = { null },
    searchServers: SearchServerSettings = SearchServerSettings(),
    legacySearchEndpoints: Map<String, SearchEndpointSettings> = emptyMap(),
    passwordNeedsReentry: Boolean = false,
    invalidSearchIds: Set<SearchServerId> = emptySet(),
): AppSettings {
    val common = records.filter { it.address.section == "settings" && it.profileSection() == null && it.action == "put" }
    val sharedValues = sharedSettingsValues(records, id)
    fun plain(def: SettingDefinition) = prefs[stringPreferencesKey(def.name)].orEmpty()
    fun secret(def: SettingDefinition) = prefs[stringPreferencesKey(def.name)]?.let(decrypt).orEmpty()
    fun address(def: SettingDefinition): String {
        val local = plain(def)
        val remote = (sharedValues[def.name] as? JsonPrimitive)?.contentOrNull ?: return local
        return if (local.isNotEmpty() && sharedAddress(local) == remote) local else remote
    }
    val plasmaUrl = cleanPlasmaSyncAddress(
        (sharedValues[SettingKeys.PLASMA_URL.name] as? JsonPrimitive)?.contentOrNull.orEmpty(),
        resolveHttp = false,
    ).orEmpty()
    val passwordKey = stringPreferencesKey(SettingKeys.TORRSERVER_PASSWORD.name)
    val passwordUrl = address(SettingKeys.TORRSERVER_URL)
    return AppSettings(
        // A damaged UI list must not take down every setting (and with them the catalog/stream config).
        recentSearches = recentSearches,
        profileId = id,
        language = interfaceLanguage(sharedValues),
        reducedMotion = common.firstOrNull { it.address.entity == SettingKeys.REDUCED_MOTION.name }?.value?.jsonPrimitive?.booleanOrNull ?: false,
        screensaverMinutes = plain(SettingKeys.SCREENSAVER_MINUTES).toIntOrNull()?.coerceAtLeast(0)
            ?: app.plasmatv.design.ScreensaverTiming.DEFAULT_TIMEOUT_MINUTES,
        engineMode = plain(SettingKeys.ENGINE_MODE).takeIf { it == "external" } ?: "embedded",
        enginePort = plain(SettingKeys.ENGINE_PORT).toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
        enginePortMapping = plain(SettingKeys.ENGINE_MAPPING).toBooleanStrictOrNull() ?: true,
        engine = EngineSettings.read(::plain),
        buffer = PlayerBuffer.read(::plain),
        tmdbKey = secret(SettingKeys.TMDB_KEY),
        plasmaSyncUrl = plasmaUrl,
        plasmaSyncName = plasmaSyncName(sharedValues[SettingKeys.PLASMA_NAME.name], plasmaUrl),
        plasmaSyncDeviceName = plain(SettingKeys.PLASMA_DEVICE_NAME).takeIf { it.isNotBlank() },
        plasmaSyncDeviceUrl = cleanPlasmaSyncAddress(plain(SettingKeys.PLASMA_DEVICE_URL), resolveHttp = false).orEmpty(),
        plasmaSyncDeviceServerName = cleanPlasmaSyncName(plain(SettingKeys.PLASMA_DEVICE_SERVER_NAME)),
        tmdbProxyUrl = cleanTmdbProxy(address(SettingKeys.TMDB_PROXY_URL)).orEmpty(),
        tmdbApiMode = tmdbMode(sharedValues[SettingKeys.TMDB_API_MODE.name]),
        tmdbImageMode = tmdbMode(sharedValues[SettingKeys.TMDB_IMAGE_MODE.name]),
        tmdbApiHost = cleanTmdbProxy(address(SettingKeys.TMDB_API_HOST)).orEmpty(),
        tmdbImageHost = cleanTmdbProxy(address(SettingKeys.TMDB_IMAGE_HOST)).orEmpty(),
        tmdbImageUrl = cleanTmdbProxy(address(SettingKeys.TMDB_IMAGE_URL)).orEmpty(),
        catalogAdapter = plain(SettingKeys.CATALOG_ADAPTER),
        searchEndpoints = legacySearchEndpoints,
        searchServers = searchServers,
        lastSearchAdapter = plain(SettingKeys.LAST_SEARCH_ADAPTER),
        torrServerUrl = address(SettingKeys.TORRSERVER_URL),
        torrServerUser = plain(SettingKeys.TORRSERVER_USER),
        torrServerPassword = OriginSecrets.read(prefs, passwordKey, passwordUrl, decrypt),
        torrServerPasswordNeedsReentry = passwordNeedsReentry,
        searchKeysNeedReentry = invalidSearchIds,
        nextEpisodeAutoPlay = (sharedValues[SettingKeys.NEXT_EPISODE_AUTO_PLAY.name] as? JsonPrimitive)?.booleanOrNull ?: true,
        posterWatchStatus = (sharedValues[SettingKeys.POSTER_WATCH_STATUS.name] as? JsonPrimitive)?.booleanOrNull ?: true,
        frameRateAuto = plain(SettingKeys.FRAME_RATE_AUTO).toBooleanStrictOrNull() ?: true,
        playerPackage = plain(SettingKeys.PLAYER_PACKAGE).takeIf { it.isNotBlank() },
        autoPick = autoPickPreferences(sharedValues),
        subtitleDefault = (sharedValues[SettingKeys.SUBTITLE_DEFAULT.name] as? JsonPrimitive)?.contentOrNull
            ?.let { name -> SubtitleDefault.entries.firstOrNull { it.name == name } },
        recoUseHistory = (sharedValues[SettingKeys.RECO_USE_HISTORY.name] as? JsonPrimitive)?.booleanOrNull ?: true,
        recoResetAtMs = (sharedValues[SettingKeys.RECO_RESET_AT.name] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
    )
}
