package app.plasmatv.tv.ui.sync

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.util.Log
import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.history.ProgressUpdate
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.Viewing
import app.plasmatv.tv.di.AppContainer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * Remote control of one application process for the two-TV Plasma Sync check (docs/agents/reports/PS-T5.md).
 * Reads one command per file `files/e2e/<n>.cmd` (tab separated) and writes `<n>.out`. The process stays alive
 * between commands, so server outages and long-poll delivery are observed in the normal runtime.
 * The revoke → restart scenario is scripted in docs/agents/reports/FIX-PS-T5/revoke-restart.sh.
 * The password arrives as an instrumentation argument and is never written to a result.
 */
class PlasmaSyncE2EProbe : Instrumentation() {
    private lateinit var args: Bundle
    private var choice: PendingChoice? = null

    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); super.onCreate(arguments); start() }

    override fun onStart() {
        val activity = startActivitySync(Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val app = (activity.application as PlasmaApp).container
        val dir = File(targetContext.filesDir, "e2e").apply { deleteRecursively(); mkdirs() }
        runBlocking {
            app.profileSetup.await()
            File(dir, "ready").writeText("ready")
            var next = 1
            while (true) {
                val file = File(dir, "$next.cmd")
                if (!file.exists()) { delay(200); continue }
                val parts = file.readText().trimEnd('\n').split('\t')
                if (parts[0] == "quit") break
                val out = try { withTimeout(90_000) { run(app, parts) } }
                catch (e: Exception) {
                    "error=${e.javaClass.simpleName}:${(e as? app.plasmatv.core.sync.SyncFailure)?.reason ?: e.message.orEmpty().take(200)}"
                }
                Log.i("PS-T5", "${parts[0]} -> ${out.replace('\n', ' ')}")
                File(dir, "$next.tmp").writeText(out + "\n")
                File(dir, "$next.tmp").renameTo(File(dir, "$next.out"))
                next++
            }
        }
        finish(0, Bundle())
    }

    private suspend fun run(app: AppContainer, c: List<String>): String {
        val actions = AppPlasmaSyncActions(app)
        return when (c[0]) {
            // Fresh install: activates the first profile and leaves onboarding, as the user would.
            "setup" -> {
                if (app.currentProfile.id.value == null) app.activateProfile(app.profiles.profiles.first().firstOrNull()?.id
                    ?: app.profiles.create("Дом", ProfileColor.entries.first()))
                app.finishOnboarding()
                "profile=${app.currentProfile.id.value}"
            }
            "login" -> {
                val address = c[1]
                actions.saveDeviceName(c[2])
                choice = actions.login(address, null, checkNotNull(args.getString("password")), c[2])
                choice?.let { "choice=required" } ?: "choice=none"
            }
            "connect" -> { choice = actions.connect(); choice?.let { "choice=required" } ?: "choice=none" }
            "choose" -> { checkNotNull(choice).confirm(c[1] == "server"); choice = null; "confirmed=${c[1]}" }
            "fav" -> {
                val id = MediaId(MediaId.TMDB, MediaType.MOVIE, c[1])
                app.favorites.toggle(MediaSummary(id, c[2], null, 2020, null, emptyList(), null, Artwork(null, null)))
                "ok"
            }
            "progress" -> {
                val id = MediaId(MediaId.TMDB, MediaType.MOVIE, c[1])
                app.history.record(ProgressUpdate(Viewing.Movie(id), SourceKey("btih:" + c[1].padStart(40, '0') + "/0"),
                    "movie.mkv", c[2], c[3].toLong(), 7_200_000, ended = false, generation = 0,
                    sessionId = "e2e-${System.currentTimeMillis()}", sequence = 1), flush = true)
                "ok"
            }
            "set" -> {
                val def = SettingKeys.ALL.single { it.name == c[1] }
                app.settings.set(def, c[2])
                "ok"
            }
            // The explicit way out of «Нужен вход» (and of a connected server).
            "signout" -> { actions.signOut(); "ok" }
            "syncnow" -> { app.plasmaSync.syncNow(); "ok" }
            "state" -> state(app)
            "devices" -> app.plasmaSync.devices().joinToString(";") { "${it.name}${if (it.current) "*" else ""}" }
            "revoke" -> {
                app.plasmaSync.revoke(app.plasmaSync.devices().single { it.name == c[1] && !it.current }.id)
                "revoked=${c[1]}"
            }
            else -> "unknown"
        }
    }

    private suspend fun state(app: AppContainer): String {
        val settings = app.settings.current()
        val status = app.plasmaSync.status.value[app.plasmaSync.providerId]
        val scoped = app.currentProfile.id.value?.let { app.history.forProfile(it) }
        val favorites = app.favorites.entries.first().map { it.summary.id.key }.sorted()
        val progress = scoped?.observeContinue()?.first().orEmpty().map { "${it.media.key}@${it.positionMs}" }.sorted()
        val records = app.sync.core.nonProgressRecords()
        val shared = records.filter { it.address.entity == SettingKeys.AUTOPICK_QUALITY.name ||
            it.address.entity == SettingKeys.AUTOPICK_MIN_SEEDERS.name || it.address.entity == SettingKeys.REDUCED_MOTION.name }
            .map { "${it.address.entity}=${it.value}" }.sorted()
        return listOf(
            "auth=${app.plasmaSync.authState.value}",
            "enabled=${app.plasmaSync.enabled.value}",
            "setupError=${app.plasmaSync.error.value}",
            "phase=${status?.phase}",
            "routeError=${status?.error}",
            "lastSuccess=${status?.lastSuccessMs}",
            "profile=${app.currentProfile.id.value}",
            "favorites=$favorites",
            "progress=$progress",
            "settings=$shared",
            "deviceUrl=${settings.plasmaSyncDeviceUrl}",
        ).joinToString("\n")
    }
}
