package ai.pickyour.core.drafts

import ai.pickyour.core.drafts.OutboxFixtures.bytes
import ai.pickyour.core.drafts.OutboxFixtures.record
import ai.pickyour.core.drafts.OutboxFixtures.snapshot
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Modifier
import java.nio.file.Path
import java.util.Base64

class OutboxEnvelopeTest {
    @TempDir lateinit var root: Path
    private val mapper = ObjectMapper()
    private val base = snapshot(record())

    private fun tree(snapshot: OutboxSnapshot = base) = mapper.readTree(OutboxEnvelope.encode(snapshot)) as ObjectNode
    private fun decode(node: ObjectNode) = OutboxEnvelope.decode(mapper.writeValueAsBytes(node))
    private fun first(node: ObjectNode) = node[OutboxEnvelope.RECORDS_KEY][0] as ObjectNode
    private fun change(label: String, edit: (ObjectNode) -> Unit): Pair<String, (ObjectNode) -> Unit> = label to edit
    private fun reason(block: () -> Unit): OutboxStorageFailure =
        assertThrows(OutboxEnvelopeFailure::class.java) { block() }.reason

    private fun assertFields(want: OutboxRecord, got: OutboxRecord) = assertAll("fields of ${want.operationId}",
        { assertEquals(want.operationId, got.operationId, "operation_id") },
        { assertEquals(want.buildId, got.buildId, "build_id") },
        { assertEquals(want.kind, got.kind, "kind") },
        { assertEquals(want.localRevision, got.localRevision, "local_revision") },
        { assertEquals(want.expectedServerRevision, got.expectedServerRevision, "expected_server_revision") },
        { assertArrayEquals(want.payload, got.payload, "payload") },
        { assertEquals(want.payloadSha256, got.payloadSha256, "payload_sha256") },
        { assertEquals(want.state, got.state, "state") },
        { assertEquals(want.attempts, got.attempts, "attempts") },
        { assertEquals(want.attemptStatus, got.attemptStatus, "attempt_status") },
        { assertEquals(want.serverRevision, got.serverRevision, "server_revision") },
        { assertEquals(want.conflictReason, got.conflictReason, "conflict_reason") },
        { assertEquals(want.conflictServerRevision, got.conflictServerRevision, "conflict_server_revision") },
        { assertEquals(want.receiptSeq, got.receiptSeq, "receipt_seq") },
    )

    @Test fun `every field of a record survives a new store instance`() {
        val records = listOf(
            record(id = "op-a", build = "build-a", local = 7, expected = 3, attempts = 2),
            record(id = "op-b", build = "build-b", local = 9, expected = 1, attempts = 1, state = OutboxState.SYNCHRONIZED, serverRevision = 2, receiptSeq = 1),
            record(id = "op-c", build = "build-c", local = 4, expected = 5, attempts = 1, state = OutboxState.CONFLICT,
                conflictReason = ConflictReason.REVISION_CONFLICT, conflictServerRevision = 8, receiptSeq = 2),
            record(id = "op-d", build = "build-d", local = 2, expected = 2, attempts = 3, state = OutboxState.CONFLICT,
                conflictReason = ConflictReason.REJECTED_INVALID, receiptSeq = 3),
            record(id = "op-e", build = "build-e", kind = OutboxOperationKind.CREATE, local = 0, expected = 0, payload = bytes("{\"create\":true}")),
        )
        val written = snapshot(*records.toTypedArray(), next = 4)
        val result = FileOutboxStore(root).write(null, written)
        assertTrue(result is OutboxWrite.Written, "$result")
        val reopened = FileOutboxStore(root).read() as OutboxRead.Loaded
        assertEquals(4L, reopened.snapshot.nextReceiptSeq)
        assertEquals(records.size, reopened.snapshot.records.size)
        records.zip(reopened.snapshot.records).forEach { (want, got) -> assertFields(want, got) }
        assertEquals(written, reopened.snapshot)
    }

    @Test fun `the envelope carries exactly the record's properties`() {
        val getters = OutboxRecord::class.java.declaredMethods
            .filter { it.name.startsWith("get") && it.parameterCount == 0 && !it.isSynthetic && Modifier.isPublic(it.modifiers) }
            .map { it.name.removePrefix("get").replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase() }
            .toSet()
        assertEquals(OutboxEnvelope.RECORD_KEYS, getters)
    }

    @Test fun `an unknown key at the root or in a record is refused`() {
        val atRoot = tree().also { it.put("extra", 1) }
        assertEquals(OutboxStorageFailure.CORRUPT, reason { decode(atRoot) })
        val inRecord = tree().also { first(it).put("extra", 1) }
        assertEquals(OutboxStorageFailure.CORRUPT, reason { decode(inRecord) })
    }

    @Test fun `every missing key and a wrongly typed value is refused`() {
        OutboxEnvelope.RECORD_KEYS.forEach { key ->
            val node = tree().also { first(it).remove(key) }
            assertEquals(OutboxStorageFailure.CORRUPT, reason { decode(node) }, "missing record key $key")
        }
        OutboxEnvelope.ROOT_KEYS.forEach { key ->
            val node = tree().also { it.remove(key) }
            assertEquals(OutboxStorageFailure.CORRUPT, reason { decode(node) }, "missing root key $key")
        }
        val wrong = listOf(
            change("attempts as text") { first(it).put("attempts", "x") },
            change("operation_id as number") { first(it).put("operation_id", 5) },
            change("local_revision fractional") { first(it).put("local_revision", 1.5) },
            change("negative local_revision") { first(it).put("local_revision", -1) },
            change("unknown state") { first(it).put("state", "NOPE") },
            change("payload not base64") { first(it).put("payload", "!!!") },
            change("records not an array") { it.put(OutboxEnvelope.RECORDS_KEY, "x") },
        )
        wrong.forEach { (label, change) ->
            val node = tree().also(change)
            assertEquals(OutboxStorageFailure.CORRUPT, reason { decode(node) }, label)
        }
    }

