package ai.pickyour.core.drafts

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Retries may not use up the room that resolving a sent record needs: a delivery handed out can always be answered. */
class OutboxAttemptReserveTest {
    private fun ack(id: String, revision: Long) = OutboxResponse(id, ResponseOutcome.Acknowledged(revision))

    @Test fun `repeated retries of one record never leave a sent record that cannot be resolved`() {
        // Three writes: the enqueue, the first attempt and the resolving write.
        val store = InMemoryOutboxStore(3L, null, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val outbox = enabled(store)
        val key = queued(outbox.enqueue(req())).operationId
        assertTrue(outbox.markAttempt(key) is Attempt.Marked)
        repeat(5) { assertFalse(outbox.markAttempt(key) is Attempt.Marked, "retry $it") }
        assertTrue(outbox.apply(ack(key, 2)) is Reconciled.Synchronized)
        assertEquals(OutboxState.SYNCHRONIZED, snapshotOf(store).records.single().state)
    }

    @Test fun `retries of one record leave room for the others to be sent and resolved`() {
        // Enqueue 1 (3 writes needed), enqueue 2 (5 needed): six writes in all.
        val store = InMemoryOutboxStore(6L, null, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val outbox = enabled(store)
        val a = queued(outbox.enqueue(req(build = "build.a1"))).operationId
        val b = queued(outbox.enqueue(req(build = "build.b1"))).operationId
        assertTrue(outbox.markAttempt(a) is Attempt.Marked)
        repeat(5) { outbox.markAttempt(a) }
        assertTrue(outbox.markAttempt(b) is Attempt.Marked, "the other record can still be sent")
        assertTrue(outbox.apply(ack(a, 2)) is Reconciled.Synchronized, "first record resolves")
        assertTrue(outbox.apply(ack(b, 2)) is Reconciled.Synchronized, "second record resolves")
    }

    @Test fun `a first attempt is never refused for room that its own enqueue reserved`() {
        val store = InMemoryOutboxStore(3L, null, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val outbox = enabled(store)
        val key = queued(outbox.enqueue(req())).operationId
        assertTrue(outbox.markAttempt(key) is Attempt.Marked)
    }
}
