package app.plasmatv.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import app.plasmatv.design.IdleTimer
import app.plasmatv.design.KeySwallow
import app.plasmatv.tv.ui.LinkRequest
import app.plasmatv.tv.ui.PlasmaShell
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.profile.ProfileOnboarding
import app.plasmatv.tv.ui.profile.ProfileScreen
import app.plasmatv.tv.ui.profile.ProfileBackground
import app.plasmatv.tv.ui.profile.ProfileLanguage

class MainActivity : ComponentActivity() {
    /** Remote keys only (this dispatch), never Compose events: the screensaver counts real presses. */
    private lateinit var idle: IdleTimer
    /** The press that woke the screensaver does nothing else. */
    private val wakePress = KeySwallow()
    /** Latest `plasma://` link; a new object per intent, so the same link twice opens twice. */
    private var link by mutableStateOf<LinkRequest?>(null)
    /** Debug-only locale override for reproducible UI screenshots; release always uses profile language. */
    private var debugUiLanguage by mutableStateOf<String?>(null)
    private var windowFocused = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        idle = IdleTimer(lifecycleScope)
        // A recreated activity restores its back stack; the link that started it was already handled.
        if (savedInstanceState == null) handle(intent, cold = true)
        if (BuildConfig.DEBUG) applyDebugExtras(intent)
        // The theme background only covers the starting window. Compose paints the same colour over
        // the whole screen, so keeping the window background would add a full-screen pass per frame.
        window.setBackgroundDrawable(null)
        setContent {
            val container = (application as PlasmaApp).container
            val settings by container.settings.settings.collectAsState(initial = null)
            LaunchedEffect(settings?.screensaverMinutes) {
                idle.setTimeout(settings?.screensaverMinutes?.let { it * 60_000L })
            }
            val active by container.currentProfile.id.collectAsState()
            val onboarded by container.onboardingComplete.collectAsState()
            PlasmaTheme(reducedMotion = settings?.reducedMotion == true) {
                when {
                    onboarded == null -> ProfileBackground {}
                    onboarded == false -> ProfileOnboarding(container, settings)
                    active == null -> ProfileScreen(container, root = true, onCancel = ::finish, onSelected = {})
                    else -> key(active) {
                        val personalSettings = settings?.takeIf { it.profileId == active }
                        ProfileLanguage(debugUiLanguage ?: personalSettings?.language ?: "ru-RU") {
                            PlasmaShell(container, personalSettings, idle, link, onLinkHandled = { if (link === it) link = null })
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (BuildConfig.DEBUG) applyDebugExtras(intent)
        setIntent(intent)
        handle(intent, cold = false)
    }

    private fun handle(intent: Intent?, cold: Boolean) {
        if (intent?.action == Intent.ACTION_VIEW) link = LinkRequest(intent.dataString, cold)
    }

    // Activity.dispatchKeyEvent is public platform API; lint flags the androidx.core ComponentActivity
    // redeclaration (@RestrictTo on its key-dispatch helpers), a known false positive for this override.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (wakePress.filter(down, event.keyCode, event.repeatCount)) return true
        if (down && ::idle.isInitialized && idle.onKey() && event.keyCode !in PASS_THROUGH) {
            wakePress.arm(event.keyCode)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** A system dialog (permission, volume panel, notification) over the app: no screensaver under it. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus == windowFocused || !::idle.isInitialized) return
        windowFocused = hasFocus
        if (hasFocus) idle.unblock() else idle.block()
    }

    /**
     * Debug-only (SYNC-EMU), called under `BuildConfig.DEBUG`: the scenario extra is stored in debug
     * preferences and cleared when answered or switched `off`, so a killed process finds the question
     * again at the next launch without any extra; the sync fixture and the player flag live for one process.
     */
    private fun applyDebugExtras(intent: Intent?) {
        val container = (application as PlasmaApp).container
        intent?.getStringExtra(EXTRA_DEBUG_LANGUAGE)?.takeIf { it in setOf("ru-RU", "en-US") }?.let {
            debugUiLanguage = it
        }
        val prefs = getSharedPreferences(app.plasmatv.tv.data.sync.DebugSwitchScenario.PREFS, MODE_PRIVATE)
        val raw = intent?.getStringExtra(EXTRA_DEBUG_SWITCH_SCENARIO)
        if (raw == "off") prefs.edit().remove(app.plasmatv.tv.data.sync.DebugSwitchScenario.PREF_KEY).apply()
        else if (app.plasmatv.tv.data.sync.DebugSwitchScenario.parse(raw) != null)
            prefs.edit().putString(app.plasmatv.tv.data.sync.DebugSwitchScenario.PREF_KEY, raw).apply()
        // A launch with the extra always injects anew; without it the pending scenario is read once per process.
        if (raw != null || container.debugSwitchScenario.value == null) container.debugSwitchScenario.value =
            app.plasmatv.tv.data.sync.DebugSwitchScenario.parse(prefs.getString(app.plasmatv.tv.data.sync.DebugSwitchScenario.PREF_KEY, null))
                ?.let { app.plasmatv.tv.data.sync.DebugSwitchScenario.Injection(it) }
        if (intent?.hasExtra(EXTRA_DEBUG_PLAYER) == true) container.debugPlayerOnScreen.value = intent.getBooleanExtra(EXTRA_DEBUG_PLAYER, false)
        intent?.getStringExtra(EXTRA_DEBUG_SYNC_FIXTURE)?.let { container.debugSyncFixture.value = app.plasmatv.tv.ui.sync.DebugSyncFixture.parse(it) }
        intent?.getStringExtra(EXTRA_DEBUG_TRANSFER_PROGRESS)?.let { rawProgress ->
            container.debugChoicePreview.value = rawProgress == "choice"
            container.debugTransferProgress.value = when {
                rawProgress == "off" || rawProgress == "choice" -> null
                rawProgress == "connecting" -> app.plasmatv.core.sync.TransferProgress(0, null)
                else -> rawProgress.split('/').takeIf { it.size == 2 }?.let { (done, total) ->
                    val d = done.toIntOrNull()
                    val t = total.toIntOrNull()
                    if (d != null && t != null) app.plasmatv.core.sync.TransferProgress(d, t) else null
                }
            }
        }
    }

    private companion object {
        /** Volume keys still change the volume: that is the system's action, not one under the screensaver. */
        val PASS_THROUGH = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)

        /** Debug-only (SYNC-EMU): `<routes>[/<failure>]`, see [app.plasmatv.tv.data.sync.DebugSwitchScenario]; `off` clears it. */
        const val EXTRA_DEBUG_SWITCH_SCENARIO = "plasmatv.debug.switch_scenario"
        /** Debug-only (SYNC-EMU): boolean, the player counts as on screen for the 8b window. */
        const val EXTRA_DEBUG_PLAYER = "plasmatv.debug.player"
        /** Debug-only (SYNC-EMU): `gd:ok,od:choice,...`, see [app.plasmatv.tv.ui.sync.DebugSyncFixture]; `off` clears it. */
        const val EXTRA_DEBUG_SYNC_FIXTURE = "plasmatv.debug.sync_fixture"
        /** Debug-only (SYNC-EMU): reproducible profile locale for UI captures, `ru-RU` or `en-US`. */
        const val EXTRA_DEBUG_LANGUAGE = "plasmatv.debug.language"
        /** Debug-only (SYNC-EMU): `connecting`, `N/M`, `choice`, or `off` for DatasetChoiceSheet captures. */
        const val EXTRA_DEBUG_TRANSFER_PROGRESS = "plasmatv.debug.transfer_progress"
    }
}
