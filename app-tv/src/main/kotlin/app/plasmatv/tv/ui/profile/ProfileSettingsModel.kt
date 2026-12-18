package app.plasmatv.tv.ui.profile

import app.plasmatv.core.model.profile.Profile
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.tv.data.profile.ProfileRepository

/** What a tile of «Настройки → Профили» says under the name: the open profile first, then the PIN, else the way to edit. */
internal enum class ProfileTileCaption { Current, Pin, Edit }

internal fun profileTileCaption(isCurrent: Boolean, hasPin: Boolean): ProfileTileCaption = when {
    isCurrent -> ProfileTileCaption.Current
    hasPin -> ProfileTileCaption.Pin
    else -> ProfileTileCaption.Edit
}

/** The profile «Открывать последний профиль» would open: the last one, else the current one; null when there is none. */
internal fun lastProfileName(profiles: List<Profile>, last: ProfileId?, current: ProfileId?): String? =
    (profiles.firstOrNull { it.id == last } ?: profiles.firstOrNull { it.id == current })?.name

/** «Добавить профиль» is offered below the limit only ([ProfileRepository.LIMIT]). */
internal fun canAddProfile(count: Int): Boolean = count < ProfileRepository.LIMIT
