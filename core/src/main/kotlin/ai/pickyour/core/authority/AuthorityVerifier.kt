package ai.pickyour.core.authority

import java.time.Instant

/** Verifies presented authority over an explicit instant and revocation set. Seven rules, in order; first match wins. */
class AuthorityVerifier {
    fun verify(presented: PresentedAuthority?, now: Instant, revokedHandles: Set<String>): AuthorityVerification {
        if (presented == null) return AuthorityVerification.Denied(AuthorityDenial.NO_AUTHORITY)
        if (presented.kind == AuthorityKind.ANONYMOUS) {
            val malformed = presented.subject != null || presented.handle != null || presented.scopes.isNotEmpty() ||
                presented.notBefore != null || presented.expiresAt != null
            if (malformed) return AuthorityVerification.Denied(AuthorityDenial.MALFORMED)
            return AuthorityVerification.Verified(VerifiedAuthority(AuthorityKind.ANONYMOUS, null, null, emptySet()))
        }
        val subject = presented.subject
        val handle = presented.handle
        val notBefore = presented.notBefore
        val expiresAt = presented.expiresAt
        if (subject.isNullOrBlank() || handle.isNullOrBlank() || expiresAt == null) {
            return AuthorityVerification.Denied(AuthorityDenial.MALFORMED)
        }
        if (notBefore != null && !notBefore.isBefore(expiresAt)) return AuthorityVerification.Denied(AuthorityDenial.MALFORMED)
        if (handle in revokedHandles) return AuthorityVerification.Denied(AuthorityDenial.REVOKED)
        if (notBefore != null && now.isBefore(notBefore)) return AuthorityVerification.Denied(AuthorityDenial.NOT_YET_VALID)
        if (!now.isBefore(expiresAt)) return AuthorityVerification.Denied(AuthorityDenial.EXPIRED)
        return AuthorityVerification.Verified(VerifiedAuthority(presented.kind, subject, handle, presented.scopes))
    }
}
