package app.plasmatv.tv.playback

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.tv.ui.UserMessage
import app.plasmatv.tv.ui.components.ErrorView
import app.plasmatv.tv.ui.components.LoadingView
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ExternalPlayer(val packageName: String, val label: String)

/** Stored player choice for an app outside the supported list: Android picks it, nothing is recorded. */
internal const val OTHER_PLAYER = "other"

private val stubPackages = setOf("com.android.tv.frameworkpackagestubs", "com.google.android.tv.frameworkpackagestubs")

/** Installed apps of the [supportedPlayers] menu that accept a network video. */
internal suspend fun installedExternalPlayers(context: Context): List<ExternalPlayer> = withContext(Dispatchers.IO) {
    val manager = context.packageManager
    supportedPlayers.flatMap { it.packages }.mapNotNull { name ->
        val probe = resolveVideo(manager, name, "http://example.invalid/video.mkv", "video/x-matroska") ?: return@mapNotNull null
        val app = manager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.applicationInfo
        app?.let { ExternalPlayer(name, it.loadLabel(manager).toString()) }
    }
}

private fun videoIntent(uri: Uri, mimeType: String): Intent =
    Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType)

/** The generic Android video intent has no portable contract for authorization headers. */
internal fun externalStreamUrl(handle: StreamHandle): String? {
    if (handle.requestHeaders.isNotEmpty()) return null
    val url = handle.uri.toHttpUrlOrNull() ?: return null
    return handle.uri.takeIf { url.username.isEmpty() && url.password.isEmpty() }
}

private fun resolveVideo(manager: PackageManager, packageName: String, uri: String, mimeType: String?): Intent? {
    val protocol = ExternalPlayerProtocol.forPackage(packageName)
    val data = Uri.parse(uri)
    val typed = videoIntent(data, mimeType ?: "video/*").setPackage(packageName)
    val preferredActivity = when {
        protocol == ExternalPlayerProtocol.MX -> "$packageName.ActivityScreen"
        protocol == ExternalPlayerProtocol.VLC && Build.VERSION.SDK_INT <= 32 -> "org.videolan.vlc.gui.video.VideoPlayerActivity"
        else -> null
    }
    val candidates = buildList {
        preferredActivity?.let { add(Intent(typed).setClassName(packageName, it)) }
        add(typed)
        if (protocol != null && mimeType != null && mimeType != "video/*") add(videoIntent(data, "video/*").setPackage(packageName))
    }
    return candidates.firstOrNull { manager.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.exported == true }
}

/**
 * No package: Android lists the video apps on every launch. A plain implicit intent may go straight to one
 * of them, and then the player the user means by «Другой» cannot be reached.
 */
private fun resolveAnyVideo(context: Context, uri: String, mimeType: String?, chooserTitle: String): Intent? {
    val intent = videoIntent(Uri.parse(uri), mimeType ?: "video/*")
    val available = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        .any { it.activityInfo.packageName != context.packageName && it.activityInfo.packageName !in stubPackages }
    return if (available) Intent.createChooser(intent, chooserTitle) else null
}

