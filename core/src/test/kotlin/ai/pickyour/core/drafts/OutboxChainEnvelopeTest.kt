package ai.pickyour.core.drafts

import ai.pickyour.core.drafts.OutboxFixtures.record
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Decode checks each build's records against each other, not only one record at a time. */
class OutboxChainEnvelopeTest {
    private fun synced(id: String, local: Long, expected: Long, receipt: Long, build: String = "build-1") = record(
        id = id, build = build, local = local, expected = expected, state = OutboxState.SYNCHRONIZED, attempts = 1,
        serverRevision = expected + 1, receiptSeq = receipt)

    private fun pending(id: String, local: Long, expected: Long, build: String = "build-1") =
        record(id = id, build = build, local = local, expected = expected)

    private fun conflict(id: String, local: Long, expected: Long, receipt: Long, serverRevision: Long = expected + 1) = record(
        id = id, local = local, expected = expected, state = OutboxState.CONFLICT, attempts = 1,
        conflictReason = ConflictReason.REVISION_CONFLICT, conflictServerRevision = serverRevision, receiptSeq = receipt)

    private fun decoded(vararg records: OutboxRecord) =
        OutboxEnvelope.decode(OutboxEnvelope.encode(OutboxSnapshot(records.toList(), 10)))

    private fun refused(label: String, vararg records: OutboxRecord) {
        val failure = assertThrows(OutboxEnvelopeFailure::class.java, { decoded(*records) }, label)
        assertEquals(OutboxStorageFailure.CORRUPT, failure.reason, label)
    }

    @Test fun `a chain that enqueue and apply could produce decodes`() {
        assertEquals(4, decoded(synced("a", 1, 1, 1), synced("b", 2, 2, 2), conflict("c", 3, 3, 3), pending("d", 4, 4)).records.size)
        assertEquals(2, decoded(synced("a", 7, 5, 4), pending("b", 9, 6)).records.size)
        assertEquals(4, decoded(synced("a", 1, 1, 1), pending("x", 1, 1, "build-2"), synced("b", 2, 2, 2), pending("y", 2, 2, "build-2")).records.size)
    }

    @Test fun `a record resolved behind an unresolved one is refused`() {
        refused("synchronized after pending", pending("a", 1, 1), synced("b", 2, 2, 1))
        refused("synchronized after conflict", conflict("a", 1, 1, 1), synced("b", 2, 2, 2))
        refused("a second conflict behind a conflict", conflict("a", 1, 1, 1), conflict("b", 2, 2, 2))
    }

    @Test fun `expected revisions that are not consecutive are refused`() {
        refused("gap", pending("a", 1, 1), pending("b", 2, 3))
        refused("repeat", pending("a", 1, 1), pending("b", 2, 1))
    }

    @Test fun `local revisions that do not increase are refused`() {
        refused("equal", pending("a", 2, 1), pending("b", 2, 2))
        refused("lower", pending("a", 3, 1), pending("b", 2, 2))
    }

    @Test fun `receipts that go backwards along a build are refused`() {
        refused("backwards", synced("a", 1, 1, 2), synced("b", 2, 2, 1))
    }

    @Test fun `the same identity under two keys is refused`() {
        refused("duplicate", pending("a", 1, 1), pending("b", 1, 1))
    }

    @Test fun `a revision conflict that names no newer revision is refused`() {
        refused("equal to expected", conflict("a", 1, 3, 1, serverRevision = 3))
        refused("below expected", conflict("a", 1, 3, 1, serverRevision = 2))
    }
}
