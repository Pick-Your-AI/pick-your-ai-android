package ai.pickyour.core.drafts

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Work behind a conflict can never be sent, so it is neither accepted nor counted as work still to finish. */
class OutboxConflictHoldTest {
    private fun conflictOn(outbox: DurableOutbox, key: String) {
        assertTrue(outbox.markAttempt(key) is Attempt.Marked)
        assertTrue(outbox.apply(OutboxResponse(key, ResponseOutcome.Conflict(9))) is Reconciled.Conflicted)
    }

    @Test fun `a new record behind a conflict head is refused and nothing is stored`() {
        val store = InMemoryOutboxStore()
        val outbox = enabled(store)
        val key = queued(outbox.enqueue(req())).operationId
        conflictOn(outbox, key)
        val before = bytesOf(store)
        val result = outbox.enqueue(req(local = 2, expected = 2))
        assertFalse(result is Enqueue.Queued, "$result")
        assertEquals(Enqueue.Invalid(EnqueueRefusal.BLOCKED_BY_CONFLICT), result)
        assertArrayEquals(before, bytesOf(store))
    }

    @Test fun `a record queued before the conflict stays held and is not counted as work to finish`() {
        // Budget for two chained records and one more build once the first record has conflicted.
        val store = InMemoryOutboxStore(8L, null, OutboxLimits.MAX_SNAPSHOT_BYTES)
        val outbox = enabled(store)
        val first = queued(outbox.enqueue(req(local = 1, expected = 1))).operationId
        queued(outbox.enqueue(req(local = 2, expected = 2)))
        conflictOn(outbox, first)
        assertTrue(outbox.enqueue(req(build = "build.b1")) is Enqueue.Queued, "another build still has room")
    }

    @Test fun `repeating an enqueue behind a conflict returns the stored record`() {
        val outbox = enabled(InMemoryOutboxStore())
        val first = queued(outbox.enqueue(req(local = 1, expected = 1))).operationId
        val second = queued(outbox.enqueue(req(local = 2, expected = 2)))
        conflictOn(outbox, first)
        val again = outbox.enqueue(req(local = 2, expected = 2))
        assertTrue(again is Enqueue.Existing, "$again")
        assertEquals(second, (again as Enqueue.Existing).record)
    }
}
