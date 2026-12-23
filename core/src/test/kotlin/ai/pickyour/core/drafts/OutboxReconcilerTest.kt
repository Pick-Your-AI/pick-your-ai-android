package ai.pickyour.core.drafts

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class OutboxReconcilerTest {
    /** One build with two queued writes: [first] is the head, [second] waits behind it. */
    private class Setup {
        val store = InMemoryOutboxStore()
        val outbox = enabled(store)
        val first = queued(outbox.enqueue(req(local = 1, expected = 1))).operationId
        val second = queued(outbox.enqueue(req(local = 2, expected = 2))).operationId
        fun mark(id: String) = assertTrue(outbox.markAttempt(id) is Attempt.Marked)
        fun send(id: String, outcome: ResponseOutcome) = outbox.apply(OutboxResponse(id, outcome))
        fun receipts() = (outbox.view() as OutboxView.Loaded).receipts
    }

    private fun ack(revision: Long) = ResponseOutcome.Acknowledged(revision)

    @Test fun `timeout, transport failure and server error keep the same operation pending`() {
        val s = Setup()
        s.mark(s.first)
        val before = bytesOf(s.store)
        listOf(ResponseOutcome.TimedOut, ResponseOutcome.TransportFailure, ResponseOutcome.ServerError).forEach { outcome ->
            val result = s.send(s.first, outcome) as Reconciled.StillPending
            assertEquals(s.first, result.record.operationId)
            assertEquals(OutboxState.PENDING, result.record.state)
            assertEquals(1, result.record.attempts)
        }
        assertArrayEquals(before, bytesOf(s.store))
        assertEquals(0, s.receipts().size)
        assertEquals(2, snapshotOf(s.store).records.size)
    }

    @Test fun `an acknowledgement for the expected next revision synchronizes`() {
        val s = Setup()
        s.mark(s.first)
        val done = s.send(s.first, ack(2)) as Reconciled.Synchronized
        assertEquals(OutboxState.SYNCHRONIZED, done.record.state)
        assertEquals(2L, done.record.serverRevision)
        assertEquals(1L, done.record.receiptSeq)
        val receipt = s.receipts().single()
        assertEquals(1L, receipt.seq)
        assertEquals(s.first, receipt.operationId)
        assertEquals("build.a1", receipt.buildId)
        assertEquals(ReceiptOutcome.ACKNOWLEDGED, receipt.outcome)
        assertEquals(2L, receipt.serverRevision)
    }

    @Test fun `an acknowledgement for any other revision changes nothing`() {
        val s = Setup()
        s.mark(s.first)
        val before = bytesOf(s.store)
        listOf(1L, 3L, 0L, -1L).forEach { revision ->
            assertEquals(Reconciled.RevisionMismatch, s.send(s.first, ack(revision)), "revision $revision")
            assertArrayEquals(before, bytesOf(s.store), "revision $revision")
        }
    }

    @Test fun `a repeated acknowledgement is ignored`() {
        val s = Setup()
        s.mark(s.first)
        assertTrue(s.send(s.first, ack(2)) is Reconciled.Synchronized)
        val before = bytesOf(s.store)
        assertEquals(Reconciled.DuplicateIgnored, s.send(s.first, ack(2)))
        assertArrayEquals(before, bytesOf(s.store))
        assertEquals(1, s.receipts().size)
    }

    @Test fun `a conflicting duplicate never rewrites the acknowledged revision`() {
        val s = Setup()
        s.mark(s.first)
        assertTrue(s.send(s.first, ack(2)) is Reconciled.Synchronized)
        val before = bytesOf(s.store)
        assertEquals(Reconciled.RevisionMismatch, s.send(s.first, ack(5)))
        assertEquals(Reconciled.RevisionMismatch, s.send(s.first, ResponseOutcome.Conflict(7)))
        assertEquals(Reconciled.RevisionMismatch, s.send(s.first, ResponseOutcome.Rejected("late")))
        assertEquals(2L, recordOf(s.store, s.first).serverRevision)
        assertArrayEquals(before, bytesOf(s.store))
        val c = Setup()
        c.mark(c.first)
        assertTrue(c.send(c.first, ResponseOutcome.Conflict(2)) is Reconciled.Conflicted)
        assertEquals(Reconciled.RevisionMismatch, c.send(c.first, ack(2)))
        assertEquals(OutboxState.CONFLICT, recordOf(c.store, c.first).state)
    }

    @Test fun `a response for an unknown key is unmatched and stores nothing`() {
        val s = Setup()
        val before = bytesOf(s.store)
        listOf("nope", "").forEach { id ->
            assertEquals(Reconciled.Unmatched, s.send(id, ack(2)), "key '$id'")
        }
        assertArrayEquals(before, bytesOf(s.store))
        assertEquals(2, snapshotOf(s.store).records.size)
    }

    @Test fun `a successor cannot be acknowledged before its predecessor`() {
        val s = Setup()
        s.mark(s.first)
        val before = bytesOf(s.store)
        assertEquals(Reconciled.OutOfOrder, s.send(s.second, ack(3)))
        assertEquals(Reconciled.OutOfOrder, s.send(s.second, ResponseOutcome.Conflict(9)))
        assertEquals(Reconciled.OutOfOrder, s.send(s.second, ResponseOutcome.Rejected("early")))
        assertArrayEquals(before, bytesOf(s.store))
        assertTrue(s.send(s.first, ack(2)) is Reconciled.Synchronized)
        s.mark(s.second)
        assertTrue(s.send(s.second, ack(3)) is Reconciled.Synchronized)
    }

    @Test fun `a conflict preserves the local work and stops retry`() {
        val s = Setup()
        s.mark(s.first)
        val original = recordOf(s.store, s.first)
        val result = s.send(s.first, ResponseOutcome.Conflict(2)) as Reconciled.Conflicted
        val stored = recordOf(s.store, s.first)
        assertEquals(result.record, stored)
        assertEquals(OutboxState.CONFLICT, stored.state)
        assertEquals(ConflictReason.REVISION_CONFLICT, stored.conflictReason)
        assertEquals(2L, stored.conflictServerRevision)
        assertNull(stored.serverRevision)
        assertEquals(1L, stored.receiptSeq)
        assertArrayEquals(original.payload, stored.payload)
        assertEquals(original.payloadSha256, stored.payloadSha256)
        val receipt = s.receipts().single()
        assertEquals(ReceiptOutcome.CONFLICT, receipt.outcome)
        assertEquals(2L, receipt.serverRevision)
        assertEquals(NextDelivery.NoneReady, s.outbox.nextDeliverable("build.a1"))
        assertEquals(Attempt.Refused(NotDeliverable.ALREADY_RESOLVED), s.outbox.markAttempt(s.first))
    }

    @Test fun `successors of a conflicted operation are held, not sent`() {
        val s = Setup()
        s.mark(s.first)
        assertTrue(s.send(s.first, ResponseOutcome.Conflict(2)) is Reconciled.Conflicted)
        assertEquals(NextDelivery.NoneReady, s.outbox.nextDeliverable("build.a1"))
        assertEquals(Attempt.Refused(NotDeliverable.BLOCKED_BY_CONFLICT), s.outbox.markAttempt(s.second))
        assertEquals(2, snapshotOf(s.store).records.size)
        assertEquals(OutboxState.PENDING, recordOf(s.store, s.second).state)
    }

    @Test fun `a conflict that names a revision at or below the expected one is refused`() {
        val s = Setup()
        s.mark(s.first)
        val before = bytesOf(s.store)
        listOf(1L, 0L, -5L).forEach { current ->
            assertEquals(Reconciled.ConflictImplausible, s.send(s.first, ResponseOutcome.Conflict(current)), "current $current")
        }
        assertArrayEquals(before, bytesOf(s.store))
        assertTrue(s.send(s.first, ResponseOutcome.Conflict(2)) is Reconciled.Conflicted)
    }

    @Test fun `an invalid-payload rejection preserves the work as a conflict`() {
        val s = Setup()
        s.mark(s.first)
        val original = recordOf(s.store, s.first)
        assertTrue(s.send(s.first, ResponseOutcome.Rejected("invalid")) is Reconciled.Conflicted)
        val stored = recordOf(s.store, s.first)
        assertEquals(OutboxState.CONFLICT, stored.state)
        assertEquals(ConflictReason.REJECTED_INVALID, stored.conflictReason)
        assertNull(stored.conflictServerRevision)
        assertNull(stored.serverRevision)
        assertArrayEquals(original.payload, stored.payload)
        val receipt = s.receipts().single()
        assertEquals(ReceiptOutcome.REJECTED, receipt.outcome)
        assertNull(receipt.serverRevision)
        assertEquals(NextDelivery.NoneReady, s.outbox.nextDeliverable("build.a1"))
    }
}
