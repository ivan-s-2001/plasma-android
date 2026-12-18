package app.plasmatv.tv.ui.sync

import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.Button
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaOnboarding
import app.plasmatv.design.PlasmaShape
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.design.WaitingSpinner
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import app.plasmatv.providers.sync.objectstore.ProviderAuthError
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.tv.ui.profile.rememberProfileText
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The sign-in panel of both screens (A48, review W2-a34 P3): the device code, the address, the countdown
 * and the errors of the controller's state, in the language of the profile. The two mockups keep their own
 * look — [CloudAuthStyle.ONBOARDING] shows the plain code, [CloudAuthStyle.SETTINGS] the monospace code
 * with the waiting ring (8.6, A59-P4 5).
 */
internal enum class CloudAuthStyle { ONBOARDING, SETTINGS }

/** The shared state model (A48): the message resource of one phase outside the waiting screen. */
@StringRes
internal fun signInMessage(phase: ProviderAuthPhase, error: ProviderAuthError?, service: CloudService): Int = when (phase) {
    ProviderAuthPhase.CONFIGURATION_REQUIRED -> service.unavailable
    ProviderAuthPhase.REQUESTING_CODE -> R.string.profile_onb_signin_requesting
    ProviderAuthPhase.DENIED -> R.string.profile_onb_signin_denied
    ProviderAuthPhase.EXPIRED -> R.string.profile_onb_signin_expired
    ProviderAuthPhase.REAUTH_REQUIRED -> service.signInAgain
    ProviderAuthPhase.ERROR -> when (error) {
        ProviderAuthError.NETWORK, ProviderAuthError.TIMEOUT -> service.signInNetwork
        ProviderAuthError.QUOTA -> service.signInQuota
        ProviderAuthError.STORAGE -> R.string.profile_onb_signin_storage
        else -> R.string.profile_onb_signin_failed
    }
    else -> service.signInIntro
}

/** The message of the waiting screen: the network failure keeps the code, the plain wait does not. */
internal fun signInWaitingMessage(service: CloudService, offline: Boolean): Int =
    if (offline) service.offlineWaiting else R.string.profile_onb_signin_waiting

/** What the waiting line shows: an error keeps the offline warning, otherwise the remaining countdown or plain wait. */
internal sealed interface WaitingStatus {
    data class Message(@StringRes val resId: Int) : WaitingStatus
    data class Countdown(val minutes: Long, val seconds: Long) : WaitingStatus
}

/** Resolves the waiting status for the current error and remaining code lifetime. */
internal fun signInWaitingStatus(
    service: CloudService,
    error: ProviderAuthError?,
    remainingSeconds: Long,
): WaitingStatus = when {
    error != null -> WaitingStatus.Message(signInWaitingMessage(service, offline = true))
    remainingSeconds > 0 -> WaitingStatus.Countdown(remainingSeconds / 60, remainingSeconds % 60)
    else -> WaitingStatus.Message(signInWaitingMessage(service, offline = false))
}

/** True when sign-in reached [ProviderAuthPhase.AUTHORIZED] and, if [waitForNewGrant] is set, the grant changed. */
internal fun shouldCompleteAuthorization(
    phase: ProviderAuthPhase,
    credentialId: String?,
    initialCredential: String?,
    waitForNewGrant: Boolean,
): Boolean = phase == ProviderAuthPhase.AUTHORIZED && (!waitForNewGrant || credentialId != initialCredential)

/** The sign-in address without the scheme and www, as both screens showed it. */
internal fun signInAddress(raw: String?) = raw.orEmpty().removePrefix("https://").removePrefix("www.")

