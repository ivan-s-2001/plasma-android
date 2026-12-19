package app.plasmatv.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

val syncJson = Json { encodeDefaults = true; ignoreUnknownKeys = false }
const val MAX_PACKET_BYTES = 1_048_576
const val MAX_BATCH = 256
const val MAX_PENDING_BYTES = 16_777_216

/** Lexicographically larger ASCII device ID wins equal millisecond timestamps. */
@Serializable
data class Stamp(val timeMs: Long, val device: String) : Comparable<Stamp> {
    override fun compareTo(other: Stamp): Int = compareValuesBy(this, other, { it.timeMs }, { it.device })
}

@Serializable
data class Address(val section: String, val entity: String, val field: String = "", val source: String = "")

@Serializable
data class Event(
    val id: String,
    val generation: String,
    val address: Address,
    val sectionVersion: Stamp,
    val changed: Stamp,
    val action: String = "put",
    val value: JsonElement? = null,
)

@Serializable
data class Packet(val format: Int = 1, val group: String, val generation: String, val events: List<Event>)

/** Snapshot records retain original timestamps, IDs, tombstones and opaque unknown actions. */
@Serializable
data class Snapshot(
    val format: Int = 1,
    val group: String,
    val generation: String,
    val parent: String?,
    val packedAtMs: Long,
    val sections: Map<String, Stamp>,
    val records: List<Event>,
    val unapplied: List<Event>,
    val coveredIds: Set<String>,
)

@Serializable
data class Receipt(val received: Set<String> = emptySet(), val applied: Set<String> = emptySet())

@Serializable
data class SyncState(
    override var group: String,
    val device: String,
    override var generation: String,
    var parent: String? = null,
    val sections: MutableMap<String, Stamp> = mutableMapOf(),
    override val records: MutableList<Event> = mutableListOf(),
    val journal: MutableMap<String, Event> = mutableMapOf(),
    val pending: MutableMap<String, Event> = mutableMapOf(),
    val seen: MutableSet<String> = mutableSetOf(),
    val applied: MutableSet<String> = mutableSetOf(),
    // Each key identifies provider + remote endpoint + direction. Sparse event IDs, never max(counter).
    val receipts: MutableMap<String, Receipt> = mutableMapOf(),
    val retired: MutableSet<String> = mutableSetOf(),
    val publishedGroups: MutableSet<String> = mutableSetOf(),
    override val routeEpochs: MutableMap<String, String> = mutableMapOf(),
    val destinations: MutableMap<String, String> = mutableMapOf(),
    var progressRevision: Long = 0,
    var significantRevision: Long = 0,
    // Local progress events held back from outgoing packets.
    val unpublishedProgress: MutableSet<String> = mutableSetOf(),
    // Inherited across coalesced ticks. Older persisted states fall back to the event timestamp.
    val progressPendingSince: MutableMap<String, Long> = mutableMapOf(),
    var versionClock: Long? = null,
    val cloudWriters: MutableMap<String, CloudWriterState> = mutableMapOf(),
    val fileRoutes: MutableSet<String> = mutableSetOf(),
    val cloudFolders: MutableMap<String, String> = mutableMapOf(),
) : SyncReadView {
    @Transient var eventLog: SyncEventLog = InMemorySyncEventLog(this)

    fun removeProgressHold(id: String): Boolean {
        progressPendingSince.remove(id)
        return unpublishedProgress.remove(id)
    }

    internal fun clearProgressHolds() {
        progressPendingSince.clear()
        unpublishedProgress.clear()
    }

    private fun lastVersion(): Long = versionClock ?: maxOf(
        sections.values.maxOfOrNull { it.timeMs } ?: Long.MIN_VALUE,
        (records.asSequence() + pending.values.asSequence())
            .maxOfOrNull { maxOf(it.changed.timeMs, it.sectionVersion.timeMs) } ?: Long.MIN_VALUE,
    )

    fun nextVersion(now: Long, author: String = device): Stamp {
        val last = lastVersion()
        if (last == Long.MAX_VALUE) throw SyncFailure(SyncError.INVALID_DATA)
        return Stamp(maxOf(now, last + 1), author).also { observeVersion(it.timeMs) }
    }

    internal fun observeVersion(timeMs: Long) { versionClock = maxOf(lastVersion(), timeMs) }
}

