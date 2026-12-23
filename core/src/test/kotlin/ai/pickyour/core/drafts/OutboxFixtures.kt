package ai.pickyour.core.drafts

/** Builders for outbox records and snapshots. Defaults are a consistent PENDING replace of build "build-1". */
internal object OutboxFixtures {
    fun bytes(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    fun record(
        id: String = "op-1",
        build: String = "build-1",
        kind: OutboxOperationKind = OutboxOperationKind.REPLACE,
        local: Long = 1L,
        expected: Long = 1L,
        payload: ByteArray = bytes("{\"n\":1}"),
        state: OutboxState = OutboxState.PENDING,
        attempts: Int = 0,
        attemptStatus: AttemptStatus = if (attempts == 0) AttemptStatus.NOT_ATTEMPTED else AttemptStatus.SENT_UNCERTAIN,
        serverRevision: Long? = null,
        conflictReason: ConflictReason? = null,
        conflictServerRevision: Long? = null,
        receiptSeq: Long? = null,
    ) = OutboxRecord(id, build, kind, local, expected, payload, sha256Hex(payload), state, attempts, attemptStatus,
        serverRevision, conflictReason, conflictServerRevision, receiptSeq)

    fun snapshot(vararg records: OutboxRecord, next: Long = (records.mapNotNull { it.receiptSeq }.maxOrNull() ?: 0L) + 1L) =
        OutboxSnapshot(records.toList(), next)
}
