package app.plasmatv.core.sync

/** Immutable events and sparse route receipts accessed within the owning SyncStore transaction. */
interface SyncEventLog {
    fun contains(id: String): Boolean
    fun containsAll(ids: Set<String>): Boolean = ids.all(::contains)
    fun event(id: String): Event?
    fun applied(id: String): Boolean
    fun append(event: Event)
    fun markApplied(id: String)
    fun discard(id: String)
    fun discardCovered(ids: Set<String>)
    fun hasAtLeastEvents(count: Int): Boolean
    fun acknowledge(route: String, receipt: Receipt)
    fun forgetRoute(route: String)
    fun forOutgoing(route: String, deferredCount: Int, consume: (Event) -> Boolean)
    fun coveredIds(byteBudget: Long = MAX_SNAPSHOT_BYTES.toLong()): Set<String>
    fun journalAfter(covered: Set<String>): List<Event>
    fun reset(covered: Set<String>, unapplied: Set<String>)
    /** Owner decision 2026-12-10: whether the journal holds an event with a body that no route
     *  received yet — changes a dataset replacement would delete without trace. */
    fun hasUnsent(): Boolean
    /** Owner decision 2026-12-10 (variant C): the journal events THIS route has not received —
     *  the carry of a fold. An event acked by another route was never sent here and travels; an
     *  event acked here is already in the cloud and must not be re-sent (the fold cut drops
     *  tombstones and stale progress, so re-sending covered history would loop and resurrect). */
    fun journalNotAckedTo(route: String): List<Event>
}

internal class InMemorySyncEventLog(private val state: SyncState) : SyncEventLog {
    override fun contains(id: String) = id in state.seen
    override fun event(id: String) = state.journal[id]
    override fun applied(id: String) = id in state.applied
    override fun append(event: Event) {
        state.seen += event.id
        state.journal[event.id] = event
    }
    override fun markApplied(id: String) { state.applied += id }
    override fun discard(id: String) {
        state.seen.remove(id)
        state.journal.remove(id)
        state.applied.remove(id)
    }
    override fun discardCovered(ids: Set<String>) {
        ids.forEach(::discard)
        state.receipts.replaceAll { _, receipt -> Receipt(receipt.received - ids, receipt.applied - ids) }
    }
    override fun hasAtLeastEvents(count: Int) = state.journal.size >= count
    override fun acknowledge(route: String, receipt: Receipt) {
        val old = state.receipts[route] ?: Receipt()
        state.receipts[route] = Receipt(old.received + receipt.received, old.applied + receipt.applied)
    }
    override fun forgetRoute(route: String) { state.receipts.remove(route) }
    override fun forOutgoing(route: String, deferredCount: Int, consume: (Event) -> Boolean) {
        val ack = state.receipts[route]?.received.orEmpty()
        for (event in state.journal.values) if (event.id !in ack && !consume(event)) return
    }
    override fun coveredIds(byteBudget: Long) = state.seen.toSet()
    override fun journalAfter(covered: Set<String>) = state.journal.values.filter { it.id !in covered }
    override fun reset(covered: Set<String>, unapplied: Set<String>) {
        state.journal.clear()
        state.seen.clear()
        state.seen.addAll(covered)
        state.applied.clear()
        state.applied.addAll(covered - unapplied)
        state.receipts.clear()
    }
    override fun hasUnsent(): Boolean =
        state.journal.values.any { event -> state.receipts.values.none { event.id in it.received } }
    override fun journalNotAckedTo(route: String): List<Event> {
        val ack = state.receipts[route]?.received.orEmpty()
        return state.journal.values.filter { it.id !in ack }
    }
}