@Serializable
enum class SyncError {
    OFFLINE, AUTHORIZATION, QUOTA, TIMEOUT, INVALID_DATA, UPDATE_REQUIRED, PENDING_LIMIT,
    BOOTSTRAP_REQUIRED, GENERATION_CONFLICT, INITIAL_CHOICE_REQUIRED, STALE_CHOICE, STORAGE, TEMPORARY_FAILURE,
    HTTPS_REQUIRED,
}
open class SyncFailure(val reason: SyncError) : Exception(reason.name)

/** Dataset migration state of one route while a multi-provider switch moves its cloud storage
 *  (SYNC-MULTI 2026-12-10). In-memory only: the durable «migration pending» mark lives in the link. */
enum class MigrationState { PENDING, FAILED }

/** Registry is an allowlist. Unknown sections/actions remain opaque and are replayed after upgrade. */
fun interface Schema {
    fun supports(event: Event): Boolean
}
/** Pre-profile events have a reserved identity within each independent sync group. */
const val LEGACY_PROFILE_ID = "00000000-0000-4000-8000-000000000001"
const val DEVICE_SPEED_SECTION = "device-speed"

private val DEVICE_SPEED_KEY = Regex("^[0-9a-f]{32}$")

/** Validates the hashed per-TV fingerprint key of a `device-speed` register (32 lowercase hex chars). */
fun isDeviceSpeedKey(value: String): Boolean = DEVICE_SPEED_KEY.matches(value)

fun profileSection(id: String, section: String) = "p/$id/$section"

fun splitProfileSection(section: String): Pair<String, String>? {
    val parts = section.split('/')
    if (parts.size != 3 || parts[0] != "p" || !isProfileId(parts[1])) return null
    return parts[1] to parts[2]
}

private fun isProfileId(value: String): Boolean =
    runCatching { java.util.UUID.fromString(value).toString() == value }.getOrDefault(false)

internal fun Address.logical(): Address = when {
    section in SharedSchema.profileSections && section != "settings" ->
        copy(section = profileSection(LEGACY_PROFILE_ID, section))
    section == "settings" && entity in SharedSchema.profileSettings ->
        copy(section = profileSection(LEGACY_PROFILE_ID, section))
    else -> this
}

object SharedSchema : Schema {
    val profileSections = setOf("progress", "watched", "tracks", "favorites", "settings")
    val sections = profileSections + setOf("episodeFile", "profiles", DEVICE_SPEED_SECTION)
    val profileSettings = setOf("autopick.enabled", "autopick.quality", "autopick.voices", "autopick.voiceLanguage",
        "autopick.minSeeders", "autopick.allowHdr", "autopick.subtitles", "reco.useHistory", "reco.resetAt", "ui.language", "playback.nextEpisodeAutoPlay", "ui.posterWatchStatus")
    val settings = profileSettings - setOf("ui.language", "autopick.subtitles", "playback.nextEpisodeAutoPlay", "ui.posterWatchStatus") +
        setOf("ui.reducedMotion", "search.servers", "search.jacred.url", "search.jackett.url", "torrserver.url",
            "tmdb.proxyUrl", "tmdb.apiMode", "tmdb.imageMode", "tmdb.apiHost", "tmdb.imageHost", "tmdb.imageUrl",
            "sync.plasma.url", "sync.plasma.name")

    override fun supports(event: Event): Boolean {
        if (event.action !in setOf("put", "delete", "clear")) return false
        val (section, entity, field, source) = event.address
        val scoped = splitProfileSection(section)
        return when {
            scoped != null -> scoped.second in profileSections &&
                (scoped.second != "settings" || entity in profileSettings)
            section == "profiles" -> event.action != "clear" && isProfileId(entity) &&
                field.isEmpty() && source.isEmpty()
            section == DEVICE_SPEED_SECTION -> event.action != "clear" && isDeviceSpeedKey(entity) &&
                field.isEmpty() && source.isEmpty()
            section == "settings" && entity == "search.servers" -> field.isEmpty() && source.isEmpty()
            section == "settings" -> entity in settings
            else -> section in sections
        }
    }
}
