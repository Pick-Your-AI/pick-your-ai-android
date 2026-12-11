package ai.pickyour.core.drafts

/**
 * Local-only outbox records for a possible future remote write path (PROVISIONAL: several owner
 * decisions are open, see docs/OUTBOX.md). Nothing here is networked and remote writes stay off
 * unless a caller explicitly selects [RemoteWrites.ENABLED]. Persisted state, never a server fact.
 */
enum class RemoteWrites { DISABLED, ENABLED }
enum class OutboxOperationKind { CREATE, REPLACE }
enum class OutboxState { PENDING, SYNCHRONIZED, CONFLICT }
/** SENT_UNCERTAIN means a delivery was handed out; it may or may not have reached the server. */
enum class AttemptStatus { NOT_ATTEMPTED, SENT_UNCERTAIN }
enum class ConflictReason { REVISION_CONFLICT, REJECTED_INVALID }

/** Provisional bounds (owner decision pending); values are isolated here so they are easy to change. */
object OutboxLimits {
    const val MAX_RECORDS = 64
    const val MAX_PAYLOAD_BYTES = 262_144
    const val MAX_KEY_LENGTH = 128
    const val MAX_BUILD_ID_LENGTH = 256
    /**
     * The whole persisted snapshot, after encoding. PROVISIONAL ceiling, not a target. Arithmetic: 64 records of up
     * to 262,144 payload bytes, carried as base64 (4/3 of the size), is about 21 MiB at the extreme, so the draft
     * store's 1 MiB bound cannot hold the layer's own limits; real build payloads are far smaller. A snapshot that
     * would exceed this is refused with LIMIT_EXCEEDED and nothing is discarded.
     */
    const val MAX_SNAPSHOT_BYTES = 8 * 1_048_576
    /**
     * Room kept under [MAX_SNAPSHOT_BYTES] (and, in the file store, under the retention budget per write) so a stored
     * record can still be marked and resolved. Resolving a record grows it by at most about 128 bytes (attempt count,
     * status word, a revision and a receipt number of up to 19 digits, state and conflict words); 64 records x 128
     * bytes = 8 KiB. A new write is admitted only if its snapshot fits under the ceiling minus this margin.
     */
    const val ACK_MARGIN_BYTES = 8 * 1_024
}

/**
 * One queued write. [operationId] is the stable idempotency key: generated once and never replaced.
 * The candidate bytes are kept exactly as queued so a retry sends the same payload.
 * [localRevision] is a caller-supplied number (for a draft, its storage revision); [expectedServerRevision]
 * is the server revision the write is based on (0 for a create).
 */
class OutboxRecord internal constructor(
    val operationId: String,
    val buildId: String,
    val kind: OutboxOperationKind,
    val localRevision: Long,
    val expectedServerRevision: Long,
    payload: ByteArray,
    val payloadSha256: String,
    val state: OutboxState,
    val attempts: Int,
    val attemptStatus: AttemptStatus,
    val serverRevision: Long?,
    val conflictReason: ConflictReason?,
    val conflictServerRevision: Long?,
    val receiptSeq: Long?,
) {
    private val stored: ByteArray = payload.copyOf()
    /** An independent copy of the queued candidate bytes. */
    val payload: ByteArray get() = stored.copyOf()

    internal fun copy(
        state: OutboxState = this.state,
        attempts: Int = this.attempts,
        attemptStatus: AttemptStatus = this.attemptStatus,
        serverRevision: Long? = this.serverRevision,
        conflictReason: ConflictReason? = this.conflictReason,
        conflictServerRevision: Long? = this.conflictServerRevision,
        receiptSeq: Long? = this.receiptSeq,
    ) = OutboxRecord(operationId, buildId, kind, localRevision, expectedServerRevision, stored, payloadSha256,
        state, attempts, attemptStatus, serverRevision, conflictReason, conflictServerRevision, receiptSeq)

    override fun equals(other: Any?): Boolean = other is OutboxRecord && operationId == other.operationId &&
        buildId == other.buildId && kind == other.kind && localRevision == other.localRevision &&
        expectedServerRevision == other.expectedServerRevision && stored.contentEquals(other.stored) &&
        payloadSha256 == other.payloadSha256 && state == other.state && attempts == other.attempts &&
        attemptStatus == other.attemptStatus && serverRevision == other.serverRevision &&
        conflictReason == other.conflictReason && conflictServerRevision == other.conflictServerRevision &&
        receiptSeq == other.receiptSeq

    override fun hashCode(): Int = 31 * operationId.hashCode() + payloadSha256.hashCode()
    /** No payload or build content in diagnostics. */
    override fun toString() = "OutboxRecord"
}

/** Records in queue order plus the next receipt number; receipt numbers are never reused. */
class OutboxSnapshot(records: List<OutboxRecord>, val nextReceiptSeq: Long) {
    val records: List<OutboxRecord> = java.util.Collections.unmodifiableList(ArrayList(records))
    override fun equals(other: Any?): Boolean = other is OutboxSnapshot && nextReceiptSeq == other.nextReceiptSeq &&
        records == other.records
    override fun hashCode(): Int = records.hashCode() * 31 + nextReceiptSeq.hashCode()
    override fun toString() = "OutboxSnapshot"
    companion object { val EMPTY = OutboxSnapshot(emptyList(), 1L) }
}
