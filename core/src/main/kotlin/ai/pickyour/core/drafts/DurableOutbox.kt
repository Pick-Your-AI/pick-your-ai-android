package ai.pickyour.core.drafts

import ai.pickyour.core.contracts.FrozenBuildDecoding
import ai.pickyour.core.contracts.FrozenBuildSnapshotDecoder
import java.math.BigInteger
import java.util.UUID

/**
 * Durable outbox for a possible remote write path. PROVISIONAL and DISABLED by default: with the default
 * mode every operation answers Disabled and the store is not touched. Nothing here networks; a transport
 * (not built) would take a [Delivery], send it and report an [OutboxResponse].
 *
 * Check order for [enqueue]: mode, local revision, kind and expected revision, payload size, payload
 * decoding, build identity, candidate revision, then storage (existing operation, per-build chain,
 * record capacity, key, then room: the snapshot size under the ceiling minus [OutboxLimits.ACK_MARGIN_BYTES],
 * and the store's own room, see below). Every state change is stored before it is reported; a storage failure
 * is never reported as success, and an uncertain write is re-read once and then retried as the SAME operation.
 *
 * Room for new work is kept apart from room to finish old work: a new record is admitted only while the store
 * can still take its own write plus one markAttempt and one resolving write for every pending record, the new
 * one included. apply never checks capacity. markAttempt does: a first attempt always fits the reserve, but a
 * retry that would spend the room needed to resolve the other unresolved records is refused with
 * NO_ROOM_TO_FINISH before anything is written. [OutboxStore.capacity] is advisory (another writer may use the
 * room first); the store's own refusal stays the hard stop, and then markAttempt and apply answer
 * StorageFailed / Unpersisted with LIMIT_EXCEEDED, the record stays pending and nothing is discarded.
 */
