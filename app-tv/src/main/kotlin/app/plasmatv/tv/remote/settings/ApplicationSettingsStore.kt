package app.plasmatv.tv.remote.settings

import android.content.res.Configuration
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncAuthState
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncRateLimitFailure
import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.ProviderStatus
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.data.*
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.model.source.*
import app.plasmatv.remote.protocol.*
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.*

/** Phone status of the Plasma Sync route: the sign-in state first, then the last exchange. */
internal fun plasmaConnectionReason(auth: PlasmaSyncAuthState, route: ProviderStatus?): ConnectionReason = when (auth) {
    PlasmaSyncAuthState.AUTHORIZED -> when {
        route == null || route.phase == ProviderPhase.DISABLED -> ConnectionReason.notConfigured
        route.error == SyncError.AUTHORIZATION -> ConnectionReason.invalidCredentials
        route.error != null -> ConnectionReason.unreachable
        else -> ConnectionReason.ok
    }
    PlasmaSyncAuthState.REAUTH_REQUIRED -> ConnectionReason.invalidCredentials
    else -> ConnectionReason.notConfigured
}

internal class ApplicationSettingsStore(private val app: AppContainer) : RemoteSettingsStore {
    /** The phone chooses its language itself, so every option is sent in both, whatever the TV shows. */
    private val strings by lazy {
        val context = app.applicationContext
        listOf("ru-RU", "en-US").map { tag ->
            context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
        }
    }
    override fun optionLabel(text: SettingText): LocalizedText = when (text) {
        is SettingText.Literal -> LocalizedText(text.text, text.text)
        is SettingText.Resource -> strings.map { resources ->
            text.number?.let { resources.getString(text.id, it) } ?: resources.getString(text.id)
        }.let { (ru, en) -> LocalizedText(ru, en) }
    }
    override val plasmaState = kotlinx.coroutines.flow.MutableStateFlow(ConnectionReason.notConfigured).also { state ->
        app.appScope.launch {
            combine(app.plasmaSyncProvider.state, app.sync.status) { auth, statuses -> auth to statuses["plasma-sync"] }
                .collect { (auth, route) -> state.value = plasmaConnectionReason(auth, route) }
        }
    }
    override suspend fun plasmaLogin(password: String) {
        try {
            val current = app.settings.current()
            val choice = app.plasmaSync.login(current.plasmaSyncUrl, password, current.plasmaSyncDeviceName ?: android.os.Build.MODEL) {
                app.settings.setPlasmaSyncRoute(current.plasmaSyncUrl, current.plasmaSyncName)
            }
            if (choice != null) throw SettingsFailure(ErrorCode.CONFIRMATION_REQUIRED)
        } catch (e: PlasmaSyncRateLimitFailure) {
            throw SettingsFailure(ErrorCode.RATE_LIMITED, e.retryAfterSeconds?.let(TimeUnit.SECONDS::toMillis))
        } catch (e: app.plasmatv.core.sync.SyncFailure) {
            throw SettingsFailure(if (e.reason == SyncError.AUTHORIZATION) ErrorCode.UNAUTHORIZED else ErrorCode.UNREACHABLE)
        }
    }
    override val changes = app.settings.settings.map { Unit }
    override val profileId = app.currentProfile.id
    override suspend fun read() = app.settings.current()
    override suspend fun write(values: Map<SettingDefinition, String>, profile: ProfileId?) = app.settings.setRemote(values, profile)
    override suspend fun writeProfile(values: Map<SettingDefinition, String>, expectedRevision: Long?) {
        try {
            app.profiles.withRemoteProfile(expectedRevision) { profile -> app.settings.setRemote(values, profile) }
        } catch (_: app.plasmatv.tv.data.profile.ProfileRepository.RevisionChanged) {
            throw SettingsFailure(ErrorCode.PROFILE_CHANGED)
        } catch (_: app.plasmatv.tv.data.profile.ProfileRepository.NoActiveProfile) {
            throw SettingsFailure(ErrorCode.NO_ACTIVE_PROFILE)
        }
    }
    override suspend fun keys(servers: Collection<SearchServer>) = app.settings.searchServerKeysFor(servers)
    override suspend fun servers(update: (SearchServerSettings) -> SearchServerSettings, secret: Pair<SearchServerId, String?>?) =
        app.settings.updateSearchServers(update, secret)
    override suspend fun testTorrServer(settings: AppSettings) { SettingsConnectionChecks.torrServer(app, settings) }
    override suspend fun testSearch(server: SearchServer, key: String) = try {
        when (app.probeSearchServer(server, key)) {
            is SearchProbeResult.Ok -> ConnectionReason.ok
            SearchProbeResult.WrongKey -> ConnectionReason.invalidCredentials
            SearchProbeResult.Timeout -> ConnectionReason.timeout
            else -> ConnectionReason.unreachable
        }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { ConnectionReason.unreachable }
    override suspend fun connect(providerId: String): SyncConnectResult {
        require(providerId == "google-drive")
        val state = app.googleSync.remoteSignIn()
        if (state.phase == ProviderAuthPhase.CONFIGURATION_REQUIRED) throw SettingsFailure(ErrorCode.NOT_CONFIGURED)
        if (state.phase !in setOf(ProviderAuthPhase.WAITING, ProviderAuthPhase.AUTHORIZED)) throw SettingsFailure(ErrorCode.UNREACHABLE)
        return SyncConnectResult(state.verificationUrl, state.userCode)
    }
}

/** Same operation and engine as the TV connection button. */
object SettingsConnectionChecks {
    suspend fun torrServer(app: AppContainer, settings: AppSettings): String = app.torrentEngine(settings).probe()
}
