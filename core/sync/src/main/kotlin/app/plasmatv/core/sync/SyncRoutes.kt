package app.plasmatv.core.sync

/** The app registers factories by provider type. Route IDs identify individual connections. */
class SyncConnections(private val runtime: SyncRuntime,
    private val links: ProviderLinkStore, private val factories: Map<String, (String) -> SyncDestination>,
    private val enrollmentStallMs: Long = ENROLLMENT_STALL_MS) {
    val setupError get() = runtime.setupError
    val status get() = runtime.status
    /** Network availability as the runtime sees it (owner decision 2026-12-10, 8b). */
    val networkAvailable get() = runtime.networkAvailable
    /** Per-route dataset-migration state (SYNC-MULTI 2026-12-10): PENDING while another route's
     *  switch moves this storage, FAILED until an explicit retry. */
    val migration get() = runtime.migration
    fun open(type: String, routeId: String, destinationId: String): RouteConnection {
        val factory = factories[type] ?: throw SyncFailure(SyncError.UPDATE_REQUIRED)
        return RouteConnection(routeId, destinationId, factory(destinationId), runtime, links, enrollmentStallMs)
    }
    fun syncNow(routeId: String) = runtime.resumeRoute(routeId)
}

interface ProviderLinkStore {
    suspend fun read(providerId: String): String?
    suspend fun write(providerId: String, value: String)
    /** Commit the dataset and its enabled provider link in the same local transaction. */
    suspend fun transaction(block: suspend () -> Unit)
}
