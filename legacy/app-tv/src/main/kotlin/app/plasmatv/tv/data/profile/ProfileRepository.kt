package app.plasmatv.tv.data.profile

import android.os.SystemClock
import androidx.room.withTransaction
import app.plasmatv.core.model.profile.Profile
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.profile.ProfileId
import app.plasmatv.core.sync.Address
import app.plasmatv.core.sync.LEGACY_PROFILE_ID
import app.plasmatv.core.sync.syncJson
import app.plasmatv.tv.data.SharedData
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.MetaEntity
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive

/** Null while the TV is on the profile picker or onboarding. */
class CurrentProfile(initial: ProfileId? = ProfileId(LEGACY_PROFILE_ID),
                     private val beforeChange: () -> Unit = {}) {
    private val mutable = MutableStateFlow(initial)
    val id: StateFlow<ProfileId?> = mutable.asStateFlow()
    internal var generation: Long = 0
        private set
    internal fun select(id: ProfileId?) {
        if (mutable.value == id) return
        beforeChange()
        generation++
        mutable.value = id
    }
    internal fun requireId(): ProfileId = checkNotNull(id.value) { "No active profile" }
}

enum class PinResult { Accepted, Incorrect, Locked, Changed }

internal class ProfilePins(private val elapsed: () -> Long = SystemClock::elapsedRealtime) {
    private data class Attempts(val failures: Int, val until: Long)
    private val attempts = mutableMapOf<ProfileId, Attempts>()
    private val mutex = Mutex()

    /** Rest of the lock for [id]; 0 when a PIN may be tried again. */
    suspend fun lockedForMs(id: ProfileId): Long = mutex.withLock { ((attempts[id]?.until ?: 0) - elapsed()).coerceAtLeast(0) }

    suspend fun check(id: ProfileId, saved: PinVerifier?, pin: String): PinResult = mutex.withLock {
        if (saved == null) return@withLock PinResult.Accepted
        val previous = attempts[id]
        if (previous != null && previous.until > elapsed()) return@withLock PinResult.Locked
        if (pin.matches(PIN) && matches(saved, pin)) {
            attempts.remove(id)
            return@withLock PinResult.Accepted
        }
        val count = (previous?.failures ?: 0) + 1
        if (count >= 5) {
            attempts[id] = Attempts(0, elapsed() + 30_000)
            PinResult.Locked
        } else {
            attempts[id] = Attempts(count, 0)
            PinResult.Incorrect
        }
    }

    suspend fun encode(pin: String): PinVerifier = withContext(Dispatchers.Default) {
        require(pin.matches(PIN))
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val hash = derive(pin, salt, ITERATIONS)
        PinVerifier(Base64.getEncoder().encodeToString(salt), Base64.getEncoder().encodeToString(hash), ITERATIONS)
    }

    private suspend fun matches(saved: PinVerifier, pin: String): Boolean = withContext(Dispatchers.Default) {
        if (saved.iterations !in 10_000..1_000_000) return@withContext false
        try {
            val salt = Base64.getDecoder().decode(saved.salt)
            val hash = Base64.getDecoder().decode(saved.hash)
            salt.size == 16 && hash.size == 32 && MessageDigest.isEqual(hash, derive(pin, salt, saved.iterations))
        } catch (_: IllegalArgumentException) { false }
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = pin.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        chars.fill('\u0000')
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    private companion object {
        val PIN = Regex("[0-9]{4}")
        const val ITERATIONS = 120_000
    }
}

data class ProfileStartup(val last: ProfileId?, val openLast: Boolean = true, val openSingle: Boolean = true) {
    fun automatic(profiles: List<Profile>): ProfileId? {
        val chosen = if (profiles.size == 1) profiles.single().takeIf { openSingle }
        else profiles.firstOrNull { openLast && it.id == last }
        return chosen?.takeUnless(Profile::hasPin)?.id
    }
}

internal data class ProfileOnboardingPath(val restore: Boolean, val autoSelect: ProfileId?)

internal fun onboardingPath(synced: Boolean, hasDraft: Boolean, profiles: List<Profile>, startup: ProfileStartup): ProfileOnboardingPath {
    val restore = synced && !hasDraft && profiles.isNotEmpty()
    val only = profiles.singleOrNull()
    return ProfileOnboardingPath(restore, only?.takeIf { restore && startup.openSingle && !it.hasPin }?.id)
}

class ProfileRepository(private val db: HistoryDatabase, private val current: CurrentProfile) {
    private val dao = db.dao()
    private val shared = SharedData(db)
    private val pins = ProfilePins()
    private val selection = Mutex()
    private var remoteRevision = SecureRandom().nextLong().ushr(12)
    private var remoteStamp: Any? = null
    private var remoteLanguages = emptyMap<String, String>()

    internal data class RemoteState(val activeId: ProfileId?, val revision: Long, val profiles: List<Profile>, val languages: Map<String, String>)
    internal class RevisionChanged : Exception()
    internal class NoActiveProfile : Exception()