@Composable
internal fun CloudAuthorizationPanel(
    controller: CloudSyncController,
    service: CloudService,
    style: CloudAuthStyle = CloudAuthStyle.SETTINGS,
    waitForNewGrant: Boolean = false,
    onAuthorized: () -> Unit,
) {
    val copy = rememberProfileText()
    val state by controller.authState.collectAsState()
    // The code is typed on a phone, often for minutes without a remote key: no screensaver over it.
    app.plasmatv.tv.ui.components.BlockScreensaver()
    val initialCredential = remember(controller) { state.credentialId.takeIf { waitForNewGrant } }
    LaunchedEffect(state.phase, state.credentialId) {
        if (shouldCompleteAuthorization(state.phase, state.credentialId, initialCredential, waitForNewGrant))
            onAuthorized()
    }
    DisposableEffect(controller) { onDispose { controller.cancelSignIn() } }
    when (state.phase) {
        ProviderAuthPhase.CONFIGURATION_REQUIRED -> Text(copy(service.unavailable))
        ProviderAuthPhase.REQUESTING_CODE -> Text(copy(R.string.profile_onb_signin_requesting), color = PlasmaColors.TextSecondary)
        ProviderAuthPhase.WAITING -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
            // The code is typed on the phone; the QR only saves typing the address.
            state.verificationUrl?.let { VerificationQr(state.completeUrl ?: it, service.qr) }
            if (style == CloudAuthStyle.SETTINGS) Spacer(Modifier.height(PlasmaSpace.x1))
            Text(signInAddress(state.verificationUrl), style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextSecondary)
            Text(copy(R.string.profile_onb_signin_code), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
            // Моноширинно и без лигатур в настройках: «x» не превращается в «×», «l» не похожа на «I» (8.6, A59-P4 5).
            Text(state.userCode.orEmpty(),
                style = if (style == CloudAuthStyle.SETTINGS) MaterialTheme.typography.displayMedium.copy(fontSize = 28.sp,
                    letterSpacing = 0.06.em, fontFamily = FontFamily.Monospace, fontFeatureSettings = "\"liga\" 0, \"clig\" 0")
                else MaterialTheme.typography.displayMedium,
                maxLines = 1, softWrap = false)
            val expiration = state.expiresAtMs
            var remaining by remember(expiration) { mutableLongStateOf(0) }
            LaunchedEffect(expiration) {
                while (expiration != null) {
                    remaining = ((expiration - System.currentTimeMillis()).coerceAtLeast(0) + 999) / 1000
                    if (remaining == 0L) break
                    delay(1000)
                }
            }
            val status = when (val waiting = signInWaitingStatus(service, state.error, remaining)) {
                is WaitingStatus.Message -> copy(waiting.resId)
                is WaitingStatus.Countdown -> copy(R.string.profile_onb_signin_expires, waiting.minutes, waiting.seconds)
            }
            if (style == CloudAuthStyle.SETTINGS) {
                // Кольцо ожидания у «Ждём подтверждения» (макет settings-sync-signin.html).
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                    // Кольцо статично — бесконечная анимация здесь не оправдана (27-ui-performance).
                    WaitingSpinner(spinning = false)
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
                }
            } else {
                Text(status, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
            }
        }
        ProviderAuthPhase.AUTHORIZED -> Unit
        else -> {
            Text(copy(signInMessage(state.phase, state.error, service)))
            Button(onClick = controller::beginSignIn) { Text(copy(R.string.profile_onb_signin_get_code)) }
        }
    }
}

@Composable
private fun VerificationQr(url: String, @StringRes description: Int) {
    val copy = rememberProfileText()
    val bitmap by produceState<Bitmap?>(null, url) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 300, 300, mapOf(EncodeHintType.MARGIN to 0))
                val pixels = IntArray(matrix.width * matrix.height) { i ->
                    if (matrix[i % matrix.width, i / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
                Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
            }.getOrNull()
        }
    }
    bitmap?.let {
        Box(Modifier.size(PlasmaOnboarding.Qr).background(Color.White, RoundedCornerShape(PlasmaShape.Md)).padding(PlasmaSpace.x3)) {
            Image(remember(it) { it.asImageBitmap() }, copy(description), Modifier.fillMaxSize())
        }
    }
}