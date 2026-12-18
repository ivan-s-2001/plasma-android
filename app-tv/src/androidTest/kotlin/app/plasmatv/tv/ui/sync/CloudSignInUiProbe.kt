package app.plasmatv.tv.ui.sync

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.tv.material3.MaterialTheme
import app.plasmatv.core.sync.ProviderLinkStore
import app.plasmatv.core.sync.ProviderStatus
import app.plasmatv.core.sync.SyncConnections
import app.plasmatv.core.sync.SyncCore
import app.plasmatv.core.sync.SyncDestination
import app.plasmatv.core.sync.SyncRuntime
import app.plasmatv.core.sync.SyncRuntimeStore
import app.plasmatv.core.sync.SyncState
import app.plasmatv.core.sync.SyncStore
import app.plasmatv.design.OptionSheet
import app.plasmatv.design.PlasmaColors
import app.plasmatv.providers.sync.objectstore.CloudProvider
import app.plasmatv.providers.sync.objectstore.ProviderAuthError
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.providers.sync.objectstore.ProviderAuthState
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.profile.ProfileLanguage
import app.plasmatv.tv.ui.profile.rememberProfileText
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Visual acceptance probe for A48-FIX on tv34: renders onboarding step 2 and settings sync
 * sign-in sheets in code, success, error, and reauth states in RU and EN using a synthetic
 * [CloudProvider] (never touches real clouds or accounts).
 */
class CloudSignInUiProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val report = Bundle()
        try {
            runAll()
            report.putString("stream", "CloudSignInUiProbe PASS\n")
            finish(Activity.RESULT_OK, report)
        } catch (e: Throwable) {
            report.putString("stream", "CloudSignInUiProbe FAILED ${e.javaClass.simpleName}: ${e.message}\n")
            finish(Activity.RESULT_CANCELED, report)
        }
    }

    private fun runAll() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val provider = FakeCloudProvider()
        val store = object : SyncStore {
            private val state = SyncState("a48-probe", "tv34", "gen-1")
            override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
        }
        val core = SyncCore(store, clock = { 100L })
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        val links = object : ProviderLinkStore {
            private var value: String? = null
            override suspend fun read(providerId: String) = value
            override suspend fun write(providerId: String, value: String) { this.value = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        val connections = SyncConnections(runtime, links, emptyMap())
        val controller = CloudSyncController(scope, connections, provider)
        val dataChoice = DataChoiceState(
            scope = scope,
            connect = { PendingChoice(1_700_000_000_000L, 1_700_086_400_000L) {} },
            linked = {},
        )

        var currentStyle by mutableStateOf(CloudAuthStyle.ONBOARDING)
        var currentLang by mutableStateOf("ru")
        var currentSuccess by mutableStateOf(false)
        var shotIndex by mutableStateOf(0)

        val activity = startActivitySync(
            Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ComponentActivity

        runOnMainSync {
            activity.setContent {
                PlasmaTheme {
                    ProfileLanguage(currentLang) {
                        val copy = rememberProfileText()
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                            if (currentSuccess) {
                                CloudDataChoiceSheet(
                                    service = CloudService.GOOGLE_DRIVE,
                                    data = dataChoice,
                                    errorText = { it.name },
                                    onDismiss = {},
                                )
                            } else {
                                val title = copy(CloudService.GOOGLE_DRIVE.signInTitle)
                                val subtitle = if (currentStyle == CloudAuthStyle.ONBOARDING) {
                                    copy(R.string.profile_onb_signin_hint)
                                } else {
                                    copy(R.string.sync_settings_code)
                                }
                                val closeLabel = if (currentStyle == CloudAuthStyle.ONBOARDING) {
                                    copy(R.string.profile_cancel)
                                } else {
                                    copy(R.string.sync_settings_cancel)
                                }
                                OptionSheet(title, {}, closeLabel = closeLabel, subtitle = subtitle) {
                                    CloudAuthorizationPanel(
                                        controller = controller,
                                        service = CloudService.GOOGLE_DRIVE,
                                        style = currentStyle,
                                        waitForNewGrant = false,
                                        onAuthorized = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val outDir = File("/sdcard/Download/a48-shots").apply { mkdirs() }
        val scenarios = listOf(
            "code" to ProviderAuthState(
                phase = ProviderAuthPhase.WAITING,
                userCode = "TV-1234",
                verificationUrl = "https://www.google.com/device",
                completeUrl = "https://www.google.com/device?user_code=TV-1234",
                expiresAtMs = System.currentTimeMillis() + 754_000L,
            ),
            "error" to ProviderAuthState(
                phase = ProviderAuthPhase.ERROR,
                error = ProviderAuthError.NETWORK,
            ),
            "reauth" to ProviderAuthState(
                phase = ProviderAuthPhase.REAUTH_REQUIRED,
            ),
        )

        for (lang in listOf("ru", "en")) {
            for (style in listOf(CloudAuthStyle.ONBOARDING, CloudAuthStyle.SETTINGS)) {
                val prefix = if (style == CloudAuthStyle.ONBOARDING) "onb" else "settings"
                for ((name, authState) in scenarios) {
                    runOnMainSync {
                        currentLang = lang
                        currentStyle = style
                        currentSuccess = false
                        provider.mutableState.value = authState
                        shotIndex++
                    }
                    SystemClock.sleep(800)
                    saveScreenshot(File(outDir, "$prefix-$name-$lang.png"))
                }
                runOnMainSync {
                    currentLang = lang
                    currentStyle = style
                    currentSuccess = true
                    dataChoice.compare()
                    shotIndex++
                }
                SystemClock.sleep(800)
                saveScreenshot(File(outDir, "$prefix-success-$lang.png"))
            }
        }
    }

    private fun saveScreenshot(file: File) {
        val bitmap = uiAutomation.takeScreenshot() ?: error("takeScreenshot returned null for ${file.name}")
        file.outputStream().use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "compress failed for ${file.name}" }
        }
        bitmap.recycle()
    }

    private class FakeCloudProvider : CloudProvider {
        override val type = "fake-google"
        override val id = "fake-google"
        override val configured = true
        val mutableState = MutableStateFlow(ProviderAuthState(ProviderAuthPhase.SIGNED_OUT))
        override val state: StateFlow<ProviderAuthState> = mutableState
        override suspend fun restore() = Unit
        override suspend fun authorize() = Unit
        override suspend fun credentialId(): String? = "fake-cred"
        override suspend fun signOut() = Unit
        override fun destination(credentialId: String): SyncDestination =
            throw UnsupportedOperationException("the sheet flow never opens a route")
    }
}