class DurableOutbox internal constructor(
    private val store: OutboxStore,
    private val mode: RemoteWrites,
    private val keys: () -> String,
    private val snapshotCeiling: Int,
) {
    constructor(store: OutboxStore, mode: RemoteWrites = RemoteWrites.DISABLED) :
        this(store, mode, { "op-" + UUID.randomUUID() }, OutboxLimits.MAX_SNAPSHOT_BYTES)

    /** A fixed key supplier, for tests only. */
    internal constructor(store: OutboxStore, mode: RemoteWrites, keys: () -> String) :
        this(store, mode, keys, OutboxLimits.MAX_SNAPSHOT_BYTES)

    private val decoder = FrozenBuildSnapshotDecoder()

    fun enqueue(request: EnqueueRequest): Enqueue {
        if (mode == RemoteWrites.DISABLED) return Enqueue.Disabled
        validate(request)?.let { return Enqueue.Invalid(it) }
        val candidate = request.candidate
        val sha = sha256Hex(candidate)
        for (round in 1..MAX_ROUNDS) {
            val loaded = when (val read = store.read()) {
                is OutboxRead.Failed -> return Enqueue.StorageFailed(read.reason)
                is OutboxRead.Loaded -> read
            }
            val snapshot = loaded.snapshot
            snapshot.records.firstOrNull { same(it, request, sha) }?.let { return Enqueue.Existing(it) }
            if (OutboxReconciler.head(snapshot, request.buildId)?.state == OutboxState.CONFLICT) {
                return Enqueue.Invalid(EnqueueRefusal.BLOCKED_BY_CONFLICT)
            }
            val predecessor = snapshot.records.lastOrNull { it.buildId == request.buildId }
            if (predecessor != null) {
                if (request.expectedServerRevision != predecessor.expectedServerRevision + 1) {
                    return Enqueue.Invalid(EnqueueRefusal.EXPECTED_NOT_CONSECUTIVE)
                }
                if (request.localRevision <= predecessor.localRevision) {
                    return Enqueue.Invalid(EnqueueRefusal.LOCAL_REVISION_NOT_MONOTONIC)
                }
            }
            val room = makeRoom(snapshot.records) ?: return Enqueue.Invalid(EnqueueRefusal.LIMIT_EXCEEDED)
            val key = keys()
            if (key.isEmpty() || key.length > OutboxLimits.MAX_KEY_LENGTH) return Enqueue.Invalid(EnqueueRefusal.BAD_KEY)
            if (snapshot.records.any { it.operationId == key }) return Enqueue.Invalid(EnqueueRefusal.KEY_COLLISION)
            val record = OutboxRecord(key, request.buildId, request.kind, request.localRevision, request.expectedServerRevision,
                candidate, sha, OutboxState.PENDING, 0, AttemptStatus.NOT_ATTEMPTED, null, null, null, null)
            val next = OutboxSnapshot(room + record, snapshot.nextReceiptSeq)
            roomRefusal(next)?.let { return it }
            when (val written = store.write(loaded.version, next)) {
                is OutboxWrite.Written -> return Enqueue.Queued(record)
                OutboxWrite.Conflict -> continue
                is OutboxWrite.Failed -> return Enqueue.StorageFailed(written.reason)
                is OutboxWrite.Uncertain -> return settle(request, sha)
            }
        }
        return Enqueue.StorageFailed(OutboxStorageFailure.BUSY)
    }

    /**
     * Refuses a snapshot that would leave no room to finish the work already held. The size check keeps the
     * resolving writes under the snapshot ceiling; the capacity check keeps them inside the store's budget.
     */
    private fun roomRefusal(next: OutboxSnapshot): Enqueue? {
        val size = OutboxEnvelope.encode(next, Int.MAX_VALUE).size
        if (size > snapshotCeiling - OutboxLimits.ACK_MARGIN_BYTES) return Enqueue.Invalid(EnqueueRefusal.LIMIT_EXCEEDED)
        return when (val capacity = store.capacity()) {
            OutboxCapacity.Unbounded -> null
            is OutboxCapacity.Failed -> Enqueue.StorageFailed(capacity.reason)
            is OutboxCapacity.Free -> {
                // This write, then one markAttempt and one resolving write for each pending record.
                val needed = 1L + 2L * unresolved(next.records).size
                if (capacity.writes < needed || capacity.bytes < needed * (size + OutboxLimits.ACK_MARGIN_BYTES)) {
                    Enqueue.Invalid(EnqueueRefusal.STORE_FULL)
                } else null
            }
        }
    }

    /** After an uncertain write: read once. Found means visible, not known durable; not found means nothing was stored. */
    private fun settle(request: EnqueueRequest, sha: String): Enqueue {
        val read = store.read() as? OutboxRead.Loaded ?: return Enqueue.Uncertain
        return if (read.snapshot.records.any { same(it, request, sha) }) Enqueue.Uncertain else Enqueue.NotStored
    }

    /** Read only: the record that may be sent now for this build, if any. */
    fun nextDeliverable(buildId: String): NextDelivery {
        if (mode == RemoteWrites.DISABLED) return NextDelivery.Disabled
        return when (val read = store.read()) {
            is OutboxRead.Failed -> NextDelivery.StorageFailed(read.reason)
            is OutboxRead.Loaded -> OutboxReconciler.deliverable(read.snapshot, buildId)?.let { NextDelivery.Ready(it) }
                ?: NextDelivery.NoneReady
        }
    }

    /** Stores the attempt, then hands out the delivery. The key in it is the stored key. */
    fun markAttempt(operationId: String): Attempt {
        if (mode == RemoteWrites.DISABLED) return Attempt.Disabled
        for (round in 1..MAX_ROUNDS) {
            val loaded = when (val read = store.read()) {
                is OutboxRead.Failed -> return Attempt.StorageFailed(read.reason)
                is OutboxRead.Loaded -> read
            }
            val snapshot = loaded.snapshot
            val index = snapshot.records.indexOfFirst { it.operationId == operationId }
            if (index < 0) return Attempt.Refused(NotDeliverable.UNKNOWN_OPERATION)
            val record = snapshot.records[index]
            if (record.state != OutboxState.PENDING) return Attempt.Refused(NotDeliverable.ALREADY_RESOLVED)
            val head = OutboxReconciler.head(snapshot, record.buildId)
            if (head?.operationId != record.operationId) {
                return Attempt.Refused(if (head?.state == OutboxState.CONFLICT) NotDeliverable.BLOCKED_BY_CONFLICT else NotDeliverable.NOT_AT_HEAD)
            }
            val updated = record.copy(attempts = if (record.attempts == Int.MAX_VALUE) record.attempts else record.attempts + 1,
                attemptStatus = AttemptStatus.SENT_UNCERTAIN)
            val records = snapshot.records.toMutableList()
            records[index] = updated
            val delivery = Delivery(record.operationId, record.buildId, record.kind, record.expectedServerRevision, record.payload, updated.attempts)
            val next = OutboxSnapshot(records, snapshot.nextReceiptSeq)
            when (val room = attemptRoom(next)) {
                is AttemptRoom.Failed -> return Attempt.StorageFailed(room.reason)
                AttemptRoom.Short -> return Attempt.Refused(NotDeliverable.NO_ROOM_TO_FINISH)
                AttemptRoom.Enough -> Unit
            }
            when (val written = store.write(loaded.version, next)) {
                is OutboxWrite.Written -> return Attempt.Marked(delivery)
                OutboxWrite.Conflict -> continue
                is OutboxWrite.Failed -> return Attempt.StorageFailed(written.reason)
                is OutboxWrite.Uncertain -> return Attempt.Uncertain
            }
        }
        return Attempt.StorageFailed(OutboxStorageFailure.BUSY)
    }

    /** Pending records that can still be sent: a record behind its build's conflict never is, so it needs no room. */
    private fun unresolved(records: List<OutboxRecord>): List<OutboxRecord> {
        val held = records.filter { it.state == OutboxState.CONFLICT }.map { it.buildId }.toSet()
        return records.filter { it.state == OutboxState.PENDING && it.buildId !in held }
    }

    private sealed interface AttemptRoom {
        data object Enough : AttemptRoom
        data object Short : AttemptRoom
        class Failed(val reason: OutboxStorageFailure) : AttemptRoom
    }

    /**
     * An attempt is handed out only if the room left after it still covers every pending record: a resolving
     * write for each, and a markAttempt for each one not yet attempted. A first attempt always fits, because its
     * enqueue reserved that room; a retry fits only from room beyond the reserve.
     */
    private fun attemptRoom(next: OutboxSnapshot): AttemptRoom {
        val size = OutboxEnvelope.encode(next, Int.MAX_VALUE).size
        return when (val capacity = store.capacity()) {
            OutboxCapacity.Unbounded -> AttemptRoom.Enough
            is OutboxCapacity.Failed -> AttemptRoom.Failed(capacity.reason)
            is OutboxCapacity.Free -> {
                val pending = unresolved(next.records)
                val needed = 1L + pending.size + pending.count { it.attemptStatus == AttemptStatus.NOT_ATTEMPTED }
                if (capacity.writes < needed || capacity.bytes < needed * (size + OutboxLimits.ACK_MARGIN_BYTES)) AttemptRoom.Short
                else AttemptRoom.Enough
            }
        }
    }

    /** Classifies a response and stores the result before reporting it. */
    fun apply(response: OutboxResponse): Reconciled {
        if (mode == RemoteWrites.DISABLED) return Reconciled.Disabled
        for (round in 1..MAX_ROUNDS) {
            val loaded = when (val read = store.read()) {
                is OutboxRead.Failed -> return Reconciled.Unpersisted(read.reason)
                is OutboxRead.Loaded -> read
            }
            when (val outcome = OutboxReconciler.apply(loaded.snapshot, response)) {
                is Reconcile.Same -> return outcome.result
                is Reconcile.Changed -> when (val written = store.write(loaded.version, outcome.next)) {
                    is OutboxWrite.Written -> return outcome.result
                    OutboxWrite.Conflict -> continue
                    is OutboxWrite.Failed -> return Reconciled.Unpersisted(written.reason)
                    is OutboxWrite.Uncertain -> return Reconciled.Unpersisted(null)
                }
            }
        }
        return Reconciled.Unpersisted(OutboxStorageFailure.BUSY)
    }

    /**
     * The highest server revision whose acknowledgement is durably stored for the build, read from the store
     * each time. Null when there is none, when remote writes are disabled, or when storage cannot be read.
     */
    fun evaluableRevision(buildId: String): Long? {
        if (mode == RemoteWrites.DISABLED) return null
        val read = store.read() as? OutboxRead.Loaded ?: return null
        return read.snapshot.records.filter { it.buildId == buildId }
            .mapNotNull { if (it.state == OutboxState.SYNCHRONIZED) it.serverRevision else null }.maxOrNull()
    }

    fun view(): OutboxView {
        if (mode == RemoteWrites.DISABLED) return OutboxView.Disabled
        return when (val read = store.read()) {
            is OutboxRead.Failed -> OutboxView.Failed(read.reason)
            is OutboxRead.Loaded -> OutboxView.Loaded(read.snapshot.records, receipts(read.snapshot.records))
        }
    }

    private fun receipts(records: List<OutboxRecord>): List<OutboxReceipt> = records.filter { it.receiptSeq != null }
        .sortedBy { it.receiptSeq }.map {
            val outcome = when {
                it.state == OutboxState.SYNCHRONIZED -> ReceiptOutcome.ACKNOWLEDGED
                it.conflictReason == ConflictReason.REJECTED_INVALID -> ReceiptOutcome.REJECTED
                else -> ReceiptOutcome.CONFLICT
            }
            OutboxReceipt(requireNotNull(it.receiptSeq), it.operationId, it.buildId, outcome, it.serverRevision ?: it.conflictServerRevision)
        }

    private fun validate(request: EnqueueRequest): EnqueueRefusal? {
        if (request.localRevision < 0) return EnqueueRefusal.BAD_LOCAL_REVISION
        val expectedFits = if (request.kind == OutboxOperationKind.CREATE) request.expectedServerRevision == 0L
        else request.expectedServerRevision >= 1L
        if (!expectedFits) return EnqueueRefusal.EXPECTED_REVISION
        val candidate = request.candidate
        if (candidate.size > OutboxLimits.MAX_PAYLOAD_BYTES) return EnqueueRefusal.LIMIT_EXCEEDED
        if (request.expectedServerRevision == Long.MAX_VALUE) return EnqueueRefusal.LIMIT_EXCEEDED
        val build = (decoder.decode(candidate.inputStream()) as? FrozenBuildDecoding.Decoded)?.build
            ?: return EnqueueRefusal.BAD_PAYLOAD
        if (build.id != request.buildId) return EnqueueRefusal.IDENTITY_MISMATCH
        if (build.revision != BigInteger.valueOf(request.expectedServerRevision).add(BigInteger.ONE)) return EnqueueRefusal.REVISION_MISMATCH
        return null
    }

    /** One logical write: all five identity fields. The key is not part of identity. */
    private fun same(record: OutboxRecord, request: EnqueueRequest, sha: String) =
        record.buildId == request.buildId &&
        record.kind == request.kind &&
        record.localRevision == request.localRevision &&
        record.expectedServerRevision == request.expectedServerRevision &&
        record.payloadSha256 == sha

    /** Capacity: only a synchronized record that is not the latest acknowledged one of its build may be pruned, oldest receipt first. */
    private fun makeRoom(records: List<OutboxRecord>): List<OutboxRecord>? {
        if (records.size < OutboxLimits.MAX_RECORDS) return records
        val latest = records.filter { it.state == OutboxState.SYNCHRONIZED }
            .groupBy { it.buildId }.mapValues { entry -> entry.value.maxOf { requireNotNull(it.serverRevision) } }
        val prunable = records.filter { it.state == OutboxState.SYNCHRONIZED && it.serverRevision != latest[it.buildId] }
        val oldest = prunable.minByOrNull { it.receiptSeq ?: Long.MAX_VALUE } ?: return null
        return records.filter { it !== oldest }
    }

    private companion object { const val MAX_ROUNDS = 3 }
}
