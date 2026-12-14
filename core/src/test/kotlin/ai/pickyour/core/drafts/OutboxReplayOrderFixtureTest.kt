package ai.pickyour.core.drafts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Local queue observation only; no transport or service is involved. */
class OutboxReplayOrderFixtureTest {
    @TempDir lateinit var root: Path
    @Test fun `reopening after an uncertain attempt replays the head before its successors`() {
        val ids = listOf("fictional-first", "fictional-second", "fictional-third").iterator()
        fun open() = DurableOutbox(FileOutboxStore(root), RemoteWrites.ENABLED) { ids.next() }
        val initial = open()
        val queuedIds = (1L..3L).map { revision ->
            queued(initial.enqueue(req(local = revision, expected = revision))).operationId
        }
        assertEquals(listOf("fictional-first", "fictional-second", "fictional-third"), queuedIds)
        assertTrue(initial.markAttempt(queuedIds.first()) is Attempt.Marked)

        val replay = open()
        assertEquals(Attempt.Refused(NotDeliverable.NOT_AT_HEAD), replay.markAttempt(queuedIds[1]))
        assertEquals(Attempt.Refused(NotDeliverable.NOT_AT_HEAD), replay.markAttempt(queuedIds[2]))
        val observed = mutableListOf<String>()
        for ((index, id) in queuedIds.withIndex()) {
            val ready = replay.nextDeliverable("build.a1") as NextDelivery.Ready
            observed += ready.record.operationId
            assertEquals(id, ready.record.operationId)
            assertEquals(if (index == 0) AttemptStatus.SENT_UNCERTAIN else AttemptStatus.NOT_ATTEMPTED, ready.record.attemptStatus)
            val delivery = (replay.markAttempt(id) as Attempt.Marked).delivery
            assertEquals(id, delivery.operationId)
            assertEquals(if (index == 0) 2 else 1, delivery.attempt)
            assertTrue(replay.apply(OutboxResponse(id, ResponseOutcome.Acknowledged(index + 2L))) is Reconciled.Synchronized)
        }
        assertEquals(queuedIds, observed)
        assertEquals(NextDelivery.NoneReady, replay.nextDeliverable("build.a1"))
    }
}
