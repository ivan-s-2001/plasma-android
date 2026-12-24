package app.plasmatv.tv.ui.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.tv.BuildConfig
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.R
import app.plasmatv.tv.data.update.*
import app.plasmatv.tv.ui.components.BlockScreensaver
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

/** The dialog lives on home only; the offer and the download belong to [UpdateRepository]. */
@Composable
fun HomeUpdate() {
    val repository = (LocalContext.current.applicationContext as PlasmaApp).container.updates
    LaunchedEffect(repository) { repository.onHome() }
    UpdateOfferDialog()
}

/** The offer of [UpdateRepository] as a dialog; nothing while there is no offer. Home and «О приложении» show it. */
@Composable
fun UpdateOfferDialog() {
    UpdateOfferDialog((LocalContext.current.applicationContext as PlasmaApp).container.updates)
}

@Composable
internal fun UpdateOfferDialog(repository: UpdateRepository) {
    val context = LocalContext.current
    val offer by repository.offer.collectAsState()
    val text = rememberProfileText()
    val language = LocalUiLanguage.current
    var notes by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val notesButton = remember { FocusRequester() }
    var backToNotes by remember { mutableStateOf(false) }
    val current = offer ?: return
    val candidate = current.update
    val stage = current.stage

    fun install() = repository.install(context.packageManager.canRequestPackageInstalls()) { openInstaller(context, it) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // A finished download, or the return from Android settings, continues once the screen is resumed.
    LaunchedEffect(stage, lifecycle) {
        val ready = stage is UpdateStage.Ready && stage.error == null
        if (ready || stage is UpdateStage.Permission) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (ready || context.packageManager.canRequestPackageInstalls()) install()
        }
    }

    val downloading = stage is UpdateStage.Downloading
    // Keys inside the dialog window do not reach the activity's idle timer.
    BlockScreensaver(downloading)
    if (notes) {
        OptionSheet(text(R.string.update_whats_new), onDismiss = { notes = false }, closeLabel = text(R.string.update_close)) {
            ReleaseNotes(candidate.release.body.orEmpty())
        }
        return
    }
    RegisterModal()
    Dialog(onDismissRequest = { if (downloading) repository.cancelDownload() else repository.close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        // The only dim is the `bg` 70 % below (8.15); the system one would add to it.
        SideEffect { window?.setDimAmount(0f) }
        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.DialogDim)),
            contentAlignment = Alignment.Center) {
            val shape = RoundedCornerShape(PlasmaShape.Lg)
            Column(Modifier.width(PlasmaUpdate.Width).background(PlasmaColors.Surface1, shape)
                .border(PlasmaSize.FocusWidth / 2, PlasmaColors.Surface3, shape).padding(PlasmaUpdate.Padding),
                verticalArrangement = Arrangement.spacedBy(PlasmaUpdate.Gap)) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(PlasmaUpdate.Gap)) {
                    Icon(DownloadIcon, null, Modifier.size(PlasmaUpdate.TitleIcon), tint = PlasmaColors.Plasma)
                    Text(text(R.string.update_title, candidate.version.toString()), style = MaterialTheme.typography.titleLarge.fullLines())
                }
                val date = remember(candidate, language) {
                    releaseDay(candidate.release.publishedAt, language, ZoneId.systemDefault())?.let { text(R.string.update_released, it) } ?: "—"
                }
                Text(updateSummary(candidate.asset?.let { text(R.string.update_size, megabytes(it.size, language)) }, date,
                    text(R.string.update_you_have, BuildConfig.VERSION_NAME)),
                    style = MaterialTheme.typography.bodyMedium.fullLines(), color = PlasmaColors.TextSecondary)
                val bullets = remember(candidate) { changeBullets(candidate.release.body.orEmpty()) }
                if (bullets.isNotEmpty()) Column(Modifier.padding(top = PlasmaUpdate.ListTop)) {
                    bullets.forEach {
                        Row {
                            Text("•", Modifier.width(PlasmaUpdate.BulletIndent), style = MaterialTheme.typography.bodyLarge.fullLines())
                            Text(it, style = MaterialTheme.typography.bodyLarge.fullLines(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                when (stage) {
                    is UpdateStage.Downloading -> DownloadProgress(stage.bytes, candidate.asset?.size ?: 1, text, language)
                    is UpdateStage.Permission ->
                        Note(text(R.string.update_permission_note), PlasmaColors.TextSecondary)
                    is UpdateStage.DownloadFailed -> Note(
                        text(if (stage.noSpace) R.string.update_no_space else R.string.update_download_failed), PlasmaColors.Danger)
                    is UpdateStage.Ready -> when (stage.error) {
                        InstallError.Installer -> Note(text(R.string.update_installer_failed), PlasmaColors.Danger)
                        InstallError.Settings -> Note(text(R.string.update_settings_failed), PlasmaColors.Danger)
                        null -> InstallCaption(text(R.string.update_install_caption))
                    }
                    UpdateStage.Offer ->
                        if (candidate.asset == null) Note(text(R.string.update_unavailable), PlasmaColors.TextSecondary)
                        else InstallCaption(text(R.string.update_install_caption))
                }
                Row(Modifier.padding(top = PlasmaUpdate.ActionsTop),
                    horizontalArrangement = Arrangement.spacedBy(PlasmaUpdate.ActionGap)) {
                    val primary = Modifier.focusRequester(focus)
                    val offered = stage == UpdateStage.Offer
                    // One node for every stage: a button created in place of the focused one keeps its resting fill.
                    if (!offered || candidate.asset != null) Button(
                        onClick = {
                            when (stage) {
                                is UpdateStage.Downloading -> repository.cancelDownload()
                                is UpdateStage.Permission -> try {
                                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:${context.packageName}")))
                                } catch (_: Exception) { repository.settingsUnavailable() }
                                is UpdateStage.Ready -> install()
                                is UpdateStage.DownloadFailed, UpdateStage.Offer -> repository.download()
                            }
                        },
                        modifier = primary,
                        contentPadding = PaddingValues(start = if (offered) PlasmaSpace.x4 else PlasmaSpace.x5, end = PlasmaSpace.x5),
                    ) {
                        if (offered) {
                            Icon(DownloadIcon, null, Modifier.size(PlasmaSize.Icon))
                            Spacer(Modifier.width(PlasmaSpace.x2))
                        }
                        Text(when (stage) {
                            is UpdateStage.Downloading -> text(R.string.update_cancel)
                            is UpdateStage.Permission -> text(R.string.update_settings)
                            is UpdateStage.Ready -> text(if (stage.error == null) R.string.update_install else R.string.update_retry)
                            is UpdateStage.DownloadFailed -> text(R.string.update_retry)
                            UpdateStage.Offer -> text(R.string.update_offer)
                        })
                    }
                    if (!downloading) {
                        OutlinedButton(onClick = repository::later,
                            modifier = if (candidate.asset == null) primary else Modifier) { Text(text(R.string.update_later)) }
                        if (stage !is UpdateStage.Permission) GhostButton(onClick = { notes = true; backToNotes = true },
                            modifier = Modifier.focusRequester(notesButton)) { Text(text(R.string.update_whats_new)) }
                    }
                }
            }
        }
        LaunchedEffect(stage.javaClass, (stage as? UpdateStage.Ready)?.error, notes) {
            withFrameNanos { }
            (if (backToNotes) notesButton else focus).requestFocus()
            backToNotes = false
        }
    }
}

/** Material «download» of the mockups update-*. */
private val DownloadIcon = ImageVector.Builder("download", PlasmaSize.Icon, PlasmaSize.Icon, 24f, 24f).addPath(
    PathParser().parsePathString("M12 4v11M7.5 10.5 12 15l4.5-4.5M5 19.5h14").toNodes(),
    stroke = SolidColor(PlasmaColors.TextPrimary), strokeLineWidth = 2f,
    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
).build()

/** The line height of the design system also above the first and below the last line, as in the mockups. */
private fun TextStyle.fullLines() =
    copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))

