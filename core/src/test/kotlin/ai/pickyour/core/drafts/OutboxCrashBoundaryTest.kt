package ai.pickyour.core.drafts

import ai.pickyour.core.cache.CacheWritePoint
import ai.pickyour.core.cache.VerifiedArtifactCache
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/**
 * Each test ends one simulated process (its objects are dropped) at one boundary and continues in a NEW
 * store instance on the same directory. This is a JVM simulation of process death, not a power-loss claim.
 */
class OutboxCrashBoundaryTest {
    @TempDir lateinit var root: Path
    private val server = FixtureServer().also { it.seed("build.a1", 1); it.seed("build.b1", 1) }
    private val keys = Keys()
    private fun open() = enabled(FileOutboxStore(root), keys)
    private fun answer(delivery: Delivery) = OutboxResponse(delivery.operationId, server.deliver(delivery))

    @Test fun `crash after enqueue resumes with the same key`() {
        val key = queued(open().enqueue(req())).operationId
        val next = open()
        val ready = next.nextDeliverable("build.a1") as NextDelivery.Ready
        assertEquals(key, ready.record.operationId)
        assertEquals(0, ready.record.attempts)
        val delivery = (next.markAttempt(key) as Attempt.Marked).delivery
        assertTrue(next.apply(answer(delivery)) is Reconciled.Synchronized)
        assertEquals(listOf(Triple("build.a1", key, 2L)), server.committed)
        assertEquals(1, keys.count)
    }

    @Test fun `crash after the attempt mark resends the same key`() {
        val key = queued(open().enqueue(req())).operationId
        assertTrue(open().markAttempt(key) is Attempt.Marked)
        val next = open()
        val ready = next.nextDeliverable("build.a1") as NextDelivery.Ready
        assertEquals(1, ready.record.attempts)
        assertEquals(AttemptStatus.SENT_UNCERTAIN, ready.record.attemptStatus)
        val delivery = (next.markAttempt(key) as Attempt.Marked).delivery
        assertEquals(2, delivery.attempt)
        assertTrue(next.apply(answer(delivery)) is Reconciled.Synchronized)
        assertEquals(1, server.requests)
        assertEquals(listOf(Triple("build.a1", key, 2L)), server.committed)
        assertEquals(1, keys.count)
    }

    @Test fun `crash after server commit replays instead of repeating the write`() {
        val key = queued(open().enqueue(req())).operationId
        val lost = (open().markAttempt(key) as Attempt.Marked).delivery
        server.deliver(lost) // the server commits; the answer never reaches the client
        val next = open()
        val resend = (next.markAttempt(key) as Attempt.Marked).delivery
        assertEquals(2, resend.attempt)
        assertTrue(next.apply(answer(resend)) is Reconciled.Synchronized)
        assertEquals(2, server.requests)
        assertEquals(listOf(Triple("build.a1", key, 2L)), server.committed)
        assertEquals(2L, server.head("build.a1"))
        assertEquals(1, keys.count)
    }

    @Test fun `crash after the acknowledgement is stored finds it again`() {
        val first = open()
        val key = queued(first.enqueue(req())).operationId
        val delivery = (first.markAttempt(key) as Attempt.Marked).delivery
        assertTrue(first.apply(answer(delivery)) is Reconciled.Synchronized)
        val next = open()
        assertEquals(NextDelivery.NoneReady, next.nextDeliverable("build.a1"))
        assertEquals(2L, next.evaluableRevision("build.a1"))
        val receipt = (next.view() as OutboxView.Loaded).receipts.single()
        assertEquals(1L, receipt.seq)
        assertEquals(key, receipt.operationId)
    }

    private fun applyWithWriteFailure(reply: OutboxResponse, point: CacheWritePoint): Reconciled {
        val store = FileOutboxStore(root, FileOutboxStore.RETENTION) { directory, _ ->
            VerifiedArtifactCache(directory, OutboxLimits.MAX_SNAPSHOT_BYTES) {
                if (it == point) throw IOException("injected $it")
            }
        }
        return enabled(store, keys).apply(reply)
    }

    @Test fun `a failed acknowledgement write does not advance the evaluable revision`() {
        val outbox = open()
        val key = queued(outbox.enqueue(req())).operationId
        val delivery = (outbox.markAttempt(key) as Attempt.Marked).delivery
        val reply = answer(delivery)
        assertEquals(Reconciled.Unpersisted(OutboxStorageFailure.IO_FAILURE),
            applyWithWriteFailure(reply, CacheWritePoint.POINTER_STAGED))
        val reopened = open()
        assertNull(reopened.evaluableRevision("build.a1"))
        assertTrue(reopened.apply(reply) is Reconciled.Synchronized)
        assertEquals(2L, reopened.evaluableRevision("build.a1"))
        assertEquals(listOf(Triple("build.a1", key, 2L)), server.committed)
    }

    @Test fun `an uncertain acknowledgement becomes evaluable after the directory sync`() {
        val build = "build.b1"
        val outbox = open()
        val key = queued(outbox.enqueue(req(build = build))).operationId
        val successor = queued(outbox.enqueue(req(build = build, local = 2, expected = 2))).operationId
        val delivery = (outbox.markAttempt(key) as Attempt.Marked).delivery
        val reply = answer(delivery)
        assertEquals(Reconciled.Unpersisted(null), applyWithWriteFailure(reply, CacheWritePoint.POINTER_ACTIVATED))

        val snapshotDirectory = root.toRealPath().resolve("outbox")
        var syncFails = true
        val recoveringStore = FileOutboxStore(
            root,
            { VerifiedArtifactCache(it, OutboxLimits.MAX_SNAPSHOT_BYTES, FileOutboxStore.RETENTION) },
            { directory ->
                if (syncFails && directory == snapshotDirectory) throw IOException("injected directory sync failure")
                FileChannel.open(directory, READ).use { it.force(true) }
            },
            FileOutboxStore.RETENTION,
        )
        val reopened = enabled(recoveringStore, keys)
        val failure = OutboxStorageFailure.IO_FAILURE
        assertNull(reopened.evaluableRevision(build))
        assertEquals(OutboxView.Failed(failure), reopened.view())
        assertEquals(NextDelivery.StorageFailed(failure), reopened.nextDeliverable(build))
        assertEquals(Reconciled.Unpersisted(failure), reopened.apply(reply))

        syncFails = false
        assertEquals(2L, reopened.evaluableRevision(build))
        val receipt = (reopened.view() as OutboxView.Loaded).receipts.single()
        assertEquals(key, receipt.operationId)
        assertEquals(2L, receipt.serverRevision)
        assertEquals(successor, (reopened.nextDeliverable(build) as NextDelivery.Ready).record.operationId)
        assertEquals(Reconciled.DuplicateIgnored, reopened.apply(reply))
        assertEquals(listOf(Triple(build, key, 2L)), server.committed)
    }
}