    private suspend fun remoteStateLocked(refreshLanguages: Boolean = false): RemoteState {
        val rows = dao.profiles()
        val languages = if (!refreshLanguages) remoteLanguages else shared.core.nonProgressRecords().filter {
            it.profileSection()?.second == "settings" && it.address.entity == app.plasmatv.tv.data.SettingKeys.LANGUAGE.name && it.action == "put"
        }.mapNotNull { event ->
            event.value?.jsonPrimitive?.contentOrNull?.takeIf { it in setOf("ru-RU", "en-US") }
                ?.let { event.profileSection()!!.first to it }
        }.toMap()
        remoteLanguages = languages
        val stamp = Triple(current.generation, rows.map { it.id to it.revision }, languages)
        if (stamp != remoteStamp) { remoteStamp = stamp; remoteRevision++ }
        return RemoteState(current.id.value, remoteRevision, rows.map { it.toProfile() }, languages)
    }

    internal suspend fun remoteState(refreshLanguages: Boolean = false): RemoteState = selection.withLock { remoteStateLocked(refreshLanguages) }

    internal suspend fun pinLockMs(id: ProfileId): Long = pins.lockedForMs(id)

    /** Player commands need selection exclusion, but perform no database write. */
    internal suspend fun <T> withRemoteSelection(revision: Long?, block: suspend () -> T): T = selection.withLock {
        val state = remoteStateLocked()
        if (revision == null || revision != state.revision) throw RevisionChanged()
        if (state.activeId == null) throw NoActiveProfile()
        block()
    }

    /** Serialize a remote library write with TV activation; the transaction also excludes sync writes. */
    internal suspend fun <T> withRemoteProfile(revision: Long?, block: suspend (ProfileId) -> T): T = selection.withLock {
        db.withTransaction {
            val state = remoteStateLocked()
            if (revision == null || revision != state.revision) throw RevisionChanged()
            block(state.activeId ?: throw NoActiveProfile())
        }
    }

    private suspend fun checkRemoteRevision(expected: Long?) {
        if (expected != null && remoteStateLocked().revision != expected) throw RevisionChanged()
    }

    /** Only the paired-phone Q5 handler calls this after checking confirmation and its feature flag. */
    internal suspend fun clearPin(id: ProfileId, expectedRemoteRevision: Long? = null): PinResult = selection.withLock {
        db.withTransaction {
            checkRemoteRevision(expectedRemoteRevision)
            val row = dao.profile(id.value) ?: return@withTransaction PinResult.Changed
            val profile = row.toProfile()
            shared.core.change(Address("profiles", id.value),
                ProfilePayload(profile.name, profile.color, null, row.createdAt).encode())
            PinResult.Accepted
        }
    }
    private val mutableStartup = MutableStateFlow(ProfileStartup(null))
    val startup = mutableStartup.asStateFlow()
    val onboardingRestored: Flow<Boolean> = dao.observeMeta(ONBOARDING_RESTORED).map { it == "1" }.distinctUntilChanged()
    val profiles: Flow<List<Profile>> = dao.observeProfiles().map { rows -> rows.map { it.toProfile() } }.distinctUntilChanged()

    suspend fun initialize(): Boolean = selection.withLock {
        shared.core.nonProgressRecords()
        dao.profile(LEGACY_PROFILE_ID)?.takeIf { it.revision.isEmpty() }?.let { row ->
            shared.core.change(Address("profiles", row.id),
                ProfilePayload(row.name, ProfileColor.valueOf(row.color), null, row.createdAt).encode())
        }
        mutableStartup.value = ProfileStartup(
            dao.meta(LAST)?.let(::ProfileId), dao.meta(OPEN_LAST) != "0", dao.meta(OPEN_SINGLE) != "0")
        val complete = dao.meta(ONBOARDING_COMPLETE) == "1"
        if (complete) {
            val initial = startup.value.automatic(dao.profiles().map { it.toProfile() })
            withContext(Dispatchers.Main.immediate) { current.select(initial) }
        }
        complete
    }

    suspend fun setStartup(openLast: Boolean? = null, openSingle: Boolean? = null) = selection.withLock {
        db.withTransaction {
            if (openLast != null) dao.putMeta(MetaEntity(OPEN_LAST, if (openLast) "1" else "0"))
            if (openSingle != null) dao.putMeta(MetaEntity(OPEN_SINGLE, if (openSingle) "1" else "0"))
        }
        mutableStartup.update { it.copy(openLast = openLast ?: it.openLast, openSingle = openSingle ?: it.openSingle) }
    }

