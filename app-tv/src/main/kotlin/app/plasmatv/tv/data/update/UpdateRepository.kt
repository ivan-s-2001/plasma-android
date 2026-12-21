package app.plasmatv.tv.data.update

import android.content.Context
import android.os.Build
import app.plasmatv.tv.BuildConfig
import app.plasmatv.tv.data.services.DataStoreManifestCache
import app.plasmatv.tv.data.services.PagesFirstManifestFetcher
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/** DEVICE-only preferences: never part of profile or provider sync. */
interface UpdatePreferences {
    /** Time of the last successful check, ms. */
    var checkedAt: Long
    /** Version hidden by «Позже». */
    var dismissed: String?
    /** Release JSON of an offer the user has not answered yet; survives process death. */
    var pending: String?
    /** «Проверять обновления автоматически»; on by default. A manual check does not depend on it. */
    var automatic: Boolean
}

private class SharedUpdatePreferences(context: Context) : UpdatePreferences {
    private val values = context.getSharedPreferences("apk_updates_device", Context.MODE_PRIVATE)
    override var checkedAt: Long
        get() = values.getLong("checked_at", 0)
        set(value) = values.edit().putLong("checked_at", value).apply()
    override var dismissed: String?
        get() = values.getString("dismissed", null)
        set(value) = values.edit().putString("dismissed", value).apply()
    override var pending: String?
        get() = values.getString("pending", null)
        set(value) = values.edit().putString("pending", value).apply()
    override var automatic: Boolean
        get() = values.getBoolean("automatic", true)
        set(value) = values.edit().putBoolean("automatic", value).apply()
    /** Hidden development opt-in; never surfaced as a user setting. Release is always enabled. */
    val developmentDialog: Boolean get() = values.getBoolean("development_show_update", false)
}

enum class InstallError { Installer, Settings }

sealed interface UpdateStage {
    data object Offer : UpdateStage
    data class Downloading(val bytes: Long) : UpdateStage
    data class DownloadFailed(val noSpace: Boolean) : UpdateStage
    /** The APK is complete. Without an [error] the installer opens as soon as the screen is resumed. */
    data class Ready(val file: File, val error: InstallError? = null) : UpdateStage
    /** Android has to allow installs from this app first. */
    data class Permission(val file: File) : UpdateStage
}

/** What «О приложении» says about updates: the last known answer, or that a check is running. */
sealed interface UpdateStatus {
    /** Nothing has been checked on this device yet. */
    data object Unknown : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data class Available(val version: Version) : UpdateStatus
    data object Failed : UpdateStatus
}

data class UpdateOffer(val update: AppUpdate, val stage: UpdateStage = UpdateStage.Offer)

/**
 * Process-wide owner of the update offer: the check and the download run in [scope] and survive
 * leaving home and activity recreation. Public functions are called from the main thread.
 */
