package ai.pickyour.core.drafts

import ai.pickyour.core.drafts.OutboxFixtures.record
import ai.pickyour.core.drafts.OutboxFixtures.snapshot
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class DurableOutboxTest {
    @TempDir lateinit var root: Path

    private fun ack(id: String, revision: Long) = OutboxResponse(id, ResponseOutcome.Acknowledged(revision))
    private fun invalid(reason: EnqueueRefusal) = Enqueue.Invalid(reason)

    @Test fun `a facade built with defaults refuses to enqueue`() {
        val store = FaultyStore(InMemoryOutboxStore())
        assertEquals(Enqueue.Disabled, DurableOutbox(store).enqueue(req()))
        assertEquals(listOf(RemoteWrites.DISABLED, RemoteWrites.ENABLED), RemoteWrites.entries.toList())
        assertEquals(0, store.reads + store.writes)
    }

    @Test fun `disabled enqueue leaves the directory empty and the fake store unwritten`() {
        val counting = FaultyStore(InMemoryOutboxStore())
        assertEquals(Enqueue.Disabled, DurableOutbox(counting, RemoteWrites.DISABLED).enqueue(req()))
        assertEquals(0, counting.reads)
        assertEquals(0, counting.writes)
        assertEquals(Enqueue.Disabled, DurableOutbox(FileOutboxStore(root), RemoteWrites.DISABLED).enqueue(req()))
        Files.list(root).use { assertEquals(0L, it.count()) }
    }

    @Test fun `disabled mode leaves an existing outbox byte for byte unchanged`() {
        val store = FileOutboxStore(root)
        val on = enabled(store)
        val key = queued(on.enqueue(req())).operationId
        assertTrue(on.markAttempt(key) is Attempt.Marked)
        assertTrue(on.apply(ack(key, 2)) is Reconciled.Synchronized)
        val before = bytesOf(store)
        val off = DurableOutbox(store, RemoteWrites.DISABLED)
        assertEquals(NextDelivery.Disabled, off.nextDeliverable("build.a1"))
        assertEquals(Attempt.Disabled, off.markAttempt(key))
        assertEquals(Reconciled.Disabled, off.apply(ack(key, 2)))
        assertEquals(OutboxView.Disabled, off.view())
        assertNull(off.evaluableRevision("build.a1"))
        assertArrayEquals(before, bytesOf(store))
    }

    @Test fun `enqueue reports queued only after the write completed`() {
        val inner = InMemoryOutboxStore()
        val faulty = FaultyStore(inner)
        val outbox = enabled(faulty)
        faulty.failWrites = OutboxStorageFailure.IO_FAILURE
        assertEquals(Enqueue.StorageFailed(OutboxStorageFailure.IO_FAILURE), outbox.enqueue(req()))
        assertEquals(0, snapshotOf(inner).records.size)
        faulty.failWrites = null
        val record = queued(outbox.enqueue(req()))
        assertEquals(OutboxState.PENDING, recordOf(inner, record.operationId).state)
        assertEquals(record, recordOf(inner, record.operationId))
    }

    @Test fun `an uncertain enqueue is deduplicated on retry`() {
        val inner = InMemoryOutboxStore()
        val faulty = FaultyStore(inner)
        val keys = Keys()
        val outbox = enabled(faulty, keys)
        faulty.uncertainWrites = true
        assertEquals(Enqueue.Uncertain, outbox.enqueue(req()))
        faulty.uncertainWrites = false
        val again = outbox.enqueue(req()) as Enqueue.Existing
        assertEquals("key-1", again.record.operationId)
        assertEquals(1, snapshotOf(inner).records.size)
        assertEquals(1, keys.count)
    }

    @Test fun `the key never changes across attempts or reopen`() {
        val keys = Keys()
        val key = queued(enabled(FileOutboxStore(root), keys).enqueue(req())).operationId
        repeat(3) { n ->
            val reopened = enabled(FileOutboxStore(root), keys)
            val delivery = (reopened.markAttempt(key) as Attempt.Marked).delivery
            assertEquals(key, delivery.operationId)
            assertEquals(n + 1, delivery.attempt)
            val stored = recordOf(FileOutboxStore(root), key)
            assertEquals(n + 1, stored.attempts)
            assertEquals(AttemptStatus.SENT_UNCERTAIN, stored.attemptStatus)
        }
        assertEquals(1, keys.count)
    }

    @Test fun `two logical operations never share a key`() {
        val outbox = enabled(InMemoryOutboxStore())
        val a = queued(outbox.enqueue(req(build = "build.a1")))
        val b = queued(outbox.enqueue(req(build = "build.b1")))
        assertNotEquals(a.operationId, b.operationId)
        val repeating = InMemoryOutboxStore()
        val same = DurableOutbox(repeating, RemoteWrites.ENABLED) { "same" }
        queued(same.enqueue(req(build = "build.a1")))
        assertEquals(invalid(EnqueueRefusal.KEY_COLLISION), same.enqueue(req(build = "build.b1")))
        assertEquals(1, snapshotOf(repeating).records.size)
    }

    @Test fun `only a fully identical request is the same operation`() {
        val payload = OutboxBuilds.candidate("build.a1", 2)
        fun seeded(stored: OutboxRecord) = InMemoryOutboxStore().also {
            assertTrue(it.write(null, snapshot(stored)) is OutboxWrite.Written)
        }
        fun stored(build: String = "build.a1", local: Long = 1L, expected: Long = 1L, bytes: ByteArray = payload) =
            record(id = "seed", build = build, local = local, expected = expected, payload = bytes)
        val identical = enabled(seeded(stored())).enqueue(req(local = 1, expected = 1))
        assertEquals("seed", (identical as Enqueue.Existing).record.operationId)
        // The kind cannot differ alone: a create is exactly an expected revision of zero.
        val differs = mapOf(
            "build id" to seeded(stored(build = "build.zz")),
            "expected revision" to seeded(stored(expected = 2)),
            "local revision" to seeded(stored(local = 2)),
            "payload" to seeded(stored(bytes = OutboxBuilds.candidate("build.a1", 2, "another name"))),
        )
        differs.forEach { (field, store) ->
            val result = enabled(store).enqueue(req(local = 1, expected = 1))
            assertFalse(result is Enqueue.Existing, "a request differing only in $field is a new operation")
        }
    }

    @Test fun `create starts at zero and replace starts at one or more`() {
        fun result(kind: OutboxOperationKind, expected: Long, local: Long = 1L) =
            enabled(InMemoryOutboxStore()).enqueue(req(kind = kind, expected = expected, local = local))
        assertTrue(result(OutboxOperationKind.CREATE, 0) is Enqueue.Queued)
        assertEquals(invalid(EnqueueRefusal.EXPECTED_REVISION), result(OutboxOperationKind.CREATE, 1))
        assertEquals(invalid(EnqueueRefusal.EXPECTED_REVISION), result(OutboxOperationKind.REPLACE, 0))
        assertTrue(result(OutboxOperationKind.REPLACE, 1) is Enqueue.Queued)
        assertEquals(invalid(EnqueueRefusal.EXPECTED_REVISION), result(OutboxOperationKind.REPLACE, -1))
        assertEquals(invalid(EnqueueRefusal.BAD_LOCAL_REVISION), result(OutboxOperationKind.REPLACE, 1, local = -1))
        assertTrue(result(OutboxOperationKind.REPLACE, 1, local = 0) is Enqueue.Queued)
    }

    @Test fun `the candidate build must carry the next revision`() {
        listOf(1L to false, 2L to true, 3L to false).forEach { (revision, accepted) ->
            val result = enabled(InMemoryOutboxStore()).enqueue(req(expected = 1, revision = revision))
            if (accepted) assertTrue(result is Enqueue.Queued, "revision $revision")
            else assertEquals(invalid(EnqueueRefusal.REVISION_MISMATCH), result, "revision $revision")
        }
    }

    @Test fun `the candidate build id must equal the record's build id`() {
        fun result(build: String) = enabled(InMemoryOutboxStore()).enqueue(
            EnqueueRequest(build, OutboxOperationKind.REPLACE, 1, 1, OutboxBuilds.candidate("build.a1", 2)))
        assertTrue(result("build.a1") is Enqueue.Queued)
        assertEquals(invalid(EnqueueRefusal.IDENTITY_MISMATCH), result("build.a2"))
        assertEquals(invalid(EnqueueRefusal.IDENTITY_MISMATCH), result(""))
        assertEquals(invalid(EnqueueRefusal.IDENTITY_MISMATCH), result("BUILD.A1"))
    }

    @Test fun `payload size and decodability are refused with distinct reasons`() {
        fun result(bytes: ByteArray) = enabled(InMemoryOutboxStore()).enqueue(
            EnqueueRequest("build.a1", OutboxOperationKind.REPLACE, 1, 1, bytes))
        assertEquals(invalid(EnqueueRefusal.BAD_PAYLOAD), result(ByteArray(OutboxLimits.MAX_PAYLOAD_BYTES) { 'x'.code.toByte() }))
        assertEquals(invalid(EnqueueRefusal.LIMIT_EXCEEDED), result(ByteArray(OutboxLimits.MAX_PAYLOAD_BYTES + 1) { 'x'.code.toByte() }))
        assertEquals(invalid(EnqueueRefusal.BAD_PAYLOAD), result(ByteArray(0)))
        assertTrue(result(OutboxBuilds.candidate("build.a1", 2)) is Enqueue.Queued)
    }

    @Test fun `only the head of a build's queue is deliverable`() {
        val outbox = enabled(InMemoryOutboxStore())
        val first = queued(outbox.enqueue(req(local = 1, expected = 1))).operationId
        val second = queued(outbox.enqueue(req(local = 2, expected = 2))).operationId
        assertEquals(first, (outbox.nextDeliverable("build.a1") as NextDelivery.Ready).record.operationId)
        assertEquals(Attempt.Refused(NotDeliverable.NOT_AT_HEAD), outbox.markAttempt(second))
        assertTrue(outbox.markAttempt(first) is Attempt.Marked)
        assertTrue(outbox.apply(ack(first, 2)) is Reconciled.Synchronized)
        assertEquals(second, (outbox.nextDeliverable("build.a1") as NextDelivery.Ready).record.operationId)
        assertEquals(NextDelivery.NoneReady, outbox.nextDeliverable("build.zz"))
    }

    @Test fun `a conflict on one build does not block another build`() {
        val outbox = enabled(InMemoryOutboxStore())
        val a = queued(outbox.enqueue(req(build = "build.a1"))).operationId
        val b = queued(outbox.enqueue(req(build = "build.b1"))).operationId
        assertTrue(outbox.markAttempt(a) is Attempt.Marked)
        assertTrue(outbox.apply(OutboxResponse(a, ResponseOutcome.Conflict(2))) is Reconciled.Conflicted)
        assertEquals(NextDelivery.NoneReady, outbox.nextDeliverable("build.a1"))
        assertEquals(b, (outbox.nextDeliverable("build.b1") as NextDelivery.Ready).record.operationId)
    }

    @Test fun `a successor must extend its predecessor by exactly one`() {
        fun after(local: Long, expected: Long): Enqueue {
            val outbox = enabled(InMemoryOutboxStore())
            queued(outbox.enqueue(req(local = 1, expected = 1)))
            return outbox.enqueue(req(local = local, expected = expected))
        }
        assertTrue(after(2, 2) is Enqueue.Queued)
        assertEquals(invalid(EnqueueRefusal.EXPECTED_NOT_CONSECUTIVE), after(2, 1))
        assertEquals(invalid(EnqueueRefusal.EXPECTED_NOT_CONSECUTIVE), after(2, 3))
        assertEquals(invalid(EnqueueRefusal.LOCAL_REVISION_NOT_MONOTONIC), after(1, 2))
        assertEquals(invalid(EnqueueRefusal.LOCAL_REVISION_NOT_MONOTONIC), after(0, 2))
        assertTrue(after(3, 2) is Enqueue.Queued)
        val overflow = enabled(InMemoryOutboxStore()).enqueue(req(expected = Long.MAX_VALUE, revision = 2))
        assertEquals(invalid(EnqueueRefusal.LIMIT_EXCEEDED), overflow)
    }

    @Test fun `an uncertain enqueue that stored nothing says so and the retry queues exactly one record`() {
        val inner = InMemoryOutboxStore()
        val faulty = FaultyStore(inner)
        val keys = Keys()
        val outbox = enabled(faulty, keys)
        faulty.uncertainWithoutWriting = true
        assertEquals(Enqueue.NotStored, outbox.enqueue(req()))
        assertEquals(0, snapshotOf(inner).records.size)
        faulty.uncertainWithoutWriting = false
        val record = queued(outbox.enqueue(req()))
        assertEquals("key-2", record.operationId)
        assertEquals(1, snapshotOf(inner).records.size)
        assertEquals(record, recordOf(inner, record.operationId))
    }

    @Test fun `an uncertain enqueue stays uncertain when the re-read finds the record or cannot read`() {
        val inner = InMemoryOutboxStore()
        val faulty = FaultyStore(inner)
        val outbox = enabled(faulty)
        faulty.uncertainWrites = true
        assertEquals(Enqueue.Uncertain, outbox.enqueue(req()))
        assertEquals(1, snapshotOf(inner).records.size)
        faulty.uncertainWrites = false
        faulty.uncertainWithoutWriting = true
        faulty.failReadAfterUncertain = true
        assertEquals(Enqueue.Uncertain, outbox.enqueue(req(local = 2, expected = 2)))
        assertEquals(1, snapshotOf(inner).records.size)
    }

    @Test fun `a delivery is handed out only after the attempt is stored`() {
        val inner = InMemoryOutboxStore()
        val faulty = FaultyStore(inner)
        val outbox = enabled(faulty)
        val key = queued(outbox.enqueue(req())).operationId
        faulty.failWrites = OutboxStorageFailure.IO_FAILURE
        assertEquals(Attempt.StorageFailed(OutboxStorageFailure.IO_FAILURE), outbox.markAttempt(key))
        assertEquals(0, recordOf(inner, key).attempts)
        faulty.failWrites = null
        val delivery = (outbox.markAttempt(key) as Attempt.Marked).delivery
        val stored = recordOf(inner, key)
        assertEquals(1, stored.attempts)
        assertEquals(AttemptStatus.SENT_UNCERTAIN, stored.attemptStatus)
        assertEquals(1, delivery.attempt)
        assertEquals(Attempt.Refused(NotDeliverable.UNKNOWN_OPERATION), outbox.markAttempt("nope"))
    }

    @Test fun `the evaluable revision moves only with durable acknowledgements`() {
        val inner = InMemoryOutboxStore()
        val faulty = FaultyStore(inner)
        val outbox = enabled(faulty)
        assertNull(outbox.evaluableRevision("build.a1"))
        val first = queued(outbox.enqueue(req(local = 1, expected = 1))).operationId
        val second = queued(outbox.enqueue(req(local = 2, expected = 2))).operationId
        assertTrue(outbox.markAttempt(first) is Attempt.Marked)
        assertTrue(outbox.apply(ack(first, 2)) is Reconciled.Synchronized)
        assertEquals(2L, outbox.evaluableRevision("build.a1"))
        assertTrue(outbox.markAttempt(second) is Attempt.Marked)
        faulty.failWrites = OutboxStorageFailure.IO_FAILURE
        assertEquals(Reconciled.Unpersisted(OutboxStorageFailure.IO_FAILURE), outbox.apply(ack(second, 3)))
        assertEquals(2L, outbox.evaluableRevision("build.a1"))
        faulty.failWrites = null
        assertTrue(outbox.apply(OutboxResponse(second, ResponseOutcome.TimedOut)) is Reconciled.StillPending)
        assertEquals(Reconciled.DuplicateIgnored, outbox.apply(ack(first, 2)))
        assertEquals(2L, outbox.evaluableRevision("build.a1"))
        assertTrue(outbox.apply(OutboxResponse(second, ResponseOutcome.Conflict(4))) is Reconciled.Conflicted)
        assertEquals(2L, outbox.evaluableRevision("build.a1"))
        assertEquals(2L, enabled(inner).evaluableRevision("build.a1"))
    }

    private fun synced(count: Int, build: String = "build.a1", firstReceipt: Long = 1L) = (1..count).map { k ->
        record(id = "s$k", build = build, local = k.toLong(), expected = k.toLong(), state = OutboxState.SYNCHRONIZED,
            attempts = 1, serverRevision = k + 1L, receiptSeq = firstReceipt + k - 1)
    }

    @Test fun `the outbox is bounded and prunes only acknowledged records`() {
        val limit = OutboxLimits.MAX_RECORDS
        // 64 pending records: nothing may be dropped, so the next one is refused and nothing changes.
        val full = InMemoryOutboxStore().also {
            it.write(null, snapshot(*(1..limit).map { n -> record(id = "p$n", build = "build.p$n") }.toTypedArray()))
        }
        val before = bytesOf(full)
        assertEquals(invalid(EnqueueRefusal.LIMIT_EXCEEDED), enabled(full).enqueue(req()))
        assertArrayEquals(before, bytesOf(full))
        // One short of the limit: accepted, and the result sits exactly at the limit.
        val almost = InMemoryOutboxStore().also {
            it.write(null, snapshot(*(1 until limit).map { n -> record(id = "p$n", build = "build.p$n") }.toTypedArray()))
        }
        assertTrue(enabled(almost).enqueue(req()) is Enqueue.Queued)
        assertEquals(limit, snapshotOf(almost).records.size)
        // Every record acknowledged and each the latest of its own build: none may be pruned.
        val latest = InMemoryOutboxStore().also {
            it.write(null, snapshot(*(1..limit).map { n -> record(id = "b$n", build = "build.b$n", state = OutboxState.SYNCHRONIZED,
                attempts = 1, serverRevision = 2, receiptSeq = n.toLong()) }.toTypedArray()))
        }
        assertEquals(invalid(EnqueueRefusal.LIMIT_EXCEEDED), enabled(latest).enqueue(req()))
        // A full outbox prunes the oldest acknowledged record that is not its build's latest; a conflict and a pending record stay.
        val conflict = record(id = "c1", build = "build.zz", state = OutboxState.CONFLICT, attempts = 1,
            conflictReason = ConflictReason.REVISION_CONFLICT, conflictServerRevision = 5, receiptSeq = 1)
        val pending = record(id = "p1", build = "build.yy")
        val mixed = InMemoryOutboxStore().also {
            it.write(null, snapshot(conflict, *synced(limit - 2, firstReceipt = 2).toTypedArray(), pending))
        }
        val added = queued(enabled(mixed).enqueue(req(local = limit - 1L, expected = limit - 1L)))
        val ids = snapshotOf(mixed).records.map { it.operationId }
        assertEquals(limit, ids.size)
        assertFalse("s1" in ids, "the oldest acknowledged record is pruned")
        assertTrue(listOf("c1", "p1", "s${limit - 2}", added.operationId).all { it in ids }, "$ids")
    }

    @Test fun `receipt sequence numbers only increase, across reopen`() {
        val outbox = enabled(FileOutboxStore(root))
        val ids = (1..3).map { n -> queued(outbox.enqueue(req(local = n.toLong(), expected = n.toLong()))).operationId }
        ids.forEachIndexed { index, id ->
            val reopened = enabled(FileOutboxStore(root))
            assertTrue(reopened.markAttempt(id) is Attempt.Marked)
            val response = if (index < 2) ack(id, index + 2L) else OutboxResponse(id, ResponseOutcome.Conflict(9))
            assertFalse(reopened.apply(response) is Reconciled.Unpersisted, "response $index")
        }
        val view = enabled(FileOutboxStore(root)).view() as OutboxView.Loaded
        assertEquals(listOf(1L, 2L, 3L), view.receipts.map { it.seq })
        assertEquals(4L, snapshotOf(FileOutboxStore(root)).nextReceiptSeq)
    }
}
