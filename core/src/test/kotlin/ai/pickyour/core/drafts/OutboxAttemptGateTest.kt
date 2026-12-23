package ai.pickyour.core.drafts

import ai.pickyour.core.drafts.OutboxFixtures.record
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** A response resolves only a record whose attempt was stored first; the stored state must say so. */
class OutboxAttemptGateTest {
    private fun refusedAsCorrupt(label: String, record: OutboxRecord) {
        val encoded = OutboxEnvelope.encode(OutboxSnapshot(listOf(record), 10))
        val failure = assertThrows(OutboxEnvelopeFailure::class.java, { OutboxEnvelope.decode(encoded) }, label)
        assertEquals(OutboxStorageFailure.CORRUPT, failure.reason, label)
    }

    @Test fun `a response for a record that was never marked as attempted resolves nothing`() {
        listOf(
            ResponseOutcome.Acknowledged(2),
            ResponseOutcome.Conflict(3),
            ResponseOutcome.Rejected("invalid"),
        ).forEach { outcome ->
            val store = InMemoryOutboxStore()
            val outbox = enabled(store)
            val key = queued(outbox.enqueue(req())).operationId
            val before = bytesOf(store)
            val result = outbox.apply(OutboxResponse(key, outcome))
            assertEquals(Reconciled.NeverSent, result, "$outcome")
            assertArrayEquals(before, bytesOf(store), "$outcome changed the store")
            assertEquals(0, (outbox.view() as OutboxView.Loaded).receipts.size, "$outcome spent a receipt")
        }
    }

    @Test fun `a response for the same record after it was marked still resolves`() {
        val store = InMemoryOutboxStore()
        val outbox = enabled(store)
        val key = queued(outbox.enqueue(req())).operationId
        assertTrue(outbox.markAttempt(key) is Attempt.Marked)
        assertTrue(outbox.apply(OutboxResponse(key, ResponseOutcome.Acknowledged(2))) is Reconciled.Synchronized)
    }

    @Test fun `a stored record that is resolved but was never attempted is refused`() {
        refusedAsCorrupt("synchronized, not attempted", record(state = OutboxState.SYNCHRONIZED, serverRevision = 2, receiptSeq = 1,
            attempts = 0, attemptStatus = AttemptStatus.NOT_ATTEMPTED))
        refusedAsCorrupt("revision conflict, not attempted", record(state = OutboxState.CONFLICT, receiptSeq = 1,
            conflictReason = ConflictReason.REVISION_CONFLICT, conflictServerRevision = 3,
            attempts = 0, attemptStatus = AttemptStatus.NOT_ATTEMPTED))
        refusedAsCorrupt("rejection, not attempted", record(state = OutboxState.CONFLICT, receiptSeq = 1,
            conflictReason = ConflictReason.REJECTED_INVALID, attempts = 0, attemptStatus = AttemptStatus.NOT_ATTEMPTED))
    }
}
