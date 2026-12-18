package app.plasmatv.tv.ui.sync

import androidx.annotation.StringRes
import app.plasmatv.tv.R

/** Cloud-specific copy shared by Settings, onboarding and authorization sheets. */
internal enum class CloudService(
    @StringRes val within: Int,
    @StringRes val location: Int,
    val choice: ChoiceProvider,
    @StringRes val label: Int,
    @StringRes val reauth: Int,
    @StringRes val signOutText: Int,
    @StringRes val signOutFootnote: Int,
    @StringRes val signInTitle: Int,
    @StringRes val unavailable: Int,
    @StringRes val offlineWaiting: Int,
    @StringRes val signInAgain: Int,
    @StringRes val signInNetwork: Int,
    @StringRes val signInQuota: Int,
    @StringRes val signInIntro: Int,
    @StringRes val qr: Int,
    @StringRes val errorNetwork: Int,
    @StringRes val errorQuota: Int,
    @StringRes val errorAuth: Int,
    @StringRes val errorConflict: Int,
    @StringRes val errorInvalid: Int,
) {
    GOOGLE_DRIVE(
        R.string.sync_settings_within_google, R.string.sync_settings_location_google,
        ChoiceProvider.GOOGLE_DRIVE,
        R.string.profile_onb_google, R.string.profile_onb_sync_reauth, R.string.profile_onb_sign_out_text,
        R.string.profile_onb_sign_out_footnote, R.string.profile_onb_signin_title, R.string.profile_onb_signin_unavailable,
        R.string.profile_onb_signin_offline_waiting, R.string.profile_onb_signin_again, R.string.profile_onb_signin_network,
        R.string.profile_onb_signin_quota, R.string.profile_onb_signin_intro, R.string.profile_onb_signin_qr,
        R.string.profile_onb_error_network, R.string.profile_onb_error_quota, R.string.profile_onb_error_auth,
        R.string.profile_onb_error_conflict, R.string.profile_onb_error_invalid,
    ),
    ONEDRIVE(
        R.string.sync_settings_within_onedrive, R.string.sync_settings_location_onedrive,
        ChoiceProvider.ONEDRIVE,
        R.string.profile_onb_onedrive, R.string.onedrive_reauth, R.string.onedrive_sign_out_text,
        R.string.onedrive_sign_out_footnote, R.string.onedrive_signin_title, R.string.onedrive_signin_unavailable,
        R.string.onedrive_signin_offline_waiting, R.string.onedrive_signin_again, R.string.onedrive_signin_network,
        R.string.onedrive_signin_quota, R.string.onedrive_signin_intro, R.string.onedrive_signin_qr,
        R.string.onedrive_error_network, R.string.onedrive_error_quota, R.string.onedrive_error_auth,
        R.string.onedrive_error_conflict, R.string.onedrive_error_invalid,
    ),
    YANDEX_DISK(
        R.string.sync_settings_within_yandex, R.string.sync_settings_location_yandex,
        ChoiceProvider.YANDEX_DISK,
        R.string.profile_onb_yandex, R.string.yandex_reauth, R.string.yandex_sign_out_text,
        R.string.yandex_sign_out_footnote, R.string.yandex_signin_title, R.string.yandex_signin_unavailable,
        R.string.yandex_signin_offline_waiting, R.string.yandex_signin_again, R.string.yandex_signin_network,
        R.string.yandex_signin_quota, R.string.yandex_signin_intro, R.string.yandex_signin_qr,
        R.string.yandex_error_network, R.string.yandex_error_quota, R.string.yandex_error_auth,
        R.string.yandex_error_conflict, R.string.yandex_error_invalid,
    ),
}
