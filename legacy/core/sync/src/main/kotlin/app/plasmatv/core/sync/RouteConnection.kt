package app.plasmatv.core.sync

import java.util.Base64
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Both this device and the destination hold user data: only the user decides which set replaces the other. */
class DatasetChoice internal constructor(val localDateMs: Long?, val cloudDateMs: Long?, val cloudExists: Boolean)

/** App-side enrollment for one persistent route and one provider-owned destination identity.
 * Access to the destination is the provider account itself; there are no dataset keys or device approvals
 * (owner decision 2026-11-23). The transport only receives the port produced after enrollment. */
class RouteConnection internal constructor(private val id: String, private val destinationId: String,
    private val destination: SyncDestination, private val runtime: SyncRuntime,
    private val links: ProviderLinkStore, private val stallMs: Long = ENROLLMENT_STALL_MS) {
    init { if (destination.apiVersion != 1) throw SyncFailure(SyncError.UPDATE_REQUIRED) }
    @Serializable private data class Link(val credential: String, val group: String, val enabled: Boolean,
        val pending: Pending? = null,
        /** No longer written or read: links saved by builds up to 2026-12-16 carry it, and the strict decoder must still accept them. */
        val binding: String? = null,
        /** Durable «migration pending» mark (SYNC-MULTI 2026-12-10): written in the SAME transaction
         *  as the dataset switch, cleared by [relink] when the storage lands; restore continues it. */
        val migratingTo: String? = null)
    @Serializable private data class Pending(val sourceGroup: String, val sourceGeneration: String, val generation: String,
        val digest: String, val replica: Boolean, val version: String?, val staged: String,
        val deferredRoutes: List<String>? = null, val rejected: Boolean = false)
    private class Preview(val choice: DatasetChoice, val local: Snapshot, val cut: RemoteCut?, val link: Link?)
    private var preview: Preview? = null
    private var compacted = false
    private var pendingCompact: RemoteCut? = null
    private val core get() = runtime.core
    /** Counted work of the running enrollment (blocks and packets), cleared when it ends. */
    val downloads = kotlinx.coroutines.flow.MutableStateFlow<TransferProgress?>(null)
    private val lastProgress = java.util.concurrent.atomic.AtomicLong(0)
    private suspend fun read() = links.read(id)?.let { syncJson.decodeFromString(Link.serializer(), it) }
    private suspend fun write(link: Link) = links.write(id, syncJson.encodeToString(Link.serializer(), link))

    /** Any saved link, including one the user paused. */
    suspend fun linked(): Boolean = read()?.credential == destinationId

    /** Counted progress of the current step; also proves liveness to the stall watchdog. */
    private suspend fun report(done: Int, total: Int?) {
        lastProgress.set(SyncTrace.now())
        downloads.value = TransferProgress(done, total)
        if (done % PROGRESS_LOG_STEP == 0) SyncTrace.event("download($id): $done of ${total ?: "?"}")
    }

    /** One route's enrollment. Routes of different providers never wait on each other (per-route gate).
     * The deadline is on PROGRESS, not on total time: a transfer that keeps completing objects may run
     * long, while a step that stops producing anything becomes [SyncError.TIMEOUT] within [stallMs].
     * The gate is released even on timeout or cancellation. */
    private suspend fun <T> enroll(step: String, block: suspend CoroutineScope.() -> T): T {
        val gate = runtime.routeGate(id)
        val began = SyncTrace.now()
        SyncTrace.event("enroll($id/$step): waiting for gate")
        try {
            withTimeout(stallMs) { gate.lock() }
        } catch (e: TimeoutCancellationException) {
            SyncTrace.event("enroll($id/$step): gate wait timed out after ${SyncTrace.now() - began} ms")
            throw SyncFailure(SyncError.TIMEOUT)
        }
        val acquired = SyncTrace.now()
        lastProgress.set(acquired)
        try {
            SyncTrace.event("enroll($id/$step): gate acquired after ${acquired - began} ms")
            try {
                return coroutineScope {
                    val watchdog = launch {
                        while (true) {
                            delay(minOf(STALL_CHECK_MS, stallMs))
                            if (SyncTrace.now() - lastProgress.get() >= stallMs) {
                                SyncTrace.event("enroll($id/$step): no progress for ${SyncTrace.now() - lastProgress.get()} ms")
                                throw SyncFailure(SyncError.TIMEOUT)
                            }
                        }
                    }
                    try { block() } finally { watchdog.cancel() }
                }
            } catch (e: TimeoutCancellationException) { throw SyncFailure(SyncError.TIMEOUT) }
        } finally {
            downloads.value = null
            SyncTrace.event("enroll($id/$step): gate released, held ${SyncTrace.now() - acquired} ms")
            gate.unlock()
        }
    }

    suspend fun restore(): Boolean = enroll("restore") { restoreLocked() }

    private suspend fun restoreLocked(): Boolean {
        val link = read() ?: run { SyncTrace.event("restore($id): no saved link"); return false }
        if (link.credential != destinationId) { SyncTrace.event("restore($id): saved link belongs to another credential"); return false }
        if (link.pending != null) {
            if (link.pending.rejected) throw SyncFailure(SyncError.GENERATION_CONFLICT)
            SyncTrace.event("restore($id): resuming pending publication")
            finish(link)
            if (link.pending.deferredRoutes != null) runtime.republishOthers(id, ::relink)
            return true
        }
        if (!link.enabled) { SyncTrace.event("restore($id): link paused"); return false }
        // SYNC-MULTI шаг 2: a dataset switch marked this route «migrating» before it crashed or was
        // killed — the transfer continues by itself, before any attach, so no worker window ever
        // exchanges the old storage against the new set (which would ask a question).
        if (link.migratingTo != null) {
            SyncTrace.event("restore($id): continuing migration to ${link.migratingTo}")
            try {
                runtime.migrateRoute(id, destination, destinationId, ::relink)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The mark stays: «Синхронизировать сейчас» retries; the route is not attached on a
                // failed storage, and an attach here could only exchange the stale set.
                SyncTrace.event("restore($id): migration failed (${e.javaClass.simpleName}), retry available")
            }
            return true
        }
        SyncTrace.event("restore($id): reattaching enabled link")
        attach(link, resume = false)
        return true
    }

    /** Connects without questions whenever the outcome is unambiguous. Returns a choice only when both
     * this device and the destination hold user data from different datasets. */
    suspend fun connect(retryRejected: Boolean = true): DatasetChoice? {
        val choice = enroll("connect") { connectLocked(retryRejected) }
        deferCompaction()
        return choice
    }

    private suspend fun connectLocked(retryRejected: Boolean): DatasetChoice? {
        val p = previewLocked(retryRejected)
        val local = p.local
        val cut = p.cut
        val linked = destination.fileGroups && p.link?.credential == destinationId && p.link.enabled
        return when {
            linked && p.link?.migratingTo == local.group -> {
                runtime.migrateRoute(id, destination, destinationId, ::relink)
                null
            }
            linked && cut == null -> throw SyncFailure(SyncError.TEMPORARY_FAILURE)
            cut == null -> { confirmLocked(p.choice, useRemote = false); null }
            // Same dataset (re-login, re-enable): resume without replacing anything; the exchange reconciles.
            canResume(local, cut) -> {
                resumeLocked(p); null
            }
            // A linked file route needs consent even when this TV's dataset is empty.
            linked -> p.choice
            // An empty TV silently takes the cloud set as-is: no fold, no upload, no question.
            !hasUserData(local) -> { installLocked(p); null }
            // A cloud holding imported defaults only is quietly replaced by this TV's data.
            !cut.cloudHasUserData -> { confirmLocked(p.choice, useRemote = false); null }
            else -> p.choice
        }
    }

    private fun canResume(local: Snapshot, cut: RemoteCut) = local.group == cut.group &&
        (destination.fileGroups || local.generation == cut.generation || local.generation in cut.ancestors)

    /** Answers an 8b question against a fresh cut of its group. A different head requires new
     * consent, even when this route could otherwise connect or finish an earlier publication. */
    suspend fun answerGroup(group: String, useRemote: Boolean) {
        switching {
            enroll("answerGroup") {
                val cut = destination.inspect()?.takeIf { it.group == group }
                    ?: throw SyncFailure(SyncError.STALE_CHOICE)
                val link = read()
                val pending = link?.pending
                if (!useRemote && link?.credential == destinationId && pending != null && pending.version == cut.version) {
                    finish(link)
                    runtime.republishOthers(id, ::relink)
                    return@enroll
                }
                val p = compare(cut, link)
                if (canResume(p.local, cut)) resumeLocked(p) else confirmLocked(p.choice, useRemote)
            }
        }
        deferCompaction()
    }

    /** Silent cloud-wins for a TV without user data: download once, join the cloud group, link. */
    private suspend fun installLocked(p: Preview) {
        val cut = requireNotNull(p.cut)
        val remote = loadCut(destination, cut, ::report)
        val link = Link(destinationId, remote.group, true)
        withContext(NonCancellable) {
            links.transaction {
                if (read() != p.link) throw SyncFailure(SyncError.STALE_CHOICE)
                if (p.local.group == remote.group) core.replaceLocal(remote, p.local) else core.joinRemoteGroup(remote, p.local)
                core.recordDestination(id, destinationId, link.group)
                write(link)
            }
            attach(link)
        }
    }

    /** Explicit comparison: always yields a choice, e.g. to republish this TV's data over the destination. */
    suspend fun preview(): DatasetChoice = enroll("preview") { previewLocked().choice }

    /** Owner decision 2026-12-10 (8b): the group of the compared remote head — the new group several
      *  clouds of one set change may share, so the root modal gives one answer per group. Null when
      *  nothing is compared or the cloud holds no data. Read-only; the preview slot stays the route's. */
    fun previewedGroup(): String? = preview?.cut?.group

    private suspend fun previewLocked(retryRejected: Boolean = true): Preview {
        preview = null
        val link = read()
        if (link?.credential == destinationId && link.pending != null) {
            if (link.pending.rejected && !retryRejected) throw SyncFailure(SyncError.GENERATION_CONFLICT)
            SyncTrace.event("connect($id): finishing pending publication")
            val finished = try { finish(link); true } catch (e: SyncFailure) {
                // An explicit new comparison can resolve a changed remote revision or local generation.
                if (e.reason != SyncError.STALE_CHOICE &&
                    !(destination.fileGroups && e.reason == SyncError.GENERATION_CONFLICT)) throw e
                false
            }
            // REV-SYNC P1-4: a retry of the failed switch must also move the OTHER routes — the
            // original confirmLocked branch never ran once the 409 interrupted finish before
            // republishOthers, leaving the neighbor PENDING until a restart. The retry finishes the
            // intent here, so the background migrations continue in this process.
            if (finished) runtime.republishOthers(id) { routeId, newGroup -> relink(routeId, newGroup) }
        }
        val saved = read()
        val inspectStarted = SyncTrace.now()
        val cut = destination.inspect()
        SyncTrace.event("connect($id): destination inspected in ${SyncTrace.now() - inspectStarted} ms" +
            " (cut=${if (cut == null) "empty" else "present"}, packets=${cut?.packetCount ?: 0})")
        return compare(cut, saved)
    }

    private suspend fun compare(cut: RemoteCut?, saved: Link?): Preview {
        val local = core.snapshot()
        // The question is metadata-only (owner decision 2026-12-08): no content is downloaded before
        // the user answers, and «keep this TV's data» never reads the remote journal at all.
        val choice = DatasetChoice(lastChange(local), cut?.packedAtMs?.takeIf { it > 0 }, cut != null)
        SyncTrace.event("connect($id): compared metadata (cloudDate=${choice.cloudDateMs ?: 0}," +
            " cloudHasUserData=${cut?.cloudHasUserData ?: false}, packets=${cut?.packetCount ?: 0})")
        return Preview(choice, local, cut, saved).also { preview = it }
    }

    private fun checked(choice: DatasetChoice) = preview?.takeIf { it.choice === choice }
        ?: throw SyncFailure(SyncError.STALE_CHOICE)

    suspend fun confirm(choice: DatasetChoice, useRemote: Boolean) {
        switching { enroll("confirm") { confirmLocked(choice, useRemote) } }
        deferCompaction()
    }

    private suspend fun switching(block: suspend () -> Unit) {
        // One dataset switch at a time across ALL providers (SYNC-MULTI 2026-12-10): a second
        // confirm during a switch is refused at once and touches no history. The fold stays
        // outside the switch lock — a fold inside a held lock once produced a deadlock.
        if (!runtime.tryEnterSwitch()) {
            SyncTrace.event("confirm($id): refused, a dataset switch is running")
            throw SyncFailure(SyncError.STALE_CHOICE)
        }
        try {
            block()
        } finally {
            runtime.exitSwitch()
        }
    }

    /** Retries a migration that failed or was interrupted (SYNC-MULTI 2026-12-10): the durable mark
     *  is on the link, the transfer is idempotent, and a completed migration is a no-op. */
    /** Owner decision 2026-12-10 (variant C): a FOREIGN-group head is accepted SILENTLY — without a
      *  question — when this TV's generation is proven to be in the head's chain and nothing is
      *  unsent to THIS route: the cloud set is taken through the standard remote-win path (confirm
      *  useRemote). The unsent check is PER-ROUTE (owner decision 2026-12-10, 8b): an event confirmed
      *  only by another cloud was not sent here and counts as unsent for this route, so the silent
      *  acceptance is refused and the route waits for the user (8b modal). Unsent changes or an
      *  unproven origin leave the route waiting; the replacement is NOT applied until the answer.
      *  The check and the replacement stay atomic: a local write in between fails the replacement's
      *  expected-snapshot comparison ([SyncError.STALE_CHOICE]), so nothing is erased without an answer.
      *  Returns whether the silent acceptance ran. */
    suspend fun acceptForeignGroupIfProven(): Boolean {
        if (destination.fileGroups) return false
        val p = previewLocked(retryRejected = false)
        val cut = p.cut ?: return false
        val local = core.snapshot()
        val foreign = cut.group != local.group
        val proven = local.generation in cut.ancestors
        val unsent = core.hasUnsentTo("$id/out")
        if (!foreign || !proven || unsent) {
            SyncTrace.event("acceptForeignGroup($id): not silent (foreign=$foreign, proven=$proven, unsent=$unsent)")
            return false
        }
        SyncTrace.event("acceptForeignGroup($id): proven descendant with nothing unsent, accepting silently")
        return try {
            confirm(p.choice, useRemote = true)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: SyncFailure) {
            // A switch is already running or the choice went stale: leave the route waiting for the user.
            false
        }
    }

    suspend fun retryMigration() {
        val link = read() ?: return
        if (link.migratingTo == null) { SyncTrace.event("retryMigration($id): nothing pending"); return }
        enroll("retryMigration") {
            SyncTrace.event("retryMigration($id): retrying migration to ${link.migratingTo}")
            runtime.migrateRoute(id, destination, destinationId, ::relink)
        }
    }

    private suspend fun resumeLocked(p: Preview) {
        val cut = requireNotNull(p.cut)
        preview = null
        val link = Link(destinationId, cut.group, true)
        withContext(NonCancellable) {
            links.transaction {
                if (read() != p.link) throw SyncFailure(SyncError.STALE_CHOICE)
                core.recordDestination(id, destinationId, link.group)
                write(link)
            }
            attach(link)
        }
        compactJournal(cut)
    }

    private suspend fun confirmLocked(choice: DatasetChoice, useRemote: Boolean) {
        val p = checked(choice)
        if (core.snapshot().copy(packedAtMs = p.local.packedAtMs) != p.local || read() != p.link || destination.inspect() != p.cut)
            throw SyncFailure(SyncError.STALE_CHOICE)
        preview = null
        val cut = p.cut
        val group = cut?.group ?: p.local.group
        if (useRemote) {
            // Owner pipeline 2026-12-08: download the chosen set once, fold it into a fresh
            // generation, upload and only then swap the local history and the link in one
            // transaction. Any failure before the swap leaves this TV exactly as it was.
            val cloud = requireNotNull(cut)
            if (destination.fileGroups && cloud.group == p.local.group) {
                resumeLocked(p)
                return
            }
            val downloadStarted = SyncTrace.now()
            val remote = loadCut(destination, cloud, ::report)
            if (destination.fileGroups && destination.inspect()?.version != cloud.version)
                throw SyncFailure(SyncError.STALE_CHOICE)
            SyncTrace.event("confirm($id): chosen set downloaded in ${SyncTrace.now() - downloadStarted} ms" +
                " (records=${remote.records.size}, packets=${cloud.packetCount ?: 0})")
            val selected = if (destination.fileGroups) remote else {
                val generation = UUID.randomUUID().toString()
                val folded = remote.copy(generation = generation, parent = remote.generation,
                    records = remote.records.map { it.copy(generation = generation) },
                    unapplied = remote.unapplied.map { it.copy(generation = generation) })
                val stageStarted = SyncTrace.now()
                val staged = destination.stage(Publication(folded), ::report)
                destination.commit(cloud.version, staged)
                destination.compacted(requireNotNull(destination.inspect()))
                SyncTrace.event("confirm($id): folded generation uploaded in ${SyncTrace.now() - stageStarted} ms")
                folded
            }
            val link = Link(destinationId, group, true)
            // SYNC-MULTI шаг 2: остановите остальные воркеры до изменения группы — их следующий проход
            // не должен сравнивать старое хранилище с новым набором (это задало бы вопрос), а
            // устойчивая отметка «перевод ожидается» идёт в той же транзакции, что и замена.
            val held = runtime.holdOthers(id)
            try {
                withContext(NonCancellable) {
                    links.transaction {
                        if (read() != p.link) throw SyncFailure(SyncError.STALE_CHOICE)
                        core.switchGroup(selected, p.local, id, destinationId)
                        write(link)
                        held.forEach { markMigration(it, selected.group) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                runtime.releaseOthers(id) // замена не состоялась: остальные возвращаются на неизменный набор
                throw e
            }
            withContext(NonCancellable) { attach(link) }
            SyncTrace.event("confirm($id): local history and link switched to generation ${selected.generation}")
            runtime.republishOthers(id) { routeId, newGroup -> relink(routeId, newGroup) }
        } else {
            // «Keep this TV's data»: a fresh generation from the local set, without reading the
            // remote journal; the upload happens before the history swap, as above.
            val replica = (cut == null || !cut.cloudHasUserData) &&
                (destination.fileGroups || core.hasDestination(p.local.group))
            // Owner decision 2026-12-10 (variant C): «leave this TV's data» against a NON-EMPTY cloud is
            // a switch to a NEW GROUP — the local group when the cloud holds another one, a fresh UUID
            // when it already holds this TV's group. An empty cloud / replica / defaults-only cloud keep
            // the current behaviour. The parent is chosen BEFORE serialization: the snapshot and the head
            // record must carry the same parent ([loadCut] checks); the new-root vs descendant difference
            // lives in the provider ([SyncDestination.switchParent]), never in the runtime.
            val switch = cut != null && cut.cloudHasUserData
            val targetGroup = when {
                destination.fileGroups && switch -> UUID.randomUUID().toString()
                destination.fileGroups -> p.local.group
                !switch -> group
                cut.group == p.local.group -> UUID.randomUUID().toString()
                else -> p.local.group
            }
            val selected = if (replica) p.local.copy(parent = null) else {
                val generation = UUID.randomUUID().toString()
                p.local.copy(group = targetGroup, generation = generation,
                    parent = if (switch) destination.switchParent(cut) else cut?.generation,
                    records = p.local.records.map { it.copy(generation = generation) },
                    unapplied = p.local.unapplied.map { it.copy(generation = generation) })
            }
            val stageStarted = SyncTrace.now()
            val staged = destination.stage(Publication(selected), ::report)
            SyncTrace.event("confirm($id): publication staged in ${SyncTrace.now() - stageStarted} ms")
            // Plasma Sync can reject a new group. Remember the neighbors durably, holding them only
            // once the new server head has been verified, immediately before changing the local set.
            val deferredRoutes = if (id == "plasma-sync" && switch && targetGroup != group)
                runtime.otherRoutes(id) else null
            val intent = Link(destinationId, targetGroup, false,
                pending = Pending(p.local.group, p.local.generation,
                    selected.generation, digest(selected), replica, cut?.version, staged, deferredRoutes))
            // SYNC-MULTI шаг 2: остановите остальные маршруты и пометьте перевод в той же транзакции,
            // что и намерение, чтобы перезапуск всегда продолжал перенос.
            val held = if (deferredRoutes == null) runtime.holdOthers(id) else emptyList()
            try {
                links.transaction {
                    if (read() != p.link || core.datasetIdentity() != (p.local.group to p.local.generation))
                        throw SyncFailure(SyncError.STALE_CHOICE)
                    write(intent)
                    held.forEach { markMigration(it, selected.group) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (held.isNotEmpty()) runtime.releaseOthers(id)
                throw e
            }
            finish(intent, selected)
            // The superseded generation of «keep this TV's data» is removed as well (owner pipeline);
            // an empty storage has nothing to prune.
            if (cut != null && !destination.fileGroups) destination.compacted(requireNotNull(destination.inspect()))
            runtime.republishOthers(id) { routeId, newGroup -> relink(routeId, newGroup) }
        }
    }

    /** Rewrites another route's link to the new dataset group. The link format is private to this
     * class by design: all writes stay here. */
    private suspend fun relink(routeId: String, group: String) {
        val raw = links.read(routeId) ?: return
        val link = syncJson.decodeFromString(Link.serializer(), raw)
        links.write(routeId, syncJson.encodeToString(Link.serializer(), link.copy(group = group, migratingTo = null)))
    }

    /** Marks another route's link «migrating to [group]» WITHOUT touching its group: the storage
      * still serves the old set until [SyncRuntime.migrateRoute] lands the new one. Written in the
      * same transaction as the switch, so a restart always knows the transfer is pending. */
    private suspend fun markMigration(routeId: String, group: String) {
        val raw = links.read(routeId) ?: return
        val link = syncJson.decodeFromString(Link.serializer(), raw)
        if (link.migratingTo == group) return
        links.write(routeId, syncJson.encodeToString(Link.serializer(), link.copy(migratingTo = group)))
    }

    /** A generation switch folds the whole journal into one fresh snapshot: the new generation's
     * packet namespace starts empty, the storage removes the superseded generation, and the cloud
     * object count stays bounded (owner decision 2026-12-08, P1-2 REV-sync-state). Deferred past
     * the enrollment gate — the runtime's fold takes the same gate. */
    private suspend fun compactJournal(cut: RemoteCut?) {
        if (destination.fileGroups) return
        if (compacted || (cut?.packetCount ?: 0) < JOURNAL_CAP) return
        compacted = true
        pendingCompact = cut
    }

    private suspend fun deferCompaction() {
        val cut = pendingCompact ?: return
        pendingCompact = null
        runtime.compactRoute(id)
    }

    private fun digest(snapshot: Snapshot): String {
        val bytes = syncJson.encodeToString(Snapshot.serializer(), snapshot).toByteArray()
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    private suspend fun finish(link: Link, prepared: Snapshot? = null) {
        val intent = requireNotNull(link.pending)
        if (core.datasetIdentity() != (intent.sourceGroup to intent.sourceGeneration)) throw SyncFailure(SyncError.STALE_CHOICE)
        runtime.detach(id)
        val commitStarted = SyncTrace.now()
        try {
            destination.commit(intent.version, intent.staged)
        } catch (e: SyncFailure) {
            if (id == "plasma-sync" && e.reason == SyncError.GENERATION_CONFLICT) {
                withContext(NonCancellable) {
                    links.transaction {
                        if (read() != link) throw SyncFailure(SyncError.STALE_CHOICE)
                        write(link.copy(pending = intent.copy(rejected = true)))
                    }
                    if (intent.deferredRoutes == null) releaseRejectedMigrations(link.group)
                }
            }
            throw e
        }
        SyncTrace.event("finish($id): committed in ${SyncTrace.now() - commitStarted} ms")
        val cut = destination.inspect() ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
        if (cut.publication != intent.staged || cut.group != link.group || cut.generation != intent.generation)
            throw SyncFailure(SyncError.GENERATION_CONFLICT)
        // On restart recover the exact receipt (including covered IDs) from the published snapshot blocks.
        val selected = prepared ?: loadSnapshot(destination, cut)
        if (prepared == null && digest(selected) != intent.digest) throw SyncFailure(SyncError.INVALID_DATA)
        val active = link.copy(enabled = true, pending = null)
        withContext(NonCancellable) {
            if (intent.replica) {
                // The durable intent survives a crash between these idempotent steps.
                if (read() != link) throw SyncFailure(SyncError.STALE_CHOICE)
                core.recordDestination(id, destinationId, active.group)
                if (!destination.fileGroups)
                    core.acknowledge("$id/out", intent.sourceGeneration, Receipt(selected.coveredIds))
            }
            val deferred = intent.deferredRoutes
            val held = if (deferred != null) runtime.holdOthers(id) else emptyList()
            try {
                links.transaction {
                    if (read() != link) throw SyncFailure(SyncError.STALE_CHOICE)
                    if (!intent.replica) {
                        core.commitPublication(selected, intent.sourceGroup, intent.sourceGeneration)
                        core.recordDestination(id, destinationId, active.group)
                    }
                    write(active)
                    (deferred.orEmpty() + held).distinct().forEach { route ->
                        if (readRoute(route)?.enabled == true) markMigration(route, active.group)
                    }
                }
            } catch (e: Throwable) {
                if (held.isNotEmpty()) runtime.releaseOthers(id)
                throw e
            }
            attach(active)
        }
    }

    /** A pending intent written before neighbor holds were deferred could already have them paused. */
    private suspend fun releaseRejectedMigrations(group: String) {
        val released = runtime.otherRoutes(id).filter { readRoute(it)?.migratingTo == group }
        links.transaction {
            for (route in released) {
                val saved = readRoute(route) ?: continue
                if (saved.migratingTo == group)
                    links.write(route, syncJson.encodeToString(Link.serializer(), saved.copy(migratingTo = null)))
            }
        }
        runtime.releaseRoutes(released)
    }

    private suspend fun readRoute(route: String): Link? =
        links.read(route)?.let { syncJson.decodeFromString(Link.serializer(), it) }

    suspend fun pause() = enroll("pause") {
        if (read()?.credential != destinationId) return@enroll
        runtime.detach(id)
        links.transaction {
            val link = read()
            if (link?.credential == destinationId) write(link.copy(enabled = false, pending = null))
        }
        preview = null
    }

    private suspend fun attach(link: Link, resume: Boolean = true) {
        runtime.attachDestination(id, destinationId, destination, link.group, resume)
    }

    private fun lastChange(snapshot: Snapshot): Long? =
        ((snapshot.records + snapshot.unapplied).asSequence().map { it.changed.timeMs } +
            snapshot.sections.values.asSequence().map { it.timeMs }).filter { it > 0 }.maxOrNull()

    /** Owner decision 2026-12-10: a TV is empty when it holds only what onboarding wrote — device
     *  defaults (settings), at most one profile and its settings. Such a TV takes the cloud set
     *  without a question. A register, a second profile or any other action is user data. */
    private fun hasUserData(snapshot: Snapshot): Boolean {
        if (snapshot.unapplied.isNotEmpty()) return true
        var profiles = 0
        for (record in snapshot.records) {
            if (record.action != "put") return true
            val section = record.address.section
            when {
                section == "profiles" -> if (++profiles > 1) return true
                section == "settings" -> Unit
                splitProfileSection(section)?.second == "settings" -> Unit
                else -> return true
            }
        }
        return false
    }
}

/** Stall limit of one enrollment: a step that produces nothing for this long (no completed block,
 * packet, listing or upload) becomes [SyncError.TIMEOUT] — while a transfer that keeps completing
 * objects may run arbitrarily long. Chosen above the worst silent single-call chain of the shared
 * client (60 s callTimeout × token refresh × retry). */
const val ENROLLMENT_STALL_MS = 240_000L

private const val STALL_CHECK_MS = 5_000L
private const val PROGRESS_LOG_STEP = 250
