package ai.pickyour.core.drafts

import ai.pickyour.core.cache.CacheWritePoint
import ai.pickyour.core.cache.VerifiedArtifactCache
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Each test ends one simulated process (its objects are dropped) at one boundary and continues in a NEW
 * store instance on the same directory. This is a JVM simulation of process death, not a power-loss claim.
 */
class OutboxCrashBoundaryTest {
    @TempDir lateinit var root: Path
    private val server = FixtureServer().also { it.seed("build.a1", 1); it.seed("build.b1", 1) }
    private val keys = Keys()
    private fun open(dir: Path = root) = enabled(FileOutboxStore(dir), keys)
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

    private fun acknowledgementWriteFails(point: CacheWritePoint, build: String, durable: Boolean) {
        val dir = Files.createDirectory(root.resolve(point.name))
        val normal = open(dir)
        val key = queued(normal.enqueue(req(build = build))).operationId
        val delivery = (normal.markAttempt(key) as Attempt.Marked).delivery
        val reply = answer(delivery)
        var armed = false
        val faulty = enabled(FileOutboxStore(dir) { directory ->
            VerifiedArtifactCache(directory, OutboxLimits.MAX_SNAPSHOT_BYTES) {
                if (armed && it == point) throw IOException("injected $it")
            }
        }, keys)
        armed = true
        val result = faulty.apply(reply)
        armed = false
        val expected = if (durable) Reconciled.Unpersisted(null) else Reconciled.Unpersisted(OutboxStorageFailure.IO_FAILURE)
        assertEquals(expected, result)
        val reopened = open(dir)
        // Only what is durably stored counts: a failed write evaluates nothing, an activated one is real.
        assertEquals(if (durable) 2L else null, reopened.evaluableRevision(build))
        val retry = reopened.apply(reply)
        if (durable) assertEquals(Reconciled.DuplicateIgnored, retry) else assertTrue(retry is Reconciled.Synchronized)
        assertEquals(2L, reopened.evaluableRevision(build))
        assertEquals(1, server.committed.count { it.first == build })
    }

    @Test fun `a failed acknowledgement write does not advance the evaluable revision`() =
        acknowledgementWriteFails(CacheWritePoint.POINTER_STAGED, "build.a1", durable = false)

    @Test fun `an uncertain acknowledgement write is recovered by the retried duplicate`() =
        acknowledgementWriteFails(CacheWritePoint.POINTER_ACTIVATED, "build.b1", durable = true)
}
