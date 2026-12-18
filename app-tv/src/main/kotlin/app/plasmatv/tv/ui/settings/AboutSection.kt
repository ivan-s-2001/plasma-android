package app.plasmatv.tv.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.design.OutlinedButton
import app.plasmatv.tv.BuildConfig
import app.plasmatv.tv.R
import app.plasmatv.tv.data.update.PROJECT_REPOSITORY
import app.plasmatv.tv.data.update.UpdateStatus
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.update.UpdateOfferDialog

/** The status line under the version: a dot and words, never colour alone (7.7). */
internal data class UpdateLine(val level: StatusLevel, @StringRes val text: Int, val version: String? = null)

internal fun updateLine(status: UpdateStatus): UpdateLine = when (status) {
    UpdateStatus.Unknown -> UpdateLine(StatusLevel.Neutral, R.string.about_update_unknown)
    UpdateStatus.Checking -> UpdateLine(StatusLevel.Busy, R.string.about_update_checking)
    UpdateStatus.UpToDate -> UpdateLine(StatusLevel.Ok, R.string.about_update_current)
    is UpdateStatus.Available -> UpdateLine(StatusLevel.Warning, R.string.about_update_available, status.version.toString())
    UpdateStatus.Failed -> UpdateLine(StatusLevel.Error, R.string.about_update_failed)
}

internal fun versionWithBuild(name: String, code: Int) = "$name ($code)"

/**
 * «О приложении» (`settings-about.html`): the version card with «Проверить», the TMDB notice, the switch of automatic
 * checks and the licenses. The debug card exists in debug builds only. Update channel and the error-report log are not
 * here: nothing in the app produces them yet.
 */
@Composable
internal fun AboutSection(container: AppContainer, first: FocusRequester) {
    val text = rememberProfileText()
    val updates = container.updates
    val status by updates.status.collectAsState()
    val automatic by updates.automatic.collectAsState()
    var notices by remember { mutableStateOf(false) }
    var sources by remember { mutableStateOf(false) }
    SettingsPage(text(R.string.settings_section_about)) {
        Row(
            Modifier.fillMaxWidth()
                .background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Lg))
                .padding(horizontal = PlasmaSpace.x5, vertical = PlasmaSpace.x4)
                .heightIn(min = PlasmaSize.Button),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painterResource(app.plasmatv.design.R.drawable.plasma_logo_horizontal),
                contentDescription = stringResource(R.string.app_name),
                modifier = Modifier.width(PlasmaSize.StepperLabel),
            )
            Column(Modifier.weight(1f)) {
                Text(text(R.string.about_version, versionWithBuild(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)),
                    style = MaterialTheme.typography.titleLarge)
                val line = updateLine(status)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                    StatusDot(line.level)
                    Text(line.version?.let { text(line.text, it) } ?: text(line.text), style = MaterialTheme.typography.bodyMedium,
                        color = PlasmaColors.TextSecondary)
                }
            }
            // Stays enabled while checking: a disabled button would drop the focus; a second press is ignored.
            OutlinedButton(onClick = updates::checkNow, modifier = Modifier.focusRequester(first)) {
                PlasmaIconImage(PlasmaIcon.Sync); Spacer(Modifier.width(PlasmaSpace.x2)); Text(text(R.string.about_update_check))
            }
        }
        Row(
            // The mockup sets the notice 10 px (5 dp) further from the version card than the other rows.
            Modifier.fillMaxWidth().padding(top = PlasmaSpace.x1)
                .background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Md))
                .padding(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.x3),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painterResource(R.drawable.tmdb_logo_primary_short),
                contentDescription = null,
                modifier = Modifier.width(PlasmaSpace.x12),
            )
            Text(
                text(R.string.tmdb_attribution),
                style = MaterialTheme.typography.bodySmall,
                color = PlasmaColors.TextSecondary,
            )
        }
        SwitchRow(text(R.string.about_update_auto), text(R.string.about_update_auto_hint), automatic,
            updates::setAutomatic, icon = PlasmaIcon.Download)
        SettingRow(text(R.string.about_notices), text(R.string.about_notices_summary), { notices = true }, icon = PlasmaIcon.Shield)
        SettingRow(text(R.string.about_source_code), "github.com/$PROJECT_REPOSITORY", { sources = true }, icon = PlasmaIcon.Shield)
        Footnote(text(R.string.about_no_statistics))
        if (BuildConfig.DEBUG) RecoDebugBlock(container)
    }
    // A newer version found by «Проверить» is offered here, as on the home screen.
    UpdateOfferDialog()
    if (sources) OptionSheet(text(R.string.about_source_code), { sources = false },
        subtitle = "github.com/$PROJECT_REPOSITORY", closeLabel = text(R.string.about_source_close), focusClose = true) {
        PairingQr("https://github.com/$PROJECT_REPOSITORY", text(R.string.about_source_qr))
    }
    if (notices) OpenSourceLicenses { notices = false }
}