    @Test fun `unsupported format and oversize envelope are refused`() {
        assertEquals(base, OutboxEnvelope.decode(OutboxEnvelope.encode(base)))
        listOf(2, 0, -1, 99).forEach { version ->
            val node = tree().also { it.put(OutboxEnvelope.VERSION_KEY, version) }
            assertEquals(OutboxStorageFailure.UNSUPPORTED_VERSION, reason { decode(node) }, "format $version")
        }
        val size = OutboxEnvelope.encode(base).size
        assertEquals(size, OutboxEnvelope.encode(base, size).size)
        assertEquals(OutboxStorageFailure.LIMIT_EXCEEDED, reason { OutboxEnvelope.encode(base, size - 1) })
    }

    @Test fun `a stored payload that does not match its hash is refused`() {
        val node = tree().also { first(it).put("payload", Base64.getEncoder().encodeToString(bytes("{\"n\":2}"))) }
        assertEquals(OutboxStorageFailure.CORRUPT, reason { decode(node) })
    }

    @Test fun `field combinations that contradict the state are refused`() {
        val cases = mapOf(
            "pending with a server revision" to record(serverRevision = 2),
            "pending with a receipt" to record(receiptSeq = 1),
            "synchronized with the wrong revision" to record(state = OutboxState.SYNCHRONIZED, attempts = 1, serverRevision = 5, receiptSeq = 1),
            "synchronized without a receipt" to record(state = OutboxState.SYNCHRONIZED, attempts = 1, serverRevision = 2),
            "synchronized with a conflict reason" to record(state = OutboxState.SYNCHRONIZED, attempts = 1, serverRevision = 2,
                receiptSeq = 1, conflictReason = ConflictReason.REJECTED_INVALID),
            "conflict without a reason" to record(state = OutboxState.CONFLICT, attempts = 1, receiptSeq = 1),
            "revision conflict without the server revision" to record(state = OutboxState.CONFLICT, attempts = 1, receiptSeq = 1,
                conflictReason = ConflictReason.REVISION_CONFLICT),
            "rejection with a server revision" to record(state = OutboxState.CONFLICT, attempts = 1, receiptSeq = 1,
                conflictReason = ConflictReason.REJECTED_INVALID, conflictServerRevision = 3),
            "conflict with an acknowledged revision" to record(state = OutboxState.CONFLICT, attempts = 1, receiptSeq = 1,
                conflictReason = ConflictReason.REJECTED_INVALID, serverRevision = 2),
            "create with a nonzero expected revision" to record(kind = OutboxOperationKind.CREATE, expected = 1),
            "replace with a zero expected revision" to record(expected = 0),
            "not attempted with attempts" to record(attempts = 1, attemptStatus = AttemptStatus.NOT_ATTEMPTED),
            "sent with no attempts" to record(attempts = 0, attemptStatus = AttemptStatus.SENT_UNCERTAIN),
            "empty operation id" to record(id = ""),
            "operation id one past the limit" to record(id = "k".repeat(OutboxLimits.MAX_KEY_LENGTH + 1)),
            "empty build id" to record(build = ""),
            "expected revision at the maximum" to record(expected = Long.MAX_VALUE),
        )
        cases.forEach { (label, record) ->
            val encoded = OutboxEnvelope.encode(OutboxSnapshot(listOf(record), 10))
            assertEquals(OutboxStorageFailure.CORRUPT, reason { OutboxEnvelope.decode(encoded) }, label)
        }
        val atLimit = record(id = "k".repeat(OutboxLimits.MAX_KEY_LENGTH))
        assertEquals(1, OutboxEnvelope.decode(OutboxEnvelope.encode(snapshot(atLimit))).records.size)
    }

    @Test fun `duplicate keys, receipt numbers and too many records are refused`() {
        fun synced(id: String, receipt: Long) =
            record(id = id, build = id, state = OutboxState.SYNCHRONIZED, attempts = 1, serverRevision = 2, receiptSeq = receipt)
        fun refused(label: String, snapshot: OutboxSnapshot) =
            assertEquals(OutboxStorageFailure.CORRUPT, reason { OutboxEnvelope.decode(OutboxEnvelope.encode(snapshot)) }, label)
        refused("same operation id twice", OutboxSnapshot(listOf(record(id = "a"), record(id = "a")), 1))
        refused("receipt equal to the next number", OutboxSnapshot(listOf(synced("a", 5)), 5))
        refused("receipt above the next number", OutboxSnapshot(listOf(synced("a", 6)), 5))
        refused("same receipt twice", OutboxSnapshot(listOf(synced("a", 1), synced("b", 1)), 9))
        val atLimit = (1..OutboxLimits.MAX_RECORDS).map { record(id = "op-$it", build = "build-$it") }
        assertEquals(OutboxLimits.MAX_RECORDS, OutboxEnvelope.decode(OutboxEnvelope.encode(OutboxSnapshot(atLimit, 1))).records.size)
        refused("one record past the limit", OutboxSnapshot(atLimit + record(id = "op-over", build = "build-over"), 1))
        assertEquals(1, OutboxEnvelope.decode(OutboxEnvelope.encode(OutboxSnapshot(listOf(synced("a", 5)), 6))).records.size)
    }
}
