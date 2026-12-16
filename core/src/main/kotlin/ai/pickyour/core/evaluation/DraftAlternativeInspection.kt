package ai.pickyour.core.evaluation

import java.util.Collections

/** Limits of these local rule observations, not unavailable values silently treated as zero. */
enum class DraftAlternativeGap {
    OBJECTIVE_TEXT_NOT_INTERPRETED, EXTERNAL_EVIDENCE_APPLICABILITY_NOT_ESTABLISHED,
    COST_COMPARISON_UNAVAILABLE, RESOURCE_COMPARISON_UNAVAILABLE, MEASURED_QUALITY_UNAVAILABLE,
    RUNTIME_READINESS_NOT_ESTABLISHED,
}

sealed interface DraftAlternativePreparation {
    class Ready(val request: DraftAlternativeInspectionRequest) : DraftAlternativePreparation
    data class Unavailable(val reason: CompatibleOptionsUnavailable) : DraftAlternativePreparation
}

/**
 * One exact option from an already completed compatible-options request. The stored current choice,
 * candidate and slot-empty context use the same captured workload, catalog and ruleset. This capture
 * supplies no source-liveness, command, price, objective-policy or frozen-report authority.
 */
class DraftAlternativeInspectionRequest private constructor(
    private val parent: DraftCompatibleOptionsRequest,
    private val result: DraftCompatibleOptionsOutcome.Completed,
    private val option: DraftCompatibleOption,
    internal val current: DraftDiagnosticContext,
    internal val candidate: DraftDiagnosticContext,
    val currentSelectionJson: String?,
) {
    val profile: String = PROFILE
    val compatibleOptionsProfile: String get() = parent.profile
    val binding: DraftCompatibleOptionsBinding get() = parent.binding
    val verdict: CompatibleOptionVerdict get() = option.verdict
    val candidateIdentity: CompatibleOptionIdentity get() = option.identity
    val candidateSelectionJson: String = option.selection.toJson().toString()
    val currentContextJson: String = current.bytes().decodeToString()
    val candidateContextJson: String = candidate.bytes().decodeToString()
    val slotEmptyContextJson: String = parent.baseline.bytes().decodeToString()
    val unrepresentedFieldGroups: List<String> = alternativeList(parent.unrepresentedFieldGroups)
    val gaps: Set<DraftAlternativeGap> = Collections.unmodifiableSet(LinkedHashSet(DraftAlternativeGap.entries))
    internal val baselineFindings: List<DraftRuleFinding> = alternativeList(result.baselineFindings.map(::copyFinding))
    internal val reasons: List<DraftCompatibleOptionReason> = alternativeList(option.reasons.map {
        DraftCompatibleOptionReason(it.baselineOutcome, copyFinding(it.finding))
    })
    internal fun catalogBytes(): ByteArray = parent.catalogBytes()
    internal fun rulesetBytes(): ByteArray = parent.rulesetBytes()
    fun belongsTo(request: DraftCompatibleOptionsRequest, completed: DraftCompatibleOptionsOutcome.Completed,
        selected: DraftCompatibleOption): Boolean = parent === request && result === completed && option === selected
    override fun toString(): String = "DraftAlternativeInspectionRequest"

    companion object {
        const val PROFILE = "local-stored-draft-alternative-observations/1"

        /** Repeated same-byte captures and equal-looking options do not substitute for these objects. */
        fun prepare(parent: DraftCompatibleOptionsRequest, result: DraftCompatibleOptionsOutcome.Completed,
            option: DraftCompatibleOption): DraftAlternativePreparation {
            if (!result.belongsTo(parent) || result.options.none { it === option })
                return DraftAlternativePreparation.Unavailable(CompatibleOptionsUnavailable.BINDING_MISMATCH)
            val candidate = parent.options.singleOrNull { it.first === option.selection }?.second
                ?: return DraftAlternativePreparation.Unavailable(CompatibleOptionsUnavailable.INVALID_OUTPUT)
            return when (val captured = parent.captureCurrentContext()) {
                is DraftCurrentContextCapture.Unavailable -> DraftAlternativePreparation.Unavailable(captured.reason)
                is DraftCurrentContextCapture.Ready -> DraftAlternativePreparation.Ready(DraftAlternativeInspectionRequest(
                    parent, result, option, captured.context, candidate, captured.selection?.toJson()?.toString()))
            }
        }
    }
}

/**
 * Full observations of the same literal rule under three captured contexts. An outcome transition
 * is not a causal claim or a measured improvement; skipped and unknown keep their separate meaning.
 * The optional candidate reason is the existing slot-empty verdict explanation, without reranking.
 */
