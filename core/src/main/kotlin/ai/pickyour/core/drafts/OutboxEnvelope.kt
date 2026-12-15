package ai.pickyour.core.drafts

import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputLimits
import ai.pickyour.core.importing.JsonInputResult
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.util.Base64

enum class OutboxStorageFailure { BUSY, IO_FAILURE, CORRUPT, UNSUPPORTED_VERSION, LIMIT_EXCEEDED, CANCELLED }
internal class OutboxEnvelopeFailure(val reason: OutboxStorageFailure) : RuntimeException()

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

/**
 * Private local format 1, never a frozen contract. Strict: fixed key sets, exact types, consistent state fields.
 * Reads never rewrite bytes. The payload is carried as standard base64.
 */
internal object OutboxEnvelope {
    const val FORMAT = 1
    const val VERSION_KEY = "outbox_format_version"
    const val NEXT_RECEIPT_KEY = "next_receipt_seq"
    const val RECORDS_KEY = "records"
    val ROOT_KEYS = setOf(VERSION_KEY, NEXT_RECEIPT_KEY, RECORDS_KEY)
    val RECORD_KEYS = setOf(
        "operation_id", "build_id", "kind", "local_revision", "expected_server_revision", "payload", "payload_sha256",
        "state", "attempts", "attempt_status", "server_revision", "conflict_reason", "conflict_server_revision", "receipt_seq",
    )
    private val mapper = ObjectMapper()
    // Base64 text of the largest payload, with headroom; every other string is far shorter.
    private val limits = JsonInputLimits(
        maxBytes = OutboxLimits.MAX_SNAPSHOT_BYTES,
        maxStringLength = (OutboxLimits.MAX_PAYLOAD_BYTES / 3 + 1) * 4 + 16,
        maxTokens = 100_000,
    )
    private fun bad(): Nothing = throw OutboxEnvelopeFailure(OutboxStorageFailure.CORRUPT)

    fun encode(snapshot: OutboxSnapshot, maxBytes: Int = OutboxLimits.MAX_SNAPSHOT_BYTES): ByteArray {
        val root = mapper.createObjectNode().put(VERSION_KEY, FORMAT).put(NEXT_RECEIPT_KEY, snapshot.nextReceiptSeq)
        val entries = root.putArray(RECORDS_KEY)
        snapshot.records.forEach { r ->
            val node = entries.addObject()
            node.put("operation_id", r.operationId).put("build_id", r.buildId).put("kind", r.kind.name)
            node.put("local_revision", r.localRevision).put("expected_server_revision", r.expectedServerRevision)
            node.put("payload", Base64.getEncoder().encodeToString(r.payload)).put("payload_sha256", r.payloadSha256)
            node.put("state", r.state.name).put("attempts", r.attempts).put("attempt_status", r.attemptStatus.name)
            if (r.serverRevision == null) node.putNull("server_revision") else node.put("server_revision", r.serverRevision)
            if (r.conflictReason == null) node.putNull("conflict_reason") else node.put("conflict_reason", r.conflictReason.name)
            if (r.conflictServerRevision == null) node.putNull("conflict_server_revision")
            else node.put("conflict_server_revision", r.conflictServerRevision)
            if (r.receiptSeq == null) node.putNull("receipt_seq") else node.put("receipt_seq", r.receiptSeq)
        }
        val bytes = mapper.writeValueAsBytes(root)
        if (bytes.size > maxBytes) throw OutboxEnvelopeFailure(OutboxStorageFailure.LIMIT_EXCEEDED)
        return bytes
    }

    /** Encodes, then proves the bytes decode back to an equal snapshot; stores refuse anything else. */
    fun encodeVerified(snapshot: OutboxSnapshot): ByteArray {
        val bytes = encode(snapshot)
        if (decode(bytes) != snapshot) bad()
        return bytes
    }

    fun decode(bytes: ByteArray): OutboxSnapshot {
        val parsed = when (val result = BoundedJsonReader(limits).read(bytes.inputStream())) {
            is JsonInputResult.Parsed -> result.value
            is JsonInputResult.Rejected -> bad()
        }
        val version = parsed[VERSION_KEY] ?: bad()
        if (!version.isIntegralNumber || !version.canConvertToInt() || version.intValue() != FORMAT)
            throw OutboxEnvelopeFailure(OutboxStorageFailure.UNSUPPORTED_VERSION)
        fields(parsed, ROOT_KEYS)
        val next = number(parsed[NEXT_RECEIPT_KEY], 1)
        val entries = parsed[RECORDS_KEY]
        if (!entries.isArray || entries.size() > OutboxLimits.MAX_RECORDS) bad()
        val records = entries.map { record(it) }
        if (records.map { it.operationId }.toSet().size != records.size) bad()
        val receipts = records.mapNotNull { it.receiptSeq }
        if (receipts.toSet().size != receipts.size || receipts.any { it >= next }) bad()
        if (!chainsConsistent(records)) bad()
        return OutboxSnapshot(records, next)
    }

