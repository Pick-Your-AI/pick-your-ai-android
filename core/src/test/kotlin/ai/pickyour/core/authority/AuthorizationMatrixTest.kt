package ai.pickyour.core.authority

import ai.pickyour.core.contracts.FrozenBuildDecoding
import ai.pickyour.core.contracts.FrozenBuildSnapshotDecoder
import ai.pickyour.core.contracts.FrozenEventDecoding
import ai.pickyour.core.contracts.FrozenEventDecoder
import java.time.Instant
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AuthorizationMatrixTest {
    private val verifier = AuthorityVerifier()
    private val now = Instant.parse("2026-12-01T00:00:00Z")
    private val later = now.plusSeconds(3600)
    private val buildOwner = frozenBuildOwner()
    private val eventActor = frozenEventActor()
    private val unrelated = "team.unrelated"

    private fun resource(path: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() }

    private fun frozenBuildOwner(): String {
        val decoded = FrozenBuildSnapshotDecoder().decode(resource("/contracts/v1/examples/build.json").inputStream())
        return (decoded as FrozenBuildDecoding.Decoded).build.ownerRef
    }

    private fun frozenEventActor(): String {
        val decoded = FrozenEventDecoder().decode(resource("/contracts/v1/examples/event.json").inputStream())
        return (decoded as FrozenEventDecoding.Decoded).event.actorRef
    }

    private fun pa(
        kind: AuthorityKind = AuthorityKind.GUEST_CAPABILITY,
        subject: String? = buildOwner,
        handle: String? = "handle.fixture.1",
        scopes: Set<AuthorityScope> = setOf(AuthorityScope.READ),
        notBefore: Instant? = null,
        expiresAt: Instant? = later,
    ) = PresentedAuthority(kind, subject, handle, scopes, notBefore, expiresAt)

    private fun verified(kind: AuthorityKind, subject: String, scopes: Set<AuthorityScope>): AuthorityVerification =
        verifier.verify(pa(kind, subject, "handle.$subject", scopes), now, emptySet())

    private fun anonymous(): AuthorityVerification =
        verifier.verify(pa(AuthorityKind.ANONYMOUS, null, null, emptySet(), null, null), now, emptySet())

    private fun decide(
        authority: AuthorityVerification,
        operation: OperationClass,
        storedOwner: String?,
        declaredOwner: String? = null,
    ): AuthorizationDecision = OwnershipDecision.decide(authority, operation, storedOwner, declaredOwner)

    private fun denied(reason: AuthorityDenial): AuthorizationDecision = AuthorizationDecision.Denied(reason)

    private fun outcome(presented: PresentedAuthority): String =
        when (val result = verifier.verify(presented, now, emptySet())) {
            is AuthorityVerification.Denied -> "denied ${result.reason}"
            is AuthorityVerification.Verified -> {
                val authority = result.authority
                val decisions = OperationClass.values().map { OwnershipDecision.decide(result, it, buildOwner) }
                "verified ${authority.kind} ${authority.subject} ${authority.handle} " +
                    "${authority.scopes.sortedBy { it.name }} $decisions"
            }
        }

    private fun declaredFieldNames(): Set<String> =
        PresentedAuthority::class.java.declaredFields.filter { !it.isSynthetic }.map { it.name }.toSet()

    @Test
    fun `frozen example owner and actor decode to the values the matrix uses`() {
        assertEquals("team.fixture", buildOwner)
        assertEquals("agent.model-agent", eventActor)
    }

    @Test
    fun `anonymous public read is allowed for an object without an owner`() {
        assertEquals(AuthorizationDecision.Allowed, decide(anonymous(), OperationClass.PUBLIC_READ, null))
    }

    @Test
    fun `public read is allowed whatever the denial reason of the authority`() {
        for (reason in AuthorityDenial.values()) {
            assertEquals(
                AuthorizationDecision.Allowed,
                decide(AuthorityVerification.Denied(reason), OperationClass.PUBLIC_READ, buildOwner),
            )
        }
    }

    @Test
    fun `anonymous private read of an owned build is denied as no authority`() {
        assertEquals(denied(AuthorityDenial.NO_AUTHORITY), decide(anonymous(), OperationClass.PRIVATE_READ, buildOwner))
    }

    @Test
    fun `anonymous mutation and share mutation are denied as no authority`() {
        assertEquals(denied(AuthorityDenial.NO_AUTHORITY), decide(anonymous(), OperationClass.MUTATION, buildOwner))
        assertEquals(denied(AuthorityDenial.NO_AUTHORITY), decide(anonymous(), OperationClass.SHARE_MUTATION, buildOwner))
    }

    @Test
    fun `guest owner with read scope reads its own build`() {
        val owner = verified(AuthorityKind.GUEST_CAPABILITY, buildOwner, setOf(AuthorityScope.READ))
        assertEquals(AuthorizationDecision.Allowed, decide(owner, OperationClass.PRIVATE_READ, buildOwner))
    }

    @Test
    fun `guest owner mutates only with write and shares only with share`() {
        val writer = verified(AuthorityKind.GUEST_CAPABILITY, buildOwner, setOf(AuthorityScope.WRITE))
        assertEquals(AuthorizationDecision.Allowed, decide(writer, OperationClass.MUTATION, buildOwner))
        assertEquals(denied(AuthorityDenial.SCOPE_INSUFFICIENT), decide(writer, OperationClass.SHARE_MUTATION, buildOwner))

        val sharer = verified(AuthorityKind.GUEST_CAPABILITY, buildOwner, setOf(AuthorityScope.SHARE))
        assertEquals(AuthorizationDecision.Allowed, decide(sharer, OperationClass.SHARE_MUTATION, buildOwner))
        assertEquals(denied(AuthorityDenial.SCOPE_INSUFFICIENT), decide(sharer, OperationClass.MUTATION, buildOwner))
    }

    @Test
    fun `read-only guest owner cannot widen to write or share`() {
        val reader = verified(AuthorityKind.GUEST_CAPABILITY, buildOwner, setOf(AuthorityScope.READ))
        assertEquals(AuthorizationDecision.Allowed, decide(reader, OperationClass.PRIVATE_READ, buildOwner))
        assertEquals(denied(AuthorityDenial.SCOPE_INSUFFICIENT), decide(reader, OperationClass.MUTATION, buildOwner))
        assertEquals(denied(AuthorityDenial.SCOPE_INSUFFICIENT), decide(reader, OperationClass.SHARE_MUTATION, buildOwner))
    }

    @Test
    fun `unrelated guest is denied not owner for read mutation and share alike`() {
        val stranger = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        assertEquals(denied(AuthorityDenial.NOT_OWNER), decide(stranger, OperationClass.PRIVATE_READ, buildOwner))
        assertEquals(denied(AuthorityDenial.NOT_OWNER), decide(stranger, OperationClass.MUTATION, buildOwner))
        assertEquals(denied(AuthorityDenial.NOT_OWNER), decide(stranger, OperationClass.SHARE_MUTATION, buildOwner))
    }

    @Test
    fun `unrelated guest without scopes is still not owner so ownership is checked before scope`() {
        val stranger = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, emptySet())
        assertEquals(denied(AuthorityDenial.NOT_OWNER), decide(stranger, OperationClass.PRIVATE_READ, buildOwner))
    }

    @Test
    fun `account owner reads its own build with the same result as a guest owner`() {
        val account = verified(AuthorityKind.ACCOUNT, buildOwner, setOf(AuthorityScope.READ))
        assertEquals(AuthorizationDecision.Allowed, decide(account, OperationClass.PRIVATE_READ, buildOwner))
    }

    @Test
    fun `account gets exactly the guest result for every scope set operation and owner`() {
        val scopeSets = listOf<Set<AuthorityScope>>(
            emptySet(),
            setOf(AuthorityScope.READ),
            setOf(AuthorityScope.WRITE),
            setOf(AuthorityScope.SHARE),
            setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE),
        )
        for (scopes in scopeSets) {
            for (subject in listOf(buildOwner, unrelated)) {
                for (operation in OperationClass.values()) {
                    val guest = decide(verified(AuthorityKind.GUEST_CAPABILITY, subject, scopes), operation, buildOwner)
                    val account = decide(verified(AuthorityKind.ACCOUNT, subject, scopes), operation, buildOwner)
                    assertEquals(guest, account, "subject $subject scopes $scopes operation $operation")
                }
            }
        }
    }

    @Test
    fun `account with no scopes is denied scope insufficient on its own build`() {
        val account = verified(AuthorityKind.ACCOUNT, buildOwner, emptySet())
        assertEquals(denied(AuthorityDenial.SCOPE_INSUFFICIENT), decide(account, OperationClass.PRIVATE_READ, buildOwner))
    }

    @Test
    fun `account unrelated to the build is denied not owner`() {
        val account = verified(AuthorityKind.ACCOUNT, unrelated, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        assertEquals(denied(AuthorityDenial.NOT_OWNER), decide(account, OperationClass.MUTATION, buildOwner))
    }

    @Test
    fun `id substitution by a guest with its own authority is denied as not owner`() {
        val intruder = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        for (operation in listOf(OperationClass.PRIVATE_READ, OperationClass.MUTATION, OperationClass.SHARE_MUTATION)) {
            assertEquals(denied(AuthorityDenial.NOT_OWNER), decide(intruder, operation, buildOwner))
        }
    }

    @Test
    fun `id substitution gets the same denial as an id that does not exist`() {
        val intruder = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        for (operation in listOf(OperationClass.PRIVATE_READ, OperationClass.MUTATION, OperationClass.SHARE_MUTATION)) {
            assertEquals(decide(intruder, operation, null), decide(intruder, operation, buildOwner))
        }
        assertEquals(denied(AuthorityDenial.NOT_OWNER), decide(intruder, OperationClass.PRIVATE_READ, null))
    }

    @Test
    fun `declared owner naming the stored owner from another identity is forged ownership`() {
        val intruder = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        for (operation in listOf(OperationClass.PRIVATE_READ, OperationClass.MUTATION, OperationClass.SHARE_MUTATION)) {
            assertEquals(denied(AuthorityDenial.FORGED_OWNER), decide(intruder, operation, buildOwner, buildOwner))
        }
    }

    @Test
    fun `event actor claimed under another identity is forged ownership`() {
        val intruder = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        assertEquals(denied(AuthorityDenial.FORGED_OWNER), decide(intruder, OperationClass.MUTATION, buildOwner, eventActor))
    }

    @Test
    fun `declared owner never grants access and never changes the stored owner`() {
        val intruder = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        assertEquals(denied(AuthorityDenial.NOT_OWNER), decide(intruder, OperationClass.PRIVATE_READ, buildOwner, unrelated))

        val ownerWithoutScope = verified(AuthorityKind.GUEST_CAPABILITY, buildOwner, emptySet())
        assertEquals(denied(AuthorityDenial.SCOPE_INSUFFICIENT), decide(ownerWithoutScope, OperationClass.PRIVATE_READ, buildOwner, buildOwner))

        val ownerWithRead = verified(AuthorityKind.GUEST_CAPABILITY, buildOwner, setOf(AuthorityScope.READ))
        assertEquals(AuthorizationDecision.Allowed, decide(ownerWithRead, OperationClass.PRIVATE_READ, buildOwner, buildOwner))
    }

    @Test
    fun `operation classes are exactly the four closed classes with their required scopes`() {
        assertEquals(
            listOf(
                OperationClass.PUBLIC_READ to null,
                OperationClass.PRIVATE_READ to AuthorityScope.READ,
                OperationClass.MUTATION to AuthorityScope.WRITE,
                OperationClass.SHARE_MUTATION to AuthorityScope.SHARE,
            ),
            OperationClass.values().map { it to it.requiredScope },
        )
    }

    @Test
    fun `only public read has no required scope and each private class needs its own scope`() {
        assertEquals(4, OperationClass.values().size)
        assertEquals(1, OperationClass.values().count { it.requiredScope == null })
        val scopes = OperationClass.values().mapNotNull { it.requiredScope }
        assertEquals(scopes.size, scopes.toSet().size)
        assertEquals(AuthorityPins.SCOPE_COUNT, AuthorityScope.values().size)
        assertEquals(AuthorityPins.SCOPE_COUNT, scopes.size)
    }

    @Test
    fun `default disabled policy denies every operation class with the disabled reason`() {
        val owner = verified(AuthorityKind.GUEST_CAPABILITY, buildOwner, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        val expired = verifier.verify(pa(expiresAt = now), now, emptySet())
        val scenarios = listOf(owner, anonymous(), expired, verified(AuthorityKind.GUEST_CAPABILITY, unrelated, emptySet()))
        for (scenario in scenarios) {
            for (operation in OperationClass.values()) {
                assertEquals(denied(AuthorityDenial.DISABLED), AuthorityPolicy.DISABLED.authorize(scenario, operation, buildOwner))
            }
        }
    }

    @Test
    fun `enabled policy allows the owner case that the disabled policy denies`() {
        val policy = AuthorityPolicy.enabledForTests()
        val owner = verified(AuthorityKind.GUEST_CAPABILITY, buildOwner, setOf(AuthorityScope.READ))
        assertEquals(AuthorizationDecision.Allowed, policy.authorize(owner, OperationClass.PRIVATE_READ, buildOwner))
        val stranger = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, setOf(AuthorityScope.READ))
        assertEquals(denied(AuthorityDenial.NOT_OWNER), policy.authorize(stranger, OperationClass.PRIVATE_READ, buildOwner))
    }

    @Test
    fun `every field of the presented authority changes the verification or the decision`() {
        val baseline = outcome(pa())
        assertEquals(
            AuthorizationDecision.Allowed,
            OwnershipDecision.decide(verifier.verify(pa(), now, emptySet()), OperationClass.PRIVATE_READ, buildOwner),
        )
        val variants = mapOf(
            "kind" to pa(kind = AuthorityKind.ANONYMOUS),
            "subject" to pa(subject = unrelated),
            "handle" to pa(handle = null),
            "scopes" to pa(scopes = emptySet()),
            "notBefore" to pa(notBefore = now.plusSeconds(60)),
            "expiresAt" to pa(expiresAt = now),
        )
        assertEquals(declaredFieldNames(), variants.keys)
        for ((field, variant) in variants) {
            assertNotEquals(baseline, outcome(variant), "changing $field must change the outcome")
        }
    }

    @Test
    fun `pin owner match is exact subject`() {
        val authority = verified(AuthorityKind.GUEST_CAPABILITY, "team.fixture", setOf(AuthorityScope.READ))
        val behaviour = decide(authority, OperationClass.PRIVATE_READ, "Team.Fixture") == denied(AuthorityDenial.NOT_OWNER)
        assertEquals(AuthorityPins.OWNER_IS_EXACT_SUBJECT, behaviour)
    }

    @Test
    fun `pin foreign object looks absent`() {
        val intruder = verified(AuthorityKind.GUEST_CAPABILITY, unrelated, setOf(AuthorityScope.READ, AuthorityScope.WRITE, AuthorityScope.SHARE))
        val behaviour = OperationClass.values().all { operation ->
            decide(intruder, operation, buildOwner) == decide(intruder, operation, null)
        }
        assertEquals(AuthorityPins.FOREIGN_OBJECT_LOOKS_ABSENT, behaviour)
    }

    @Test
    fun `pin scope count`() {
        val behaviour = AuthorityScope.values().size
        assertEquals(AuthorityPins.SCOPE_COUNT, behaviour)
    }

    @Test
    fun `pin account follows guest rules`() {
        val handle = "handle.pin.1"
        val scopes = setOf(AuthorityScope.READ, AuthorityScope.WRITE)
        val scenarios = listOf(
            Pair(now, emptySet<String>()),
            Pair(later, emptySet<String>()),
            Pair(now, setOf(handle)),
        )
        fun outcomeClass(result: AuthorityVerification): String = when (result) {
            is AuthorityVerification.Verified ->
                "verified ${result.authority.subject} ${result.authority.scopes.sortedBy { it.name }}"
            is AuthorityVerification.Denied -> "denied ${result.reason}"
        }
        val behaviour = scenarios.all { (at, revoked) ->
            val guest = verifier.verify(pa(AuthorityKind.GUEST_CAPABILITY, buildOwner, handle, scopes), at, revoked)
            val account = verifier.verify(pa(AuthorityKind.ACCOUNT, buildOwner, handle, scopes), at, revoked)
            outcomeClass(guest) == outcomeClass(account)
        }
        assertEquals(AuthorityPins.ACCOUNT_FOLLOWS_GUEST_RULES, behaviour)
    }
}
