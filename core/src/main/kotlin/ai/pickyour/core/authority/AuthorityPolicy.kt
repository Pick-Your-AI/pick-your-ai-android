package ai.pickyour.core.authority

/** Disabled by default and unwired: a disabled policy denies every operation, public reads included. */
class AuthorityPolicy private constructor(private val enabled: Boolean) {
    fun authorize(
        authority: AuthorityVerification,
        operation: OperationClass,
        storedOwner: String?,
        declaredOwner: String? = null,
    ): AuthorizationDecision {
        if (!enabled) return AuthorizationDecision.Denied(AuthorityDenial.DISABLED)
        return OwnershipDecision.decide(authority, operation, storedOwner, declaredOwner)
    }

    companion object {
        val DISABLED = AuthorityPolicy(false)
        internal fun enabledForTests() = AuthorityPolicy(true)
    }
}