    /** Runs cleanup before publishing the new identity. The caller owns foreground navigation. */
    suspend fun activate(id: ProfileId, pin: String = "", expectedRemoteRevision: Long? = null, beforeSwitch: suspend () -> Unit = {}): PinResult = selection.withLock {
        checkRemoteRevision(expectedRemoteRevision)
        val row = dao.profile(id.value) ?: return@withLock PinResult.Changed
        val result = verify(id, row.pin, pin)
        if (result != PinResult.Accepted) return@withLock result
        if (current.id.value != id) beforeSwitch()
        db.withTransaction {
            checkRemoteRevision(expectedRemoteRevision)
            if (dao.profile(id.value)?.revision != row.revision) return@withTransaction PinResult.Changed
            dao.putMeta(MetaEntity(LAST, id.value))
            PinResult.Accepted
        }.also {
            if (it == PinResult.Accepted) {
                mutableStartup.update { state -> state.copy(last = id) }
                withContext(Dispatchers.Main.immediate) { current.select(id) }
            }
        }
    }

    suspend fun clearIfRemoved(beforeSwitch: suspend () -> Unit = {}) = selection.withLock {
        val active = current.id.value ?: return@withLock
        if (dao.profile(active.value) == null) {
            beforeSwitch()
            withContext(Dispatchers.Main.immediate) { current.select(null) }
        }
    }

    suspend fun verify(id: ProfileId, pin: String): PinResult {
        val row = dao.profile(id.value) ?: return PinResult.Changed
        val result = verify(id, row.pin, pin)
        return if (dao.profile(id.value)?.revision == row.revision) result else PinResult.Changed
    }

    private suspend fun verify(id: ProfileId, saved: String?, pin: String) =
        pins.check(id, saved?.let { syncJson.decodeFromString(PinVerifier.serializer(), it) }, pin)

    suspend fun create(name: String, color: ProfileColor, pin: String? = null, expectedRemoteRevision: Long? = null,
                       remoteLanguage: String? = null): ProfileId {
        require(remoteLanguage == null || remoteLanguage in setOf("ru-RU", "en-US"))
        val profile = Profile(ProfileId.new(), name.trim(), color, pin != null, System.currentTimeMillis())
        val payload = ProfilePayload(profile.name, color, pin?.let { pins.encode(it) }, profile.createdAt)
        selection.withLock { db.withTransaction {
            checkRemoteRevision(expectedRemoteRevision)
            check(dao.profiles().size < LIMIT)
            shared.core.change(Address("profiles", profile.id.value), payload.encode())
            writeRemoteLanguage(profile.id, remoteLanguage)
        } }
        return profile.id
    }

    /** Replacement PIN null removes it. Keeping it requires authorization as well. */
    suspend fun edit(id: ProfileId, name: String, color: ProfileColor, authorization: String = "",
                     keepPin: Boolean = true, replacementPin: String? = null, expectedRemoteRevision: Long? = null,
                     remoteLanguage: String? = null): PinResult {
        require(remoteLanguage == null || remoteLanguage in setOf("ru-RU", "en-US"))
        val row = dao.profile(id.value) ?: return PinResult.Changed
        val result = verify(id, row.pin, authorization)
        if (result != PinResult.Accepted) return result
        val profile = row.toProfile().copy(name = name.trim(), color = color)
        val next = if (keepPin) row.pin?.let { syncJson.decodeFromString(PinVerifier.serializer(), it) }
            else replacementPin?.let { pins.encode(it) }
        return selection.withLock { db.withTransaction {
            checkRemoteRevision(expectedRemoteRevision)
            if (dao.profile(id.value)?.revision != row.revision) return@withTransaction PinResult.Changed
            shared.core.change(Address("profiles", id.value), ProfilePayload(profile.name, color, next, row.createdAt).encode())
            writeRemoteLanguage(id, remoteLanguage)
            PinResult.Accepted
        } }
    }

    suspend fun delete(id: ProfileId, authorization: String = "", expectedRemoteRevision: Long? = null): PinResult {
        val row = dao.profile(id.value) ?: return PinResult.Changed
        val result = verify(id, row.pin, authorization)
        if (result != PinResult.Accepted) return result
        return selection.withLock { db.withTransaction {
            checkRemoteRevision(expectedRemoteRevision)
            if (dao.profile(id.value)?.revision != row.revision || dao.profiles().size <= 1) return@withTransaction PinResult.Changed
            val addresses = shared.core.registerAddresses { it.profileSection()?.first == id.value }
            shared.core.changeAll((addresses + Address("profiles", id.value)).associateWith { null }, delete = true)
            PinResult.Accepted
        } }
    }

    suspend fun completeOnboarding() { dao.putMeta(MetaEntity(ONBOARDING_COMPLETE, "1")) }

    private suspend fun writeRemoteLanguage(id: ProfileId, value: String?) {
        if (value != null) {
            shared.set(app.plasmatv.core.sync.profileSection(id.value, "settings"),
                app.plasmatv.tv.data.SettingKeys.LANGUAGE.name, JsonPrimitive(value))
            remoteLanguages = remoteLanguages + (id.value to value)
        }
    }

    companion object {
        const val LIMIT = 8
        private const val LAST = "profiles.last"
        private const val OPEN_LAST = "profiles.openLast"
        private const val OPEN_SINGLE = "profiles.openSingle"
    }
}
