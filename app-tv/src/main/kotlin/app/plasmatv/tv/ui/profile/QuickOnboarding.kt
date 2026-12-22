package app.plasmatv.tv.ui.profile

import app.plasmatv.core.model.profile.Profile
import app.plasmatv.tv.data.profile.ProfileOnboardingPath
import app.plasmatv.tv.data.profile.ProfileStartup
import app.plasmatv.tv.data.profile.onboardingPath

/** Local interrupted onboarding and cloud-restored profiles use the same safe picker.
 * In particular, a single PIN-protected profile is never automatically activated. */
internal fun quickOnboardingPath(profiles: List<Profile>, startup: ProfileStartup): ProfileOnboardingPath =
    onboardingPath(synced = profiles.isNotEmpty(), hasDraft = false, profiles = profiles, startup = startup)

/** Number only screens the viewer actually visits; optional restore is not a mandatory setup step. */
internal fun quickOnboardingProgress(stage: Int, visitedSync: Boolean, existingPicker: Boolean = false): Pair<Int, Int> = when {
    stage == 1 -> 1 to 2
    stage == 2 -> 2 to (if (existingPicker) 4 else 3)
    stage == 3 && existingPicker -> if (visitedSync) 3 to 4 else 2 to 3
    stage == 4 && existingPicker -> if (visitedSync) 4 to 4 else 3 to 3
    else -> if (visitedSync) 3 to 3 else 2 to 2
}