@Composable
internal fun ExternalPlayback(
    handle: StreamHandle,
    packageName: String,
    active: Boolean,
    onReturn: () -> Unit,
    onBuiltIn: () -> Unit,
    playbackHistory: ExternalPlayerHistory? = null,
) {
    val context = LocalContext.current
    val text = app.plasmatv.tv.ui.profile.rememberProfileText()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val returnToFiles by rememberUpdatedState(onReturn)
    var launched by rememberSaveable { mutableStateOf(false) }
    var leftPlasma by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var generation by rememberSaveable { mutableStateOf<Int?>(null) }
    val sessionId = rememberSaveable { UUID.randomUUID().toString() }
    val protocol = playbackHistory?.protocol
    var emptyResult by rememberSaveable { mutableStateOf(false) }
    var finishing by rememberSaveable { mutableStateOf(false) }
    var justPlusProgress by remember { mutableStateOf<ExternalProgress?>(null) }

    fun finish(progress: ExternalProgress?) {
        if (finishing) return
        finishing = true
        val startedGeneration = generation
        if (progress == null || startedGeneration == null || playbackHistory == null) {
            returnToFiles()
            return
        }
        generation = null
        playbackHistory.scope.launch(Dispatchers.Main.immediate) {
            try {
                playbackHistory.record(progress, startedGeneration, sessionId)
                returnToFiles()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = text(app.plasmatv.tv.R.string.player_external_save_failed)
            }
        }
    }
    val justPlus = protocol == ExternalPlayerProtocol.JUST_PLUS
    val justPlusCallback = if (justPlus) rememberJustPlusCallback(context, sessionId) { report ->
        protocol?.readProgress(Activity.RESULT_OK, report, handle.uri, actionOverride = "com.justplus.player.result")
            ?.let { justPlusProgress = it }
    } else null
    val resultLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!launched || protocol == null) return@rememberLauncherForActivityResult
        val progress = protocol.readProgress(result.resultCode, result.data, handle.uri)
        val failed = runCatching {
            protocol.failed(result.resultCode, result.data?.action, result.data?.getStringExtra("end_by"))
        }.getOrDefault(false)
        when {
            failed -> error = text(app.plasmatv.tv.R.string.player_external_playback_error)
            justPlus -> if (progress != null) justPlusProgress = progress
            result.data == null && result.resultCode == Activity.RESULT_CANCELED -> emptyResult = true
            else -> finish(progress)
        }
    }

    // A separate task can cause Android to report an empty cancellation before playback starts.
    // Keep the torrent alive until the host really returns to the foreground.
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (launched && event == Lifecycle.Event.ON_PAUSE) leftPlasma = true
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(lifecycleState, leftPlasma, emptyResult, justPlusProgress, error) {
        if (!launched || lifecycleState != Lifecycle.State.RESUMED || error != null) return@LaunchedEffect
        when {
            leftPlasma && protocol == null -> returnToFiles()
            leftPlasma && justPlus -> {
                // Just+ can report via PendingIntent a little after Android resumes the host.
                if (justPlusProgress == null) delay(700)
                finish(justPlusProgress)
            }
            emptyResult -> {
                if (!leftPlasma) delay(1_000)
                returnToFiles()
            }
        }
    }
    LaunchedEffect(active, lifecycleState, justPlusCallback) {
        if (!active || lifecycleState != Lifecycle.State.RESUMED || launched || error != null || (justPlus && justPlusCallback == null)) return@LaunchedEffect
        val url = externalStreamUrl(handle)
        if (url == null) {
            error = text(app.plasmatv.tv.R.string.player_external_auth_needed)
            return@LaunchedEffect
        }
        val chooserTitle = text(app.plasmatv.tv.R.string.player_external_chooser)
        val intent = withContext(Dispatchers.IO) {
            if (packageName == OTHER_PLAYER) resolveAnyVideo(context, url, handle.mimeType, chooserTitle)
            else resolveVideo(context.packageManager, packageName, url, handle.mimeType)
        }
        if (lifecycle.currentState != Lifecycle.State.RESUMED) return@LaunchedEffect
        if (intent == null) {
            error = text(if (packageName == OTHER_PLAYER) app.plasmatv.tv.R.string.player_external_no_app
                else app.plasmatv.tv.R.string.player_external_app_unavailable)
            return@LaunchedEffect
        }
        if (playbackHistory != null) {
            generation = try { playbackHistory.prepare(intent, justPlusCallback) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (lifecycle.currentState != Lifecycle.State.RESUMED) return@LaunchedEffect
        }
        try {
            launched = true
            if (playbackHistory == null) context.startActivity(intent) else resultLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            launched = false
            error = text(app.plasmatv.tv.R.string.player_external_missing)
        } catch (_: SecurityException) {
            launched = false
            error = text(app.plasmatv.tv.R.string.player_external_denied)
        }
    }
    val problem = error
    if (problem == null) LoadingView(text(app.plasmatv.tv.R.string.player_external_opening))
    else ErrorView(UserMessage(problem, title = text(app.plasmatv.tv.R.string.player_external_open_failed)),
        onRetry = null, onOpenSettings = null, secondaryLabel = text(app.plasmatv.tv.R.string.player_external_use_builtin), onSecondary = onBuiltIn)
}
