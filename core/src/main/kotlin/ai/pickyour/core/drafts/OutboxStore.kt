package ai.pickyour.core.drafts

import java.util.concurrent.atomic.AtomicLong

/** Opaque storage token. A write names the token it read; a stale token is a [OutboxWrite.Conflict]. */
class OutboxVersion internal constructor(internal val owner: Any, internal val stamp: String) {
    override fun equals(other: Any?) = other is OutboxVersion && owner == other.owner && stamp == other.stamp
    override fun hashCode() = owner.hashCode() * 31 + stamp.hashCode()
    override fun toString() = "OutboxVersion"
}

sealed interface OutboxRead {
    /** [version] is null when nothing has ever been written. */
    class Loaded(val snapshot: OutboxSnapshot, val version: OutboxVersion?) : OutboxRead
    data class Failed(val reason: OutboxStorageFailure) : OutboxRead
}

sealed interface OutboxWrite {
    class Written(val version: OutboxVersion) : OutboxWrite
    data object Conflict : OutboxWrite
    data class Failed(val reason: OutboxStorageFailure) : OutboxWrite
    /** The write may have become visible; read again before reporting success or retrying. */
    class Uncertain(val version: OutboxVersion) : OutboxWrite
}

/**
 * What a store can still accept, as a read-only hint. It is advisory: it is read outside the store's own write
 * transaction, so another writer may use the room first, and the store's own refusal stays the hard stop.
 */
sealed interface OutboxCapacity {
    /** The store has no budget of its own. */
    data object Unbounded : OutboxCapacity
    /** [writes] more snapshots and [bytes] more retained bytes would be accepted. */
    data class Free(val writes: Long, val bytes: Long) : OutboxCapacity
    data class Failed(val reason: OutboxStorageFailure) : OutboxCapacity
}

/** Compare-and-swap storage of one whole snapshot. Implementations never network. */
interface OutboxStore {
    fun read(): OutboxRead
    fun write(expected: OutboxVersion?, next: OutboxSnapshot): OutboxWrite
    /** Read only; see [OutboxCapacity]. */
    fun capacity(): OutboxCapacity
}

/**
 * Test and pure-logic fake with the same contract as the file store. Not durable. Optionally bounded like the file
 * store: every accepted write counts as one retained snapshot of its encoded size, and a write that would pass
 * [maxWrites] snapshots or [maxBytes] retained bytes is refused with LIMIT_EXCEEDED.
 */
class InMemoryOutboxStore internal constructor(
    private val maxWrites: Long?,
    private val maxBytes: Long?,
    private val snapshotCeiling: Int,
) : OutboxStore {
    constructor() : this(null, null, OutboxLimits.MAX_SNAPSHOT_BYTES)

    private var writes = 0L
    private var retained = 0L
    private val lock = Any()
    private var snapshot = OutboxSnapshot.EMPTY
    private var version: OutboxVersion? = null
    private val counter = AtomicLong()

    override fun read(): OutboxRead = synchronized(lock) { OutboxRead.Loaded(snapshot, version) }

    override fun write(expected: OutboxVersion?, next: OutboxSnapshot): OutboxWrite = synchronized(lock) {
        if (expected != version) return OutboxWrite.Conflict
        // Same encoding bound and strict decode as the file store, so both reject the same snapshots.
        val size = try {
            val bytes = OutboxEnvelope.encode(next, snapshotCeiling)
            if (OutboxEnvelope.decode(bytes) != next) return OutboxWrite.Failed(OutboxStorageFailure.CORRUPT)
            bytes.size.toLong()
        } catch (failure: OutboxEnvelopeFailure) { return OutboxWrite.Failed(failure.reason) }
        if ((maxWrites != null && writes >= maxWrites) || (maxBytes != null && size > maxBytes - retained)) {
            return OutboxWrite.Failed(OutboxStorageFailure.LIMIT_EXCEEDED)
        }
        writes++
        retained += size
        snapshot = next
        val written = OutboxVersion(this, counter.incrementAndGet().toString())
        version = written
        OutboxWrite.Written(written)
    }

    override fun capacity(): OutboxCapacity = synchronized(lock) {
        if (maxWrites == null && maxBytes == null) return OutboxCapacity.Unbounded
        OutboxCapacity.Free(
            maxWrites?.let { maxOf(0L, it - writes) } ?: Long.MAX_VALUE,
            maxBytes?.let { maxOf(0L, it - retained) } ?: Long.MAX_VALUE,
        )
    }
}
