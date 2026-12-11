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

/** Compare-and-swap storage of one whole snapshot. Implementations never network. */
interface OutboxStore {
    fun read(): OutboxRead
    fun write(expected: OutboxVersion?, next: OutboxSnapshot): OutboxWrite
}

/** Test and pure-logic fake with the same contract as the file store. Not durable. */
class InMemoryOutboxStore : OutboxStore {
    private val lock = Any()
    private var snapshot = OutboxSnapshot.EMPTY
    private var version: OutboxVersion? = null
    private val counter = AtomicLong()

    override fun read(): OutboxRead = synchronized(lock) { OutboxRead.Loaded(snapshot, version) }

    override fun write(expected: OutboxVersion?, next: OutboxSnapshot): OutboxWrite = synchronized(lock) {
        if (expected != version) return OutboxWrite.Conflict
        // Same encoding bound and strict decode as the file store, so both reject the same snapshots.
        try { OutboxEnvelope.encodeVerified(next) } catch (failure: OutboxEnvelopeFailure) { return OutboxWrite.Failed(failure.reason) }
        snapshot = next
        val written = OutboxVersion(this, counter.incrementAndGet().toString())
        version = written
        OutboxWrite.Written(written)
    }
}
