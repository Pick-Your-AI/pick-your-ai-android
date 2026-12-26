package ai.pickyour.core.authority

import ai.pickyour.core.contracts.FrozenEventDecoding
import ai.pickyour.core.contracts.FrozenEventDecoder
import java.time.Instant
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IdempotencyBindingTest {
    private val verifier = AuthorityVerifier()
    private val now = Instant.parse("2026-12-01T00:00:00Z")
    private val later = now.plusSeconds(3600)
    private val key = frozenEventKey()
    private val fingerprint = "request.fingerprint.1"

    private fun frozenEventKey(): String {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/event.json")).use { it.readBytes() }
        val decoded = FrozenEventDecoder().decode(bytes.inputStream())
        return (decoded as FrozenEventDecoding.Decoded).event.idempotencyKey
    }

    private fun identity(subject: String): VerifiedAuthority {
        val result = verifier.verify(
            PresentedAuthority(AuthorityKind.GUEST_CAPABILITY, subject, "handle.$subject", setOf(AuthorityScope.READ), null, later),
            now,
            emptySet(),
        )
        return assertInstanceOf(AuthorityVerification.Verified::class.java, result).authority
    }

    private fun anonymousIdentity(): VerifiedAuthority {
        val result = verifier.verify(PresentedAuthority(AuthorityKind.ANONYMOUS, null, null, emptySet(), null, null), now, emptySet())
        return assertInstanceOf(AuthorityVerification.Verified::class.java, result).authority
    }

    @Test
    fun `first execution runs produce and reports the result as executed`() {
        val binding = IdempotencyBinding()
        assertEquals(
            IdempotencyOutcome.Executed("result.a"),
            binding.execute(identity("team.a"), key, fingerprint) { "result.a" },
        )
    }

    @Test
    fun `same subject key and fingerprint replays the stored result without running produce`() {
        val binding = IdempotencyBinding()
        val a = identity("team.a")
        binding.execute(a, key, fingerprint) { "result.a" }
        var ran = false
        assertEquals(
            IdempotencyOutcome.Replayed("result.a"),
            binding.execute(a, key, fingerprint) { ran = true; "result.again" },
        )
        assertFalse(ran)
    }

    @Test
    fun `same subject and key with a different fingerprint is a conflict that runs nothing`() {
        val binding = IdempotencyBinding()
        val a = identity("team.a")
        binding.execute(a, key, fingerprint) { "result.a" }
        var ran = false
        assertEquals(
            IdempotencyOutcome.Conflict,
            binding.execute(a, key, "request.fingerprint.2") { ran = true; "result.other" },
        )
        assertFalse(ran)
        assertEquals(IdempotencyOutcome.Replayed("result.a"), binding.execute(a, key, fingerprint) { "result.again" })
    }

    @Test
    fun `another subject presenting the same key runs its own produce and sees no result`() {
        val binding = IdempotencyBinding()
        binding.execute(identity("team.a"), key, fingerprint) { "result.a" }
        var ran = false
        assertEquals(
            IdempotencyOutcome.Executed("result.b"),
            binding.execute(identity("team.b"), key, fingerprint) { ran = true; "result.b" },
        )
        assertTrue(ran)
    }

    @Test
    fun `another subject with a different fingerprint under the same key is not a conflict`() {
        val binding = IdempotencyBinding()
        binding.execute(identity("team.a"), key, fingerprint) { "result.a" }
        assertEquals(
            IdempotencyOutcome.Executed("result.b"),
            binding.execute(identity("team.b"), key, "request.fingerprint.2") { "result.b" },
        )
    }

    @Test
    fun `first subject still replays its own result after another subject used the key`() {
        val binding = IdempotencyBinding()
        val a = identity("team.a")
        binding.execute(a, key, fingerprint) { "result.a" }
        binding.execute(identity("team.b"), key, fingerprint) { "result.b" }
        assertEquals(IdempotencyOutcome.Replayed("result.a"), binding.execute(a, key, fingerprint) { "result.again" })
    }

    @Test
    fun `anonymous identity is denied as no authority and stores nothing`() {
        val binding = IdempotencyBinding()
        var ranForAnonymous = false
        assertEquals(
            IdempotencyOutcome.NoAuthority,
            binding.execute(anonymousIdentity(), key, fingerprint) { ranForAnonymous = true; "result.anonymous" },
        )
        assertFalse(ranForAnonymous)
        var ranForA = false
        assertEquals(
            IdempotencyOutcome.Executed("result.a"),
            binding.execute(identity("team.a"), key, fingerprint) { ranForA = true; "result.a" },
        )
        assertTrue(ranForA)
    }

    @Test
    fun `anonymous identity is refused before the key and fingerprint are checked`() {
        val binding = IdempotencyBinding()
        assertEquals(IdempotencyOutcome.NoAuthority, binding.execute(anonymousIdentity(), "", fingerprint) { "x" })
        assertEquals(IdempotencyOutcome.NoAuthority, binding.execute(anonymousIdentity(), key, "") { "x" })
    }

    @Test
    fun `empty and blank keys and fingerprints are invalid and run nothing`() {
        val binding = IdempotencyBinding()
        val a = identity("team.a")
        var ran = false
        for (blank in listOf("", "   ")) {
            assertEquals(IdempotencyOutcome.InvalidKey, binding.execute(a, blank, fingerprint) { ran = true; "x" })
            assertEquals(IdempotencyOutcome.InvalidKey, binding.execute(a, key, blank) { ran = true; "x" })
        }
        assertFalse(ran)
        assertEquals(IdempotencyOutcome.Executed("result.a"), binding.execute(a, key, fingerprint) { "result.a" })
    }

    @Test
    fun `produce that throws stores nothing and the exception propagates`() {
        val binding = IdempotencyBinding()
        val a = identity("team.a")
        val thrown = assertThrows(IllegalStateException::class.java) {
            binding.execute(a, key, fingerprint) { throw IllegalStateException("produce failed") }
        }
        assertEquals("produce failed", thrown.message)
        assertEquals(IdempotencyOutcome.Executed("result.a"), binding.execute(a, key, fingerprint) { "result.a" })
    }

    @Test
    fun `pin key space is per subject`() {
        val binding = IdempotencyBinding()
        binding.execute(identity("team.a"), key, fingerprint) { "result.a" }
        var ran = false
        val outcome = binding.execute(identity("team.b"), key, fingerprint) { ran = true; "result.b" }
        val behaviour = outcome is IdempotencyOutcome.Executed && ran
        assertEquals(AuthorityPins.KEY_SPACE_IS_PER_SUBJECT, behaviour)
    }
}
