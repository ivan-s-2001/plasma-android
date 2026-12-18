package app.plasmatv.core.sync

import kotlinx.serialization.Serializable

const val PROGRESS_PUBLICATION_MS = 180_000L

/** Stable values of a file-cloud publication. Generation belongs to packet transports. */
@Serializable
data class CloudRegister(val address: Address, val sectionVersion: Stamp, val changed: Stamp,
    val event: Event? = null, val opaque: Boolean = false) {
    val key get() = when {
        event == null -> CloudRegisterKey(Address(address.section, ""), "section")
        opaque -> CloudRegisterKey(Address("", event.id), "opaque")
        else -> CloudRegisterKey(address, "record")
    }

    val version get() = CloudRegisterVersion(sectionVersion,
        address.section == "profiles" && event?.action == "delete", changed)

    fun valid(): Boolean = when {
        !opaque && address.section.isBlank() -> false
        event == null -> !opaque && address == Address(address.section, "") &&
            sectionVersion == changed && changed.device.isNotBlank()
        event.id.isBlank() || changed.device.isBlank() -> false
        else -> event.generation.isEmpty() && event.sectionVersion == sectionVersion && event.changed == changed
    }
}

@Serializable
data class CloudRegisterKey(val address: Address, val kind: String)

@Serializable
data class CloudRegisterVersion(val section: Stamp, val deletedProfile: Boolean, val changed: Stamp) :
    Comparable<CloudRegisterVersion> {
    override fun compareTo(other: CloudRegisterVersion): Int =
        compareValuesBy(this, other, { it.section }, { it.deletedProfile }, { it.changed })
}

@Serializable
data class CloudRegisterCoverage(val key: CloudRegisterKey, val version: CloudRegisterVersion)

@Serializable
data class CloudWriterState(val reserved: Long = 0, val verified: Long = 0,
    val full: Long = 0, val fullId: String? = null, val coverage: List<CloudRegisterCoverage> = emptyList(),
    val fullCoverage: List<CloudRegisterCoverage> = emptyList()) {
    fun snapshotCoverage() = if (full == verified) coverage else fullCoverage
}

/** A route's transactions validate the current account and group before every access. */
interface CloudRegisterPort {
    suspend fun merge(records: Collection<CloudRegister>)
    suspend fun records(visible: Map<CloudRegisterKey, CloudRegister> = emptyMap()): List<CloudRegister>
    suspend fun writer(): CloudWriterState
    suspend fun reserve(expected: CloudWriterState, visibleNumber: Long = 0): Long
    suspend fun verify(expectedNumber: Long, state: CloudWriterState)
    suspend fun needsSnapshot(ready: List<CloudRegister>): Boolean = false
}

internal fun cloudRecord(event: Event, opaque: Boolean = false) = CloudRegister(
    event.address.logical(), event.sectionVersion, event.changed, event.copy(generation = ""), opaque,
)

internal fun cloudRegisters(sections: Map<String, Stamp>, records: Collection<Event>, pending: Collection<Event>) =
    buildList {
        sections.forEach { (section, stamp) ->
            if (stamp.device.isNotBlank()) add(CloudRegister(Address(section, "").logical(), stamp, stamp))
        }
        records.forEach { add(cloudRecord(it)) }
        pending.forEach { add(cloudRecord(it, opaque = true)) }
    }.groupBy { it.key }.values.map { versions -> versions.maxBy { it.version } }
