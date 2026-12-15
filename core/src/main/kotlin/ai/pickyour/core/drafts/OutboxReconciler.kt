package ai.pickyour.core.drafts

internal sealed interface Reconcile {
    class Changed(val next: OutboxSnapshot, val result: Reconciled) : Reconcile
    class Same(val result: Reconciled) : Reconcile
}

/**
 * Pure classification of a response against a snapshot. Never stores anything, never networks.
 * Order per build is the queue order; only the first unresolved record of a build is deliverable or may be resolved.
 */
internal object OutboxReconciler {
    /** The first record of the build that is not yet synchronized (pending or conflicted). */
    fun head(snapshot: OutboxSnapshot, buildId: String): OutboxRecord? =
        snapshot.records.firstOrNull { it.buildId == buildId && it.state != OutboxState.SYNCHRONIZED }

    /** The record that may be sent now: the head of its build, if it is pending. A conflict holds its successors. */
    fun deliverable(snapshot: OutboxSnapshot, buildId: String): OutboxRecord? =
        head(snapshot, buildId)?.takeIf { it.state == OutboxState.PENDING }

    private fun atHead(snapshot: OutboxSnapshot, record: OutboxRecord) =
        head(snapshot, record.buildId)?.operationId == record.operationId

    fun apply(snapshot: OutboxSnapshot, response: OutboxResponse): Reconcile {
        val index = snapshot.records.indexOfFirst { it.operationId == response.operationId }
        if (index < 0) return Reconcile.Same(Reconciled.Unmatched)
        val record = snapshot.records[index]
        // A send is stored before it is made. A head record still marked NOT_ATTEMPTED was sent without that, so no
        // answer for it may resolve it, however well formed the answer is. A successor is OutOfOrder first.
        val neverSent = record.state == OutboxState.PENDING && record.attemptStatus == AttemptStatus.NOT_ATTEMPTED &&
            atHead(snapshot, record)
        return when (val outcome = response.outcome) {
            ResponseOutcome.TimedOut, ResponseOutcome.TransportFailure, ResponseOutcome.ServerError ->
                Reconcile.Same(if (record.state == OutboxState.PENDING) Reconciled.StillPending(record) else Reconciled.DuplicateIgnored)
            is ResponseOutcome.Acknowledged ->
                if (neverSent) Reconcile.Same(Reconciled.NeverSent) else acknowledged(snapshot, index, record, outcome.serverRevision)
            is ResponseOutcome.Conflict ->
                if (neverSent) Reconcile.Same(Reconciled.NeverSent) else conflicted(snapshot, index, record, outcome.currentServerRevision)
            is ResponseOutcome.Rejected ->
                if (neverSent) Reconcile.Same(Reconciled.NeverSent) else rejected(snapshot, index, record)
        }
    }

    private fun acknowledged(snapshot: OutboxSnapshot, index: Int, record: OutboxRecord, revision: Long): Reconcile =
        when (record.state) {
            OutboxState.SYNCHRONIZED ->
                Reconcile.Same(if (revision == record.serverRevision) Reconciled.DuplicateIgnored else Reconciled.RevisionMismatch)
            OutboxState.CONFLICT -> Reconcile.Same(Reconciled.RevisionMismatch)
            OutboxState.PENDING -> when {
                !atHead(snapshot, record) -> Reconcile.Same(Reconciled.OutOfOrder)
                revision != record.expectedServerRevision + 1 -> Reconcile.Same(Reconciled.RevisionMismatch)
                else -> resolve(snapshot, index, record.copy(state = OutboxState.SYNCHRONIZED, serverRevision = revision,
                    receiptSeq = snapshot.nextReceiptSeq)) { Reconciled.Synchronized(it) }
            }
        }

    private fun conflicted(snapshot: OutboxSnapshot, index: Int, record: OutboxRecord, current: Long): Reconcile =
        when (record.state) {
            OutboxState.SYNCHRONIZED -> Reconcile.Same(Reconciled.RevisionMismatch)
            OutboxState.CONFLICT -> Reconcile.Same(Reconciled.DuplicateIgnored)
            OutboxState.PENDING -> when {
                !atHead(snapshot, record) -> Reconcile.Same(Reconciled.OutOfOrder)
                current <= record.expectedServerRevision -> Reconcile.Same(Reconciled.ConflictImplausible)
                else -> resolve(snapshot, index, record.copy(state = OutboxState.CONFLICT, conflictReason = ConflictReason.REVISION_CONFLICT,
                    conflictServerRevision = current, receiptSeq = snapshot.nextReceiptSeq)) { Reconciled.Conflicted(it) }
            }
        }

    private fun rejected(snapshot: OutboxSnapshot, index: Int, record: OutboxRecord): Reconcile =
        when (record.state) {
            OutboxState.SYNCHRONIZED -> Reconcile.Same(Reconciled.RevisionMismatch)
            OutboxState.CONFLICT -> Reconcile.Same(Reconciled.DuplicateIgnored)
            OutboxState.PENDING -> when {
                !atHead(snapshot, record) -> Reconcile.Same(Reconciled.OutOfOrder)
                else -> resolve(snapshot, index, record.copy(state = OutboxState.CONFLICT, conflictReason = ConflictReason.REJECTED_INVALID,
                    receiptSeq = snapshot.nextReceiptSeq)) { Reconciled.Conflicted(it) }
            }
        }

    /** Replaces one record and spends one receipt number. */
    private fun resolve(snapshot: OutboxSnapshot, index: Int, updated: OutboxRecord, result: (OutboxRecord) -> Reconciled): Reconcile {
        val records = snapshot.records.toMutableList()
        records[index] = updated
        return Reconcile.Changed(OutboxSnapshot(records, snapshot.nextReceiptSeq + 1), result(updated))
    }
}
