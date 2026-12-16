package ai.pickyour.core.resources

/**
 * The caller's authorization verdict over an evidence read, as a plain value.
 *
 * This is deliberately not an identity, session, capability or service type: the classifier below
 * accepts the verdict a caller already holds and says nothing about how it was reached. RESTRICTED
 * means the authorization boundary says the read must not even be attempted. DENIED means this
 * reader is not opened to the artifact. PERMITTED means the caller may proceed to the facts.
 */
enum class EvidenceAccessDecision { PERMITTED, DENIED, RESTRICTED }

/**
 * The absence and staleness states an evidence read can report. Closed list, one word per state,
 * named from the issue's own vocabulary.
 *
 * INACCESSIBLE: this reader cannot read it. The state asserts nothing about whether the artifact
 * exists. It is never a statement that evidence exists somewhere unreachable.
 */
enum class EvidenceState {
    INACCESSIBLE,
    ABSENT,
    INCOMPATIBLE_VERSION,
    INCOMPLETE,
    STALE,
}

/**
 * The result of classifying an evidence read.
 *
 * [Available] carries no fields: the classifier reports status, not payload. [Unavailable] carries
 * exactly one field: the state word. No result carries a value, URI, digest, revision or any text
 * about the artifact.
 */
sealed interface EvidenceReadStatus {
    data object Available : EvidenceReadStatus
    data class Unavailable(val state: EvidenceState) : EvidenceReadStatus
    data object Refused : EvidenceReadStatus
}

/**
 * The plain inputs a caller supplies. Every field is caller-computed: `versionCompatible` is the
 * result of the caller's requested-versus-recorded revision comparison and `current` is a
 * freshness mark the caller holds. No clock, no arithmetic, no I/O, no network happens here, and
 * no field is a repository type: this classifier is unwired on purpose.
 */
data class EvidenceReadFacts(
    val access: EvidenceAccessDecision,
    val exists: Boolean,
    val versionCompatible: Boolean,
    val complete: Boolean,
    val current: Boolean,
)

/**
 * Classifies one evidence read into the vocabulary of [EvidenceReadStatus].
 *
 * The check order is fixed and documented: access first, so an unauthorized reader learns nothing
 * about existence — a RESTRICTED read is refused before any fact is consulted, and a DENIED reader
 * receives INACCESSIBLE, which asserts nothing about the artifact. Then absent; then
 * incompatible-version; then incomplete; then stale; otherwise available. The cascade is
 * first-match: one failing fact suffices, and the earliest failing check names the state.
 */
class EvidenceReadClassifier {

    fun classify(facts: EvidenceReadFacts): EvidenceReadStatus = when (facts.access) {
        EvidenceAccessDecision.RESTRICTED -> EvidenceReadStatus.Refused
        EvidenceAccessDecision.DENIED -> EvidenceReadStatus.Unavailable(EvidenceState.INACCESSIBLE)
        EvidenceAccessDecision.PERMITTED -> classifyPermitted(facts)
    }

    private fun classifyPermitted(facts: EvidenceReadFacts): EvidenceReadStatus = when {
        !facts.exists -> EvidenceReadStatus.Unavailable(EvidenceState.ABSENT)
        !facts.versionCompatible -> EvidenceReadStatus.Unavailable(EvidenceState.INCOMPATIBLE_VERSION)
        !facts.complete -> EvidenceReadStatus.Unavailable(EvidenceState.INCOMPLETE)
        !facts.current -> EvidenceReadStatus.Unavailable(EvidenceState.STALE)
        else -> EvidenceReadStatus.Available
    }
}
