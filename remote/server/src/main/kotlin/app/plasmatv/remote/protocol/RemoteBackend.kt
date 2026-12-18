package app.plasmatv.remote.protocol

import kotlinx.coroutines.flow.Flow

/** Authenticated client identity supplied by transport, never by command arguments. */
data class ClientInfo(val clientId: String, val displayName: String)

/**
 * Protocol v1 boundary; implementations own resources and run work off the UI thread.
 * Cancellation propagates to the caller (never converted to INTERNAL); it does not roll
 * back an already committed action. Implementations check confirmation/profile revisions
 * and playback session IDs before side effects. The transport deduplicates normalized
 * command IDs per authenticated client for 10 minutes (including concurrent retries).
 * Unknown commands return UNSUPPORTED; feature decisions are left to implementations.
 * Backend events have no cursor. A51 owns epoch/sequence: one lock serializes stamping,
 * publication and returning a snapshot with the current cursor. [snapshot] is called
 * inside that lock, so it must not wait for event delivery. Position is coalesced
 * to at most 1 Hz before stamping. session.revoked is a per-client control message
 * with no epoch/sequence, never a backend event or a global sequence increment.
 * Backend owns operation status/resources; transport owns subscriptions and sessions.
 */
interface RemoteBackend {
    suspend fun snapshot(): BackendSnapshot
    suspend fun execute(command: Command, client: ClientInfo): CommandOutcome
    suspend fun operation(operationId: String, client: ClientInfo): Operation?
    val events: Flow<BackendEvent>
}
