package ai.pickyour.core.authority

sealed interface IdempotencyOutcome {
    data class Executed(val result: String) : IdempotencyOutcome   // produce() ran
    data class Replayed(val result: String) : IdempotencyOutcome   // same subject, key, fingerprint; produce() NOT called
    data object Conflict : IdempotencyOutcome                      // same subject and key, different fingerprint
    data object NoAuthority : IdempotencyOutcome                   // anonymous (subject null)
    data object InvalidKey : IdempotencyOutcome                    // key or fingerprint blank
}

/** Identity-scoped idempotency: the key space is (verified subject, key); another subject's entry is never visible. Provisional and in memory only: produce() runs under one lock shared by every subject, so a producer must not block on another caller or call execute again, and the map has no size or time limit. Before this is wired, use a per-slot lock or in-flight marker and add a limit. */
class IdempotencyBinding {
    private val results = HashMap<Pair<String, String>, Pair<String, String>>()

    @Synchronized
    fun execute(authority: VerifiedAuthority, key: String, fingerprint: String, produce: () -> String): IdempotencyOutcome {
        val subject = authority.subject ?: return IdempotencyOutcome.NoAuthority
        if (key.isBlank() || fingerprint.isBlank()) return IdempotencyOutcome.InvalidKey
        val slot = subject to key
        val existing = results[slot]
        if (existing != null) {
            return if (existing.first == fingerprint) IdempotencyOutcome.Replayed(existing.second) else IdempotencyOutcome.Conflict
        }
        val result = produce()
        results[slot] = fingerprint to result
        return IdempotencyOutcome.Executed(result)
    }
}
