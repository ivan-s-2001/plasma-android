package app.plasmatv.tv.data.profile

import app.plasmatv.core.model.profile.Profile
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.LEGACY_PROFILE_ID
import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.core.sync.splitProfileSection
import app.plasmatv.core.sync.syncJson
import app.plasmatv.tv.data.history.ProfileEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal class PinVerifier(val salt: String, val hash: String, val iterations: Int)

@Serializable
internal class ProfilePayload(
    val name: String,
    val color: ProfileColor,
    val pin: PinVerifier?,
    val createdAt: Long,
    val schemaVersion: Int = 1,
) {
    fun encode(): JsonElement = syncJson.encodeToJsonElement(serializer(), this)
}

internal fun ProfileEntity.toProfile() = Profile(ProfileId(id), name, ProfileColor.valueOf(color), pin != null, createdAt, schemaVersion)

internal fun Event.toProfileRow(): ProfileEntity? {
    val payload = value ?: return null
    return try {
        val row = syncJson.decodeFromJsonElement(ProfilePayload.serializer(), payload)
        if (row.schemaVersion != 1) return null
        ProfileEntity(address.entity, row.name, row.color.name,
            row.pin?.let { syncJson.encodeToString(PinVerifier.serializer(), it) },
            row.createdAt, row.schemaVersion, id).also { it.toProfile() }
    } catch (_: IllegalArgumentException) { null }
}

internal fun Event.profileSection(): Pair<String, String>? =
    splitProfileSection(address.section) ?: when {
        address.section == "settings" && address.entity in SharedSchema.profileSettings -> LEGACY_PROFILE_ID to "settings"
        address.section in SharedSchema.profileSections - "settings" -> LEGACY_PROFILE_ID to address.section
        else -> null
    }

internal fun legacyProfile() = ProfileEntity(LEGACY_PROFILE_ID, "Профиль 1", "lavender", null, 0, 1, "")

internal const val ONBOARDING_COMPLETE = "profiles.onboardingComplete"
internal const val ONBOARDING_RESTORED = "profiles.onboardingRestored"