@Composable
private fun DownloadProgress(bytes: Long, size: Long, text: ProfileText, language: String) = Column(Modifier.padding(top = PlasmaUpdate.ProgressTop),
    verticalArrangement = Arrangement.spacedBy(PlasmaUpdate.ProgressTextTop)) {
    val shape = RoundedCornerShape(PlasmaShape.Xs)
    Box(Modifier.fillMaxWidth().height(PlasmaUpdate.ProgressHeight)
        .background(PlasmaColors.Focus.copy(alpha = PlasmaUpdate.ProgressTrack), shape)) {
        Box(Modifier.fillMaxWidth((bytes.toFloat() / size).coerceIn(0f, 1f)).fillMaxHeight().background(PlasmaColors.Plasma, shape))
    }
    Text(text(R.string.update_downloading, megabytes(bytes, language), megabytes(size, language)),
        style = MaterialTheme.typography.bodySmall.fullLines(), color = PlasmaColors.TextSecondary)
}

@Composable
private fun Note(text: String, color: Color) = Text(text, Modifier.padding(top = PlasmaUpdate.NoteTop),
    style = MaterialTheme.typography.bodyLarge.fullLines(), color = color)

@Composable
private fun InstallCaption(caption: String) = Text(caption, Modifier.padding(top = PlasmaUpdate.NoteTop),
    style = MaterialTheme.typography.bodySmall.fullLines(), color = PlasmaColors.TextTertiary)

/** Arrows scroll the text; past either end they move focus, so «Закрыть» below stays reachable. */
@Composable
private fun ReleaseNotes(text: String) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().heightIn(max = PlasmaSize.DialogHeight / 3 * 2)
        .border(PlasmaSize.FocusWidth, if (focused) PlasmaColors.Focus else PlasmaColors.Surface1,
            RoundedCornerShape(PlasmaShape.Md))
        .onFocusChanged { focused = it.isFocused }
        .onPreviewKeyEvent { event ->
            val direction = when {
                event.key == Key.DirectionUp && scroll.canScrollBackward -> -1
                event.key == Key.DirectionDown && scroll.canScrollForward -> 1
                else -> return@onPreviewKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown) scope.launch { scroll.scrollBy(direction * scroll.viewportSize * .2f) }
            true
        }
        .focusable().verticalScroll(scroll).padding(PlasmaSpace.x2)) {
        Text(remember(text) { plainNotes(text) }, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun openInstaller(context: Context, file: File): Boolean = try {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    true
} catch (_: Exception) { false }

/** Size is shown only when this device has an APK to download. */
internal fun updateSummary(size: String?, date: String, have: String): String = listOfNotNull(size, date, have).joinToString(" · ")

/** «5 декабря» / «December 5» for an ISO instant; null when there is no readable date. */
internal fun releaseDay(published: String?, language: String, zone: ZoneId): String? = runCatching {
    val locale = Locale.forLanguageTag(language)
    val pattern = if (locale.language == "en") "MMMM d" else "d MMMM"
    DateTimeFormatter.ofPattern(pattern, locale).withZone(zone).format(Instant.parse(published))
}.getOrNull()

internal fun megabytes(bytes: Long, language: String) = String.format(Locale.forLanguageTag(language), "%.1f", bytes / 1_000_000.0)