class UpdateRepository(
    private val preferences: UpdatePreferences,
    private val checker: UpdateChecker,
    private val downloader: ApkDownloader,
    private val scope: CoroutineScope,
    private val currentVersion: String,
    private val abi: String,
    private val enabled: () -> Boolean = { true },
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val verifyPackage: (File) -> Boolean = { true },
) {
    private val started = AtomicBoolean()
    private val json = Json { ignoreUnknownKeys = true }
    private val mutableOffer = MutableStateFlow<UpdateOffer?>(null)
    val offer: StateFlow<UpdateOffer?> = mutableOffer.asStateFlow()
    private var download: Job? = null
    /** Guards [checking] and [manualWanted]: a press and the end of a check never interleave. */
    private val lock = Any()
    private var checking = false
    private var manualWanted = false
    private val mutableAutomatic = MutableStateFlow(preferences.automatic)
    val automatic: StateFlow<Boolean> = mutableAutomatic.asStateFlow()
    private val mutableStatus = MutableStateFlow(savedStatus())
    val status: StateFlow<UpdateStatus> = mutableStatus.asStateFlow()

    private fun savedStatus(): UpdateStatus {
        val saved = restorePending()
        return when {
            saved != null -> UpdateStatus.Available(saved.version)
            preferences.checkedAt > 0 -> UpdateStatus.UpToDate
            else -> UpdateStatus.Unknown
        }
    }

    fun setAutomatic(value: Boolean) {
        preferences.automatic = value
        mutableAutomatic.value = value
    }

    /**
     * «Проверить»: asks now, whatever the interval, and offers a newer version even if it was postponed. One check at a
     * time, automatic or manual: a press while the automatic check from home runs does not start a second request, it
     * makes that request answer as a manual one. The result is in [status] and, for a newer version, in [offer].
     */
    fun checkNow() {
        synchronized(lock) {
            manualWanted = true
            if (checking) return
            checking = true
        }
        val before = mutableStatus.value
        mutableStatus.value = UpdateStatus.Checking
        scope.launch(io) { runCheck(before) }
    }

    /** Runs once per process from home; network failures retry on the next process startup. */
    fun onHome() {
        if (!preferences.automatic) return
        if (!started.compareAndSet(false, true)) return
        scope.launch(io) {
            downloader.clearStale()
            val elapsed = now() - preferences.checkedAt
            if (elapsed in 0 until CHECK_INTERVAL_MS) {
                restorePending()?.let(::offerAutomatically)
                return@launch
            }
            // A manual check in flight answers for both.
            synchronized(lock) {
                if (checking) return@launch
                checking = true
                manualWanted = false
            }
            val before = mutableStatus.value
            mutableStatus.value = UpdateStatus.Checking
            runCheck(before)
        }
    }

    /**
     * Holds [checking]; publishes status, saved answer and offer together, whoever asked. A press that arrives after the
     * answer took its manual flag is not covered by that answer, so the check runs again: every press gets a manual result.
     */
    private suspend fun runCheck(before: UpdateStatus) {
        var released = false
        try {
            do {
                publishCheck(before)
                val again = synchronized(lock) { manualWanted.also { if (!it) { checking = false; released = true } } }
                if (again) mutableStatus.value = UpdateStatus.Checking
            } while (again)
        } catch (e: CancellationException) {
            mutableStatus.value = before
            throw e
        } finally {
            // Only a check that did not end normally still holds the slot; a later press may own it by now.
            if (!released) synchronized(lock) {
                manualWanted = false
                checking = false
            }
        }
    }

    private suspend fun publishCheck(before: UpdateStatus) {
        val checked = checker.check(currentVersion, abi)
        val manual = synchronized(lock) { manualWanted.also { manualWanted = false } }
        if (checked == null) {
            mutableStatus.value = if (manual) UpdateStatus.Failed else before
            // A failed due check still offers what an earlier one found.
            if (!manual) restorePending()?.let(::offerAutomatically)
            return
        }
        preferences.checkedAt = now()
        preferences.pending = checked.update?.let { json.encodeToString(GithubRelease.serializer(), it.release) }
        val found = checked.update
        mutableStatus.value = if (found == null) UpdateStatus.UpToDate else UpdateStatus.Available(found.version)
        if (found != null && manual) showOffer(found) else if (found != null) offerAutomatically(found)
    }

    private fun offerAutomatically(found: AppUpdate) {
        if (found.version.toString() != preferences.dismissed && enabled()) showOffer(found)
    }

    private fun showOffer(found: AppUpdate) {
        mutableOffer.update { open ->
            if (open?.update?.version != found.version) return@update UpdateOffer(found)
            // Prefer verified metadata if a previous check opened this offer via the unsigned fallback.
            if ((open.stage == UpdateStage.Offer || open.stage is UpdateStage.DownloadFailed) && found.asset?.sha256 != null) {
                open.copy(update = found)
            } else {
                open
            }
        }
    }

    private fun restorePending(): AppUpdate? {
        val saved = preferences.pending ?: return null
        val release = runCatching { json.decodeFromString(GithubRelease.serializer(), saved) }.getOrNull()
        val update = release?.let { evaluateRelease(it, currentVersion, abi)?.update }
        if (update == null) preferences.pending = null
        return update
    }

    /** «Позже»: this version stays hidden until a newer one is released. */
    fun later() {
        val current = mutableOffer.value ?: return
        preferences.dismissed = current.update.version.toString()
        // The saved answer stays: «О приложении» keeps saying the version exists; home does not offer it again.
        mutableOffer.value = null
    }

    /** «Назад»: closes the dialog for this process only; the next start offers the version again. */
    fun close() {
        mutableOffer.value = null
    }

    fun download() {
        val current = mutableOffer.value ?: return
        val asset = current.update.asset ?: return
        // The stage stays Downloading until a cancelled transfer has removed its file.
        if (current.stage is UpdateStage.Downloading) return
        setStage(UpdateStage.Downloading(0))
        download = scope.launch(io) {
            try {
                val file = downloader.download(asset) { bytes ->
                    mutableOffer.update {
                        if (it?.stage is UpdateStage.Downloading) it.copy(stage = UpdateStage.Downloading(bytes)) else it
                    }
                }
                if (!verifyPackage(file)) {
                    file.delete()
                    throw UpdateDownloadException(checksumMismatch = true)
                }
                setStage(UpdateStage.Ready(file))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStage(UpdateStage.DownloadFailed((e as? UpdateDownloadException)?.noSpace == true))
            }
        }.also { job ->
            // Runs after the downloader's cleanup, also for a job cancelled before it started.
            job.invokeOnCompletion { if (job.isCancelled) setStage(UpdateStage.Offer) }
        }
    }

    fun cancelDownload() {
        download?.cancel()
    }

    /**
     * Hands the downloaded APK to [open], only from a resumed screen: Android silently blocks
     * activity starts from the background. [allowed] is the «unknown apps» permission.
     */
    fun install(allowed: Boolean, open: (File) -> Boolean) {
        val file = when (val stage = mutableOffer.value?.stage) {
            is UpdateStage.Ready -> stage.file
            is UpdateStage.Permission -> stage.file
            else -> return
        }
        when {
            // The system cleared the cache: offer the download again.
            !file.isFile -> setStage(UpdateStage.Offer)
            !allowed -> setStage(UpdateStage.Permission(file))
            open(file) -> {
                // The installer owns the rest. A cancelled install is offered after the next check.
                preferences.pending = null
                mutableOffer.value = null
            }
            else -> setStage(UpdateStage.Ready(file, InstallError.Installer))
        }
    }

    fun settingsUnavailable() {
        val stage = mutableOffer.value?.stage as? UpdateStage.Permission ?: return
        setStage(UpdateStage.Ready(stage.file, InstallError.Settings))
    }

    private fun setStage(stage: UpdateStage) {
        mutableOffer.update { it?.copy(stage = stage) }
    }

    companion object {
        const val CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L

        fun create(context: Context, client: OkHttpClient, scope: CoroutineScope): UpdateRepository =
            create(context, client, scope, null)

        internal fun create(context: Context, client: OkHttpClient, scope: CoroutineScope, publicKey: ByteArray?): UpdateRepository {
            val preferences = SharedUpdatePreferences(context)
            return UpdateRepository(
                preferences = preferences,
                checker = UpdateChecker(
                    GithubReleaseTransport(client),
                    // Only instrumentation probes inject a test feed. Production follows Cinema Releases.
                    if (publicKey == null) null else UpdateFeed(
                        PagesFirstManifestFetcher(client, manifestFile = UPDATE_MANIFEST_FILE),
                        DataStoreManifestCache.forUpdates(context),
                        publicKey,
                    ),
                ),
                downloader = ApkDownloader(File(context.cacheDir, "updates"), HttpApkTransport(client)),
                scope = scope,
                currentVersion = BuildConfig.VERSION_NAME,
                verifyPackage = { file -> matchesInstalledCinema(context, file) },
                abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
                enabled = { !BuildConfig.DEBUG || preferences.developmentDialog },
            )
        }
    }
}

/** Require the same package and signing certificate before offering the system installer. */
@Suppress("DEPRECATION")
private fun matchesInstalledCinema(context: Context, file: File): Boolean {
    val pm = context.packageManager
    val flags = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
    val installed = pm.getPackageInfo(context.packageName, flags)
    val update = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: return false
    val signer = installed.signingInfo?.apkContentsSigners?.singleOrNull() ?: return false
    return update.packageName == installed.packageName && update.longVersionCode > installed.longVersionCode &&
        update.signingInfo?.apkContentsSigners?.singleOrNull() == signer
}
