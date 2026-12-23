package ai.pickyour.core.drafts

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * New work is refused while there is still room to finish the work already queued. Nothing is discarded, and a
 * queued record can always be marked and resolved after the refusal.
 */
class DurableOutboxCapacityTest {
    private fun ack(id: String, revision: Long) = OutboxResponse(id, ResponseOutcome.Acknowledged(revision))
    private fun sizeOf(snapshot: OutboxSnapshot) = OutboxEnvelope.encode(snapshot, Int.MAX_VALUE).size

    /** Queues chain records until the first refusal; returns the stored keys in order and the refusal. */
    private fun fill(outbox: DurableOutbox): Pair<List<String>, Enqueue> {
        val stored = ArrayList<String>()
        for (n in 1..100) {
            val result = outbox.enqueue(req(local = n.toLong(), expected = n.toLong()))
            if (result !is Enqueue.Queued) return stored to result
            stored += result.record.operationId
        }
        throw AssertionError("no refusal within 100 records")
    }

    private fun finishAll(outbox: DurableOutbox, keys: List<String>) {
        keys.forEachIndexed { index, key ->
            assertTrue(outbox.markAttempt(key) is Attempt.Marked, "attempt $index")
            assertTrue(outbox.apply(ack(key, index + 2L)) is Reconciled.Synchronized, "acknowledgement $index")
        }
    }

    @Test fun `a store out of writes refuses new work and every queued record still finishes`() {
        val store = InMemoryOutboxStore(21L, null, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val outbox = enabled(store)
        val (stored, refusal) = fill(outbox)
        assertEquals(7, stored.size)
        assertEquals(Enqueue.Invalid(EnqueueRefusal.STORE_FULL), refusal)
        val before = snapshotOf(store)
        assertEquals(Enqueue.Invalid(EnqueueRefusal.STORE_FULL), outbox.enqueue(req(local = 8, expected = 8)))
        assertEquals(before, snapshotOf(store))
        finishAll(outbox, stored)
        val after = snapshotOf(store)
        assertEquals(7, after.records.size)
        assertTrue(after.records.all { it.state == OutboxState.SYNCHRONIZED })
        assertEquals(OutboxCapacity.Free(0L, Long.MAX_VALUE), store.capacity())
    }

    @Test fun `a store out of retained bytes refuses new work and every queued record still finishes`() {
        // Snapshots of 1, 2, 3 records are retained by the first three enqueues. The room left after them is what
        // refuses the fourth: an empty store of the same size would still admit it.
        val store = InMemoryOutboxStore(null, 640_000L, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val outbox = enabled(store)
        val (stored, refusal) = fill(outbox)
        assertEquals(3, stored.size)
        assertEquals(Enqueue.Invalid(EnqueueRefusal.STORE_FULL), refusal)
        assertEquals(stored, snapshotOf(store).records.map { it.operationId })
        finishAll(outbox, stored)
        assertTrue(snapshotOf(store).records.all { it.state == OutboxState.SYNCHRONIZED })
    }

    @Test fun `a snapshot near its ceiling is refused with the size reason and the queued records still finish`() {
        val measuring = InMemoryOutboxStore()
        val first = enabled(measuring)
        repeat(3) { n -> queued(first.enqueue(req(local = n + 1L, expected = n + 1L))) }
        val ceiling = sizeOf(snapshotOf(measuring)) + 100
        val store = InMemoryOutboxStore(null, null, ceiling)
        val outbox = DurableOutbox(store, RemoteWrites.ENABLED, Keys().supplier, ceiling)
        val one = queued(outbox.enqueue(req(local = 1, expected = 1))).operationId
        val two = queued(outbox.enqueue(req(local = 2, expected = 2))).operationId
        assertEquals(Enqueue.Invalid(EnqueueRefusal.LIMIT_EXCEEDED), outbox.enqueue(req(local = 3, expected = 3)))
        assertEquals(2, snapshotOf(store).records.size)
        finishAll(outbox, listOf(one, two))
        assertTrue(snapshotOf(store).records.all { it.state == OutboxState.SYNCHRONIZED })
    }

    @Test fun `the margin kept under the ceiling covers the worst growth of every record`() {
        val build = "b".repeat(OutboxLimits.MAX_BUILD_ID_LENGTH)
        val key = "k".repeat(OutboxLimits.MAX_KEY_LENGTH)
        val expected = Long.MAX_VALUE - 1
        val pending = OutboxFixtures.record(id = key, build = build, local = Long.MAX_VALUE, expected = expected)
        val resolved = OutboxFixtures.record(id = key, build = build, local = Long.MAX_VALUE, expected = expected,
            state = OutboxState.SYNCHRONIZED, attempts = Int.MAX_VALUE, serverRevision = Long.MAX_VALUE, receiptSeq = Long.MAX_VALUE - 1)
        val conflicted = OutboxFixtures.record(id = key, build = build, local = Long.MAX_VALUE, expected = expected,
            state = OutboxState.CONFLICT, attempts = Int.MAX_VALUE, conflictReason = ConflictReason.REVISION_CONFLICT,
            conflictServerRevision = Long.MAX_VALUE, receiptSeq = Long.MAX_VALUE - 1)
        fun size(record: OutboxRecord) = sizeOf(OutboxSnapshot(listOf(record), 1L))
        val growth = maxOf(size(resolved), size(conflicted)) - size(pending)
        assertTrue(growth > 0)
        assertTrue(OutboxLimits.MAX_RECORDS * growth <= OutboxLimits.ACK_MARGIN_BYTES,
            "margin ${OutboxLimits.ACK_MARGIN_BYTES} must cover ${OutboxLimits.MAX_RECORDS} x $growth")
    }

    @Test fun `an unreadable room report is a storage failure and nothing is stored`() {
        val inner = InMemoryOutboxStore()
        val faulty = FaultyStore(inner)
        val outbox = enabled(faulty)
        faulty.capacityFailure = OutboxStorageFailure.IO_FAILURE
        assertEquals(Enqueue.StorageFailed(OutboxStorageFailure.IO_FAILURE), outbox.enqueue(req()))
        assertEquals(0, snapshotOf(inner).records.size)
    }

    @Test fun `the in-memory budget refuses past its limits the way the file store does`() {
        val one = OutboxFixtures.snapshot(OutboxFixtures.record(id = "op-1"))
        val size = sizeOf(one).toLong()
        val byWrites = InMemoryOutboxStore(2L, null, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val first = (byWrites.write(null, one) as OutboxWrite.Written).version
        val second = (byWrites.write(first, one) as OutboxWrite.Written).version
        assertEquals(OutboxWrite.Failed(OutboxStorageFailure.LIMIT_EXCEEDED), byWrites.write(second, one))
        val exact = InMemoryOutboxStore(null, 2 * size, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val v1 = (exact.write(null, one) as OutboxWrite.Written).version
        assertTrue(exact.write(v1, one) is OutboxWrite.Written)
        assertEquals(OutboxCapacity.Free(Long.MAX_VALUE, 0L), exact.capacity())
        val short = InMemoryOutboxStore(null, 2 * size - 1, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val w1 = (short.write(null, one) as OutboxWrite.Written).version
        assertEquals(OutboxWrite.Failed(OutboxStorageFailure.LIMIT_EXCEEDED), short.write(w1, one))
    }

    @Test fun `a store without a budget never refuses for room`() {
        val outbox = enabled(InMemoryOutboxStore())
        repeat(20) { n -> queued(outbox.enqueue(req(local = n + 1L, expected = n + 1L))) }
    }
}
