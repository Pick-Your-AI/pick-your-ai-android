package ai.pickyour.core.authority

import java.time.Instant
import java.util.Collections

enum class AuthorityKind { ANONYMOUS, GUEST_CAPABILITY, ACCOUNT }
enum class AuthorityScope { READ, WRITE, SHARE }
/** Closed list; each class is exactly one of public read, private read, mutation, share mutation. */
enum class OperationClass(val requiredScope: AuthorityScope?) {
    PUBLIC_READ(null), PRIVATE_READ(AuthorityScope.READ), MUTATION(AuthorityScope.WRITE), SHARE_MUTATION(AuthorityScope.SHARE)
}
/** One closed list of reasons used by the verifier, the decision and the policy. */
enum class AuthorityDenial { NO_AUTHORITY, MALFORMED, NOT_YET_VALID, EXPIRED, REVOKED, SCOPE_INSUFFICIENT, NOT_OWNER, FORGED_OWNER, DISABLED }

/** Presented client data, unverified. Fields in this order. toString redacted ("PresentedAuthority"). */
class PresentedAuthority(
    val kind: AuthorityKind, val subject: String?, val handle: String?,
    val scopes: Set<AuthorityScope>, val notBefore: Instant?, val expiresAt: Instant?,
) {
    override fun toString(): String = "PresentedAuthority"
}

/** Result of verification. The constructor is module-internal: that keeps Kotlin callers in other Gradle modules out, but any file inside :core can still call it, and internal compiles to public JVM bytecode, so Java callers are not kept out. Within the module only the verifier constructs one, by discipline rather than by the compiler. Holds no validity window: it does not go stale when the presentation expires or is revoked, so callers re-verify on every request. toString redacted. Copies scopes defensively (unmodifiable). */
class VerifiedAuthority internal constructor(val kind: AuthorityKind, val subject: String?, val handle: String?, scopes: Set<AuthorityScope>) {
    val scopes: Set<AuthorityScope> = Collections.unmodifiableSet(scopes.toSet())
    override fun toString(): String = "VerifiedAuthority([redacted])"
}

sealed interface AuthorityVerification {
    data class Verified(val authority: VerifiedAuthority) : AuthorityVerification
    data class Denied(val reason: AuthorityDenial) : AuthorityVerification
}

sealed interface AuthorizationDecision {
    data object Allowed : AuthorizationDecision
    data class Denied(val reason: AuthorityDenial) : AuthorizationDecision
}

/** Named provisional pins. Each KDoc line says what changes if the maintainers decide otherwise. */
object AuthorityPins {
    /** The verified subject must equal the stored owner string exactly (case-sensitive). Provisional: if the maintainers decide otherwise, the one comparison in OwnershipDecision changes. */
    const val OWNER_IS_EXACT_SUBJECT = true
    /** A missing object and another caller's object give the same denial value NOT_OWNER. Provisional: if the maintainers decide otherwise, add a distinct reason and split one branch. */
    const val FOREIGN_OBJECT_LOOKS_ABSENT = true
    /** The idempotency key space is (verified subject, key). Provisional: if the maintainers decide otherwise, the map key in IdempotencyBinding changes. */
    const val KEY_SPACE_IS_PER_SUBJECT = true
    /** The scope count is three. Provisional: if the maintainers decide otherwise, AuthorityScope and the OperationClass table change. */
    const val SCOPE_COUNT = 3
    /** An authority is valid strictly before its expiry, with no skew. Provisional: if the maintainers decide otherwise, the one comparison in AuthorityVerifier changes. */
    const val EXPIRY_IS_EXCLUSIVE = true
    /** A revocation names exactly one handle. Provisional: if the maintainers decide otherwise, the lookup in AuthorityVerifier changes. */
    const val REVOCATION_IS_PER_HANDLE = true
    /** An ACCOUNT follows the guest rules with no extra rights. Provisional: if the maintainers decide otherwise, AuthorityVerifier gains a branch. */
    const val ACCOUNT_FOLLOWS_GUEST_RULES = true
}