class DraftAlternativeRuleObservation internal constructor(
    val ruleId: String,
    val current: DraftRuleFinding,
    val candidate: DraftRuleFinding,
    val slotEmpty: DraftRuleFinding,
    val candidateReason: DraftCompatibleOptionReason?,
) {
    val outcomeChanged: Boolean get() = current.outcome != candidate.outcome
    val detailsChanged: Boolean get() = !sameFinding(current, candidate)
    /** Literal outcome classification of the three captured findings; never a cause or ranking. */
    val attribution: DraftAlternativeAttribution =
        DraftAlternativeAttribution.of(current.outcome, candidate.outcome, slotEmpty.outcome)
    override fun toString(): String = "DraftAlternativeRuleObservation"
}

/**
 * How one rule's alternative outcome relates to the current choice and to the same slot left
 * empty. A failure that also occurs with the slot empty is inherited from the rest of the saved
 * context and is never counted as introduced by the alternative. Unknown is never promoted to a
 * pass or a failure, and a change involving skipped is reported without an improvement claim.
 */
enum class DraftAlternativeAttribution {
    /** Fails for the current choice, the alternative and the empty slot alike. */
    INHERITED_FAILURE,
    /** Fails with the slot empty and for the alternative; the current choice has another outcome. */
    INHERITED_FAILURE_NOT_RESOLVED,
    /** Fails for the current choice and the alternative, but not with the slot empty. */
    RETAINED_FAILURE,
    /** Fails only for the alternative: neither the current choice nor the empty slot fails. */
    INTRODUCED_FAILURE,
    /** Fails for the current choice and passes for the alternative. */
    RESOLVED_FAILURE,
    /** Unknown for both the current choice and the alternative. */
    REMAINING_UNKNOWN,
    /** Unknown for the alternative while the current choice has a determined or skipped outcome. */
    INTRODUCED_UNKNOWN,
    /** Unknown for the current choice and passes for the alternative. */
    RESOLVED_UNKNOWN,
    /** Another outcome change, such as to or from skipped; no improvement is claimed. */
    OTHER_OUTCOME_CHANGE,
    /** The current choice and the alternative have the same pass or skipped outcome. */
    UNCHANGED,
    ;

    companion object {
        internal fun of(current: String, candidate: String, slotEmpty: String): DraftAlternativeAttribution = when {
            candidate == FAIL && slotEmpty == FAIL -> if (current == FAIL) INHERITED_FAILURE else INHERITED_FAILURE_NOT_RESOLVED
            candidate == FAIL -> if (current == FAIL) RETAINED_FAILURE else INTRODUCED_FAILURE
            current == FAIL && candidate == PASS -> RESOLVED_FAILURE
            candidate == UNKNOWN -> if (current == UNKNOWN) REMAINING_UNKNOWN else INTRODUCED_UNKNOWN
            current == UNKNOWN && candidate == PASS -> RESOLVED_UNKNOWN
            current == candidate -> UNCHANGED
            else -> OTHER_OUTCOME_CHANGE
        }
        private const val PASS = "pass"
        private const val FAIL = "fail"
        private const val UNKNOWN = "unknown"
    }
}

/**
 * Counts of every attribution, in declaration order, for one completed inspection. The counts sum to
 * the number of observations. They summarize local rule outcomes only and are not a score, ranking,
 * cost, resource or readiness comparison.
 */
class DraftAlternativeTradeoffs internal constructor(observations: List<DraftAlternativeRuleObservation>) {
    val counts: Map<DraftAlternativeAttribution, Int> = Collections.unmodifiableMap(
        LinkedHashMap<DraftAlternativeAttribution, Int>().also { map ->
            DraftAlternativeAttribution.entries.forEach { kind -> map[kind] = observations.count { it.attribution == kind } }
        })
    val total: Int = observations.size
    fun count(kind: DraftAlternativeAttribution): Int = counts.getValue(kind)
    val introducedFailures: Int get() = count(DraftAlternativeAttribution.INTRODUCED_FAILURE)
    val resolvedFailures: Int get() = count(DraftAlternativeAttribution.RESOLVED_FAILURE)
    val inheritedFailures: Int get() = count(DraftAlternativeAttribution.INHERITED_FAILURE) +
        count(DraftAlternativeAttribution.INHERITED_FAILURE_NOT_RESOLVED)
    val unknownForAlternative: Int get() = count(DraftAlternativeAttribution.REMAINING_UNKNOWN) +
        count(DraftAlternativeAttribution.INTRODUCED_UNKNOWN)
    /**
     * Positions, in full rule order, of every row whose attribution is not [DraftAlternativeAttribution.UNCHANGED].
     * This covers every other attribution, including retained failures and other outcome changes.
     */
    val differenceIndices: List<Int> = Collections.unmodifiableList(
        observations.indices.filter { observations[it].attribution != DraftAlternativeAttribution.UNCHANGED })
    override fun toString(): String = "DraftAlternativeTradeoffs"
}

