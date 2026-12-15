package ai.pickyour.core.drafts

/**
 * Request and result types of the outbox facade. The response types are FIXTURE shapes (PROVISIONAL):
 * the frozen API does not define the replay response or where a conflict carries the current revision.
 */
class EnqueueRequest(
    val buildId: String,
    val kind: OutboxOperationKind,
    val localRevision: Long,
    val expectedServerRevision: Long,
    candidate: ByteArray,
) {
    private val stored: ByteArray = candidate.copyOf()
    /** The candidate frozen build, exactly as it will be sent. */
    val candidate: ByteArray get() = stored.copyOf()
    override fun toString() = "EnqueueRequest"
}

enum class EnqueueRefusal {
    BAD_LOCAL_REVISION, EXPECTED_REVISION, LIMIT_EXCEEDED, BAD_PAYLOAD, IDENTITY_MISMATCH, REVISION_MISMATCH,
    EXPECTED_NOT_CONSECUTIVE, LOCAL_REVISION_NOT_MONOTONIC, KEY_COLLISION, BAD_KEY,
    /** The build's head is in conflict, so nothing behind it can be sent. */
    BLOCKED_BY_CONFLICT,
    /** The store has no room for new work while keeping room to finish the work it already holds. Nothing is discarded. */
    STORE_FULL,
}

sealed interface Enqueue {
    class Queued(val record: OutboxRecord) : Enqueue
    /** The same logical operation is already stored; its original key is kept. */
    class Existing(val record: OutboxRecord) : Enqueue
    data object Disabled : Enqueue
    data class Invalid(val reason: EnqueueRefusal) : Enqueue
    data class StorageFailed(val reason: OutboxStorageFailure) : Enqueue
    /**
     * The write may be stored but is not known to be durable: visible is not durable. A re-read found the record,
     * so repeat the same request; it finds the stored record and keeps its key.
     */
    data object Uncertain : Enqueue
    /** The write was not stored (a re-read found nothing): it is safe to repeat the same request, which queues one record. */
    data object NotStored : Enqueue
}

/** What a transport would send. [operationId] is the stored idempotency key, never a new one. */
class Delivery internal constructor(
    val operationId: String,
    val buildId: String,
    val kind: OutboxOperationKind,
    val expectedServerRevision: Long,
    payload: ByteArray,
    val attempt: Int,
) {
    private val stored: ByteArray = payload.copyOf()
    val payload: ByteArray get() = stored.copyOf()
    override fun toString() = "Delivery"
}

enum class NotDeliverable { UNKNOWN_OPERATION, NOT_AT_HEAD, BLOCKED_BY_CONFLICT, ALREADY_RESOLVED, NO_ROOM_TO_FINISH }

sealed interface NextDelivery {
    class Ready(val record: OutboxRecord) : NextDelivery
    data object NoneReady : NextDelivery
    data object Disabled : NextDelivery
    data class StorageFailed(val reason: OutboxStorageFailure) : NextDelivery
}

sealed interface Attempt {
    /** Handed out only after the attempt was stored. */
    class Marked(val delivery: Delivery) : Attempt
    data class Refused(val reason: NotDeliverable) : Attempt
    data object Disabled : Attempt
    data class StorageFailed(val reason: OutboxStorageFailure) : Attempt
    data object Uncertain : Attempt
}

sealed interface ResponseOutcome {
    data class Acknowledged(val serverRevision: Long) : ResponseOutcome
    data class Conflict(val currentServerRevision: Long) : ResponseOutcome
    data class Rejected(val code: String) : ResponseOutcome
    data object TimedOut : ResponseOutcome
    data object TransportFailure : ResponseOutcome
    data object ServerError : ResponseOutcome
}

class OutboxResponse(val operationId: String, val outcome: ResponseOutcome) {
    override fun toString() = "OutboxResponse"
}

sealed interface Reconciled {
    class Synchronized(val record: OutboxRecord) : Reconciled
    class Conflicted(val record: OutboxRecord) : Reconciled
    class StillPending(val record: OutboxRecord) : Reconciled
    data object DuplicateIgnored : Reconciled
    data object Unmatched : Reconciled
    data object OutOfOrder : Reconciled
    data object RevisionMismatch : Reconciled
    data object ConflictImplausible : Reconciled
    /** The response names a record whose attempt was never stored: it is not applied and spends no receipt. */
    data object NeverSent : Reconciled
    /** Not durably recorded; [reason] is null when the write may have become visible. Nothing is evaluated from it. */
    data class Unpersisted(val reason: OutboxStorageFailure?) : Reconciled
    data object Disabled : Reconciled
}

enum class ReceiptOutcome { ACKNOWLEDGED, CONFLICT, REJECTED }
class OutboxReceipt(val seq: Long, val operationId: String, val buildId: String, val outcome: ReceiptOutcome, val serverRevision: Long?)

sealed interface OutboxView {
    class Loaded(val records: List<OutboxRecord>, val receipts: List<OutboxReceipt>) : OutboxView
    data object Disabled : OutboxView
    data class Failed(val reason: OutboxStorageFailure) : OutboxView
}
