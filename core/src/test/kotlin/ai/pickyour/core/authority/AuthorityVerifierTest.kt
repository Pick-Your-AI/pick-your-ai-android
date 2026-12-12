package ai.pickyour.core.authority

import java.time.Instant
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AuthorityVerifierTest {
    private val verifier = AuthorityVerifier()
    private val issued = Instant.parse("2026-12-01T00:00:00Z")
    private val expiry = Instant.parse("2026-12-01T01:00:00Z")
    private val subject = "team.fixture"
    private val handle = "handle.fixture.1"

    private fun guest(
        subject: String? = this.subject,
        handle: String? = this.handle,
        scopes: Set<AuthorityScope> = setOf(AuthorityScope.READ),
        notBefore: Instant? = null,
        expiresAt: Instant? = expiry,
        kind: AuthorityKind = AuthorityKind.GUEST_CAPABILITY,
    ) = PresentedAuthority(kind, subject, handle, scopes, notBefore, expiresAt)

    private fun verify(
        presented: PresentedAuthority?,
        now: Instant = issued,
        revoked: Set<String> = emptySet(),
    ): AuthorityVerification = verifier.verify(presented, now, revoked)

    private fun reasonOf(result: AuthorityVerification): AuthorityDenial =
        assertInstanceOf(AuthorityVerification.Denied::class.java, result).reason

    private fun authorityOf(result: AuthorityVerification): VerifiedAuthority =
        assertInstanceOf(AuthorityVerification.Verified::class.java, result).authority

    @Test
    fun `missing presented authority is denied as no authority`() {
        assertEquals(AuthorityDenial.NO_AUTHORITY, reasonOf(verify(null)))
    }

    @Test
    fun `guest authority verifies with the presented subject handle and scopes`() {
        val verified = authorityOf(verify(guest(scopes = setOf(AuthorityScope.READ, AuthorityScope.WRITE))))
        assertEquals(AuthorityKind.GUEST_CAPABILITY, verified.kind)
        assertEquals(subject, verified.subject)
        assertEquals(handle, verified.handle)
        assertEquals(setOf(AuthorityScope.READ, AuthorityScope.WRITE), verified.scopes)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `verified scopes are a copy that presenting code cannot widen`() {
        val source = mutableSetOf(AuthorityScope.READ)
        val verified = authorityOf(verify(guest(scopes = source)))
        source.add(AuthorityScope.SHARE)
        assertEquals(setOf(AuthorityScope.READ), verified.scopes)
        assertThrows(UnsupportedOperationException::class.java) {
            (verified.scopes as MutableSet<AuthorityScope>).add(AuthorityScope.SHARE)
        }
    }

    @Test
    fun `presented and verified descriptions hide the subject and handle`() {
        val presented = guest()
        assertFalse(presented.toString().contains(subject))
        assertFalse(presented.toString().contains(handle))
        val verified = authorityOf(verify(presented))
        assertFalse(verified.toString().contains(subject))
        assertFalse(verified.toString().contains(handle))
    }

    @Test
    fun `anonymous authority verifies only when every identity and time field is absent`() {
        val verified = authorityOf(verify(PresentedAuthority(AuthorityKind.ANONYMOUS, null, null, emptySet(), null, null)))
        assertEquals(AuthorityKind.ANONYMOUS, verified.kind)
        assertNull(verified.subject)
        assertNull(verified.handle)
        assertEquals(emptySet<AuthorityScope>(), verified.scopes)
    }

    @Test
    fun `anonymous authority carrying any identity or time field is malformed`() {
        val variants = listOf(
            PresentedAuthority(AuthorityKind.ANONYMOUS, subject, null, emptySet(), null, null),
            PresentedAuthority(AuthorityKind.ANONYMOUS, null, handle, emptySet(), null, null),
            PresentedAuthority(AuthorityKind.ANONYMOUS, null, null, setOf(AuthorityScope.READ), null, null),
            PresentedAuthority(AuthorityKind.ANONYMOUS, null, null, emptySet(), issued, null),
            PresentedAuthority(AuthorityKind.ANONYMOUS, null, null, emptySet(), null, expiry),
        )
        for (variant in variants) assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(variant)))
    }

    @Test
    fun `expiry is exclusive and the authority is still valid one nanosecond before it`() {
        assertEquals(handle, authorityOf(verify(guest(), now = expiry.minusNanos(1))).handle)
    }

    @Test
    fun `expiry is exclusive and the authority is denied exactly at the expiry instant`() {
        assertEquals(AuthorityDenial.EXPIRED, reasonOf(verify(guest(), now = expiry)))
    }

    @Test
    fun `expired authority stays denied after the expiry instant`() {
        assertEquals(AuthorityDenial.EXPIRED, reasonOf(verify(guest(), now = expiry.plusNanos(1))))
        assertEquals(AuthorityDenial.EXPIRED, reasonOf(verify(guest(), now = expiry.plusSeconds(86_400))))
    }

    @Test
    fun `not-before is inclusive and the authority is valid exactly at it`() {
        assertEquals(handle, authorityOf(verify(guest(notBefore = issued), now = issued)).handle)
    }

    @Test
    fun `not-before denies one nanosecond before the instant`() {
        assertEquals(AuthorityDenial.NOT_YET_VALID, reasonOf(verify(guest(notBefore = issued), now = issued.minusNanos(1))))
    }

    @Test
    fun `three instants before not-before inside the window and at expiry`() {
        val window = guest(notBefore = issued)
        assertEquals(AuthorityDenial.NOT_YET_VALID, reasonOf(verify(window, now = issued.minusSeconds(1))))
        assertEquals(handle, authorityOf(verify(window, now = issued.plusSeconds(60))).handle)
        assertEquals(AuthorityDenial.EXPIRED, reasonOf(verify(window, now = expiry)))
    }

    @Test
    fun `not-before at or after expiry is malformed`() {
        assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(notBefore = expiry), now = issued)))
        assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(notBefore = expiry.plusSeconds(1)), now = issued)))
    }

    @Test
    fun `guest and account authority without an expiry instant is malformed`() {
        assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(expiresAt = null))))
        assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(kind = AuthorityKind.ACCOUNT, expiresAt = null))))
    }

    @Test
    fun `missing empty or blank subject is malformed`() {
        for (value in listOf(null, "", " ", "\t")) {
            assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(subject = value))))
        }
    }

    @Test
    fun `missing empty or blank handle is malformed`() {
        for (value in listOf(null, "", "   ")) {
            assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(handle = value))))
        }
    }

    @Test
    fun `revoked handle is denied even inside its validity window`() {
        assertEquals(AuthorityDenial.REVOKED, reasonOf(verify(guest(), now = issued, revoked = setOf(handle))))
    }

    @Test
    fun `revoking one handle leaves a second handle of the same subject verified`() {
        val second = guest(handle = "handle.fixture.2")
        assertEquals("handle.fixture.2", authorityOf(verify(second, revoked = setOf(handle))).handle)
        assertEquals(AuthorityDenial.REVOKED, reasonOf(verify(guest(), revoked = setOf(handle))))
    }

    @Test
    fun `revoking one handle leaves another subject's handle verified`() {
        val other = guest(subject = "team.other", handle = "handle.other.1")
        assertEquals("team.other", authorityOf(verify(other, revoked = setOf(handle))).subject)
    }

    @Test
    fun `revocation is checked before the time window`() {
        assertEquals(AuthorityDenial.REVOKED, reasonOf(verify(guest(), now = expiry.plusSeconds(1), revoked = setOf(handle))))
        assertEquals(
            AuthorityDenial.REVOKED,
            reasonOf(verify(guest(notBefore = issued), now = issued.minusSeconds(1), revoked = setOf(handle))),
        )
    }

    @Test
    fun `malformed shape is checked before revocation`() {
        assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(subject = " "), revoked = setOf(handle))))
    }

    @Test
    fun `account authority verifies with exactly the presented scopes and no extra rights`() {
        val verified = authorityOf(verify(guest(kind = AuthorityKind.ACCOUNT, scopes = setOf(AuthorityScope.READ))))
        assertEquals(AuthorityKind.ACCOUNT, verified.kind)
        assertEquals(setOf(AuthorityScope.READ), verified.scopes)
    }

    @Test
    fun `account authority follows the same time and revocation rules as a guest`() {
        assertEquals(AuthorityDenial.EXPIRED, reasonOf(verify(guest(kind = AuthorityKind.ACCOUNT), now = expiry)))
        assertEquals(
            AuthorityDenial.NOT_YET_VALID,
            reasonOf(verify(guest(kind = AuthorityKind.ACCOUNT, notBefore = issued), now = issued.minusNanos(1))),
        )
        assertEquals(AuthorityDenial.REVOKED, reasonOf(verify(guest(kind = AuthorityKind.ACCOUNT), revoked = setOf(handle))))
    }

    @Test
    fun `account authority with a blank subject or missing handle is malformed`() {
        assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(kind = AuthorityKind.ACCOUNT, subject = ""))))
        assertEquals(AuthorityDenial.MALFORMED, reasonOf(verify(guest(kind = AuthorityKind.ACCOUNT, handle = null))))
    }

    @Test
    fun `pin expiry is exclusive`() {
        val validOneNanoBefore = verify(guest(), now = expiry.minusNanos(1)) is AuthorityVerification.Verified
        val deniedAtExpiry = verify(guest(), now = expiry) == AuthorityVerification.Denied(AuthorityDenial.EXPIRED)
        assertEquals(AuthorityPins.EXPIRY_IS_EXCLUSIVE, validOneNanoBefore && deniedAtExpiry)
    }

    @Test
    fun `pin revocation is per handle`() {
        val secondHandleVerified = verify(guest(handle = "handle.fixture.2"), revoked = setOf(handle)) is AuthorityVerification.Verified
        val revokedHandleDenied = verify(guest(), revoked = setOf(handle)) == AuthorityVerification.Denied(AuthorityDenial.REVOKED)
        assertEquals(AuthorityPins.REVOCATION_IS_PER_HANDLE, secondHandleVerified && revokedHandleDenied)
    }
}