sealed class DraftAlternativeOutcome protected constructor(private val request: DraftAlternativeInspectionRequest) {
    fun belongsTo(expected: DraftAlternativeInspectionRequest): Boolean = request === expected
    class Completed internal constructor(request: DraftAlternativeInspectionRequest,
        observations: List<DraftAlternativeRuleObservation>) : DraftAlternativeOutcome(request) {
        val observations: List<DraftAlternativeRuleObservation> = alternativeList(observations)
        val tradeoffs: DraftAlternativeTradeoffs = DraftAlternativeTradeoffs(this.observations)
    }
    class Unavailable internal constructor(request: DraftAlternativeInspectionRequest,
        val reason: CompatibleOptionsUnavailable) : DraftAlternativeOutcome(request)
}

/**
 * At most two calls to the unchanged bounded evaluator. It reads no storage and produces no shared
 * Build, EvaluationReport, cost or readiness result. Any rejection/cancellation discards every row.
 */
class DraftAlternativeInspector(maxWorkPerEvaluation: Int = 250_000) {
    private val evaluator = FrozenDiagnosticEvaluator(maxWorkPerEvaluation)

    fun inspect(request: DraftAlternativeInspectionRequest, cancelled: () -> Boolean = { false }): DraftAlternativeOutcome {
        fun unavailable(reason: CompatibleOptionsUnavailable) = DraftAlternativeOutcome.Unavailable(request, reason)
        fun retired() = Thread.currentThread().isInterrupted || cancelled()
        fun run(context: DraftDiagnosticContext) = evaluator.evaluateDraft(context, request.catalogBytes(), request.rulesetBytes())
        if (retired()) return unavailable(CompatibleOptionsUnavailable.CANCELLED)
        val current = run(request.current)
        if (current is DraftRuleEvaluation.Rejected)
            return unavailable(CompatibleOptionsUnavailable.valueOf(current.reason.name))
        if (retired()) return unavailable(CompatibleOptionsUnavailable.CANCELLED)
        val candidate = run(request.candidate)
        if (candidate is DraftRuleEvaluation.Rejected)
            return unavailable(CompatibleOptionsUnavailable.valueOf(candidate.reason.name))
        if (retired()) return unavailable(CompatibleOptionsUnavailable.CANCELLED)
        val before = (current as DraftRuleEvaluation.Evaluated).findings
        val after = (candidate as DraftRuleEvaluation.Evaluated).findings
        val empty = request.baselineFindings
        val ids = empty.map { it.ruleId }
        val idSet = ids.toSet()
        if (ids.size != idSet.size || before.map { it.ruleId } != ids || after.map { it.ruleId } != ids ||
            (before + after + empty).any { it.outcome !in OUTCOMES })
            return unavailable(CompatibleOptionsUnavailable.INVALID_OUTPUT)
        val reasons = request.reasons.associateBy { it.finding.ruleId }
        if (reasons.size != request.reasons.size || reasons.keys.any { it !in idSet })
            return unavailable(CompatibleOptionsUnavailable.INVALID_OUTPUT)
        val rows = ids.indices.map { index ->
            val reason = reasons[ids[index]]
            if (reason != null && (reason.baselineOutcome != empty[index].outcome || !sameFinding(reason.finding, after[index])))
                return unavailable(CompatibleOptionsUnavailable.INVALID_OUTPUT)
            DraftAlternativeRuleObservation(ids[index], before[index], after[index], empty[index], reason)
        }
        if (retired()) return unavailable(CompatibleOptionsUnavailable.CANCELLED)
        return DraftAlternativeOutcome.Completed(request, rows)
    }

    companion object { private val OUTCOMES = setOf("pass", "fail", "unknown", "skipped") }
}

private fun sameFinding(a: DraftRuleFinding, b: DraftRuleFinding): Boolean =
    a.ruleId == b.ruleId && a.outcome == b.outcome && a.severity == b.severity && a.code == b.code &&
        a.message == b.message && a.remediation == b.remediation && a.selectionIds == b.selectionIds
private fun copyFinding(f: DraftRuleFinding): DraftRuleFinding = DraftRuleFinding(
    f.ruleId, f.outcome, f.severity, f.code, f.message, f.remediation, alternativeList(f.selectionIds))
private fun <T> alternativeList(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))