    /**
     * Each build's records, in stored order, must be a chain enqueue and apply could have produced: consecutive
     * expected revisions, increasing local revisions and receipts, SYNCHRONIZED records first, then at most one
     * CONFLICT, then PENDING ones, and a revision conflict that names a newer revision. Pruning removes only a
     * prefix of a chain, so none of this depends on the first record's position.
     */
    private fun chainsConsistent(records: List<OutboxRecord>): Boolean = records.groupBy { it.buildId }.values.all { chain ->
        var lastReceipt = 0L
        chain.indices.all { i ->
            val r = chain[i]
            val before = chain.getOrNull(i - 1)
            val receiptOk = r.receiptSeq == null || r.receiptSeq > lastReceipt
            r.receiptSeq?.let { lastReceipt = it }
            val rankOk = before == null || rank(r) >= rank(before) && !(r.state == OutboxState.CONFLICT && before.state == OutboxState.CONFLICT)
            val stepOk = before == null || (r.expectedServerRevision == before.expectedServerRevision + 1 && r.localRevision > before.localRevision)
            val conflictOk = r.conflictReason != ConflictReason.REVISION_CONFLICT || r.conflictServerRevision!! > r.expectedServerRevision
            receiptOk && rankOk && stepOk && conflictOk
        }
    }

    private fun rank(r: OutboxRecord) = when (r.state) {
        OutboxState.SYNCHRONIZED -> 0
        OutboxState.CONFLICT -> 1
        OutboxState.PENDING -> 2
    }

    private fun record(node: JsonNode): OutboxRecord {
        fields(node, RECORD_KEYS)
        val encodedPayload = text(node["payload"])
        val payload = try { Base64.getDecoder().decode(encodedPayload) } catch (_: IllegalArgumentException) { bad() }
        if (Base64.getEncoder().encodeToString(payload) != encodedPayload) bad()
        if (payload.size > OutboxLimits.MAX_PAYLOAD_BYTES) throw OutboxEnvelopeFailure(OutboxStorageFailure.LIMIT_EXCEEDED)
        val record = OutboxRecord(
            operationId = text(node["operation_id"]), buildId = text(node["build_id"]),
            kind = enumOf(node["kind"]), localRevision = number(node["local_revision"], 0),
            expectedServerRevision = number(node["expected_server_revision"], 0),
            payload = payload, payloadSha256 = text(node["payload_sha256"]),
            state = enumOf(node["state"]), attempts = number(node["attempts"], 0).let { if (it > Int.MAX_VALUE) bad() else it.toInt() },
            attemptStatus = enumOf(node["attempt_status"]),
            serverRevision = optional(node["server_revision"], 1),
            conflictReason = if (node["conflict_reason"].isNull) null else enumOf<ConflictReason>(node["conflict_reason"]),
            conflictServerRevision = optional(node["conflict_server_revision"], 1),
            receiptSeq = optional(node["receipt_seq"], 1),
        )
        if (!consistent(record)) bad()
        return record
    }

    /** Field-combination rules a stored record must satisfy; decode refuses anything else. */
    fun consistent(r: OutboxRecord): Boolean {
        if (r.operationId.isEmpty() || r.operationId.length > OutboxLimits.MAX_KEY_LENGTH) return false
        if (r.buildId.isEmpty() || r.buildId.length > OutboxLimits.MAX_BUILD_ID_LENGTH) return false
        if (r.payloadSha256 != sha256Hex(r.payload)) return false
        if (r.expectedServerRevision == Long.MAX_VALUE) return false
        if ((r.kind == OutboxOperationKind.CREATE) != (r.expectedServerRevision == 0L)) return false
        if (r.attemptStatus == AttemptStatus.NOT_ATTEMPTED && r.attempts != 0) return false
        if (r.attemptStatus == AttemptStatus.SENT_UNCERTAIN && r.attempts == 0) return false
        // A resolved record was answered, so its attempt was stored first.
        if (r.state != OutboxState.PENDING && r.attemptStatus != AttemptStatus.SENT_UNCERTAIN) return false
        return when (r.state) {
            OutboxState.PENDING -> r.serverRevision == null && r.conflictReason == null &&
                r.conflictServerRevision == null && r.receiptSeq == null
            OutboxState.SYNCHRONIZED -> r.serverRevision == r.expectedServerRevision + 1 && r.conflictReason == null &&
                r.conflictServerRevision == null && r.receiptSeq != null
            OutboxState.CONFLICT -> r.serverRevision == null && r.receiptSeq != null && when (r.conflictReason) {
                ConflictReason.REVISION_CONFLICT -> r.conflictServerRevision != null
                ConflictReason.REJECTED_INVALID -> r.conflictServerRevision == null
                null -> false
            }
        }
    }

    private fun fields(node: JsonNode, expected: Set<String>) {
        if (!node.isObject || node.fieldNames().asSequence().toSet() != expected) bad()
    }
    private fun text(node: JsonNode): String = if (node.isTextual) node.textValue() else bad()
    private fun number(node: JsonNode, minimum: Long): Long {
        if (!node.isIntegralNumber || !node.canConvertToLong() || node.longValue() < minimum) bad()
        return node.longValue()
    }
    private fun optional(node: JsonNode, minimum: Long): Long? = if (node.isNull) null else number(node, minimum)
    private inline fun <reified E : Enum<E>> enumOf(node: JsonNode): E {
        val name = text(node)
        return enumValues<E>().find { it.name == name } ?: bad()
    }
}
