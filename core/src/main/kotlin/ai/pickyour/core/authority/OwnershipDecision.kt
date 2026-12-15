package ai.pickyour.core.authority

/** Decides an operation from verified authority and the stored owner. Seven rules, in order; the declared owner never grants access. Internal, so Kotlin callers outside :core reach it only through AuthorityPolicy; internal is public in JVM bytecode, so this holds for Kotlin callers only. */
internal object OwnershipDecision {
    fun decide(
        authority: AuthorityVerification,
        operation: OperationClass,
        storedOwner: String?,
        declaredOwner: String? = null,
    ): AuthorizationDecision {
        if (operation == OperationClass.PUBLIC_READ) return AuthorizationDecision.Allowed
        val verified = when (authority) {
            is AuthorityVerification.Denied -> return AuthorizationDecision.Denied(authority.reason)
            is AuthorityVerification.Verified -> authority.authority
        }
        if (verified.kind == AuthorityKind.ANONYMOUS) return AuthorizationDecision.Denied(AuthorityDenial.NO_AUTHORITY)
        if (declaredOwner != null && declaredOwner != verified.subject) {
            return AuthorizationDecision.Denied(AuthorityDenial.FORGED_OWNER)
        }
        if (storedOwner == null || storedOwner != verified.subject) return AuthorizationDecision.Denied(AuthorityDenial.NOT_OWNER)
        val required = operation.requiredScope ?: return AuthorizationDecision.Allowed
        if (required !in verified.scopes) return AuthorizationDecision.Denied(AuthorityDenial.SCOPE_INSUFFICIENT)
        return AuthorizationDecision.Allowed
    }
}
