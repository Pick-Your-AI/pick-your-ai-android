package ai.pickyour.core.preview

import ai.pickyour.core.evaluation.DraftRuleFinding

/**
 * Summary of one completed current check for one acknowledged record. Counts keep failed, unknown,
 * skipped and passed observations separate, with failed severity counted independently. This is not a
 * readiness, compatibility, cost or deploy verdict, and unknown or skipped never counts as passed.
 *
 * [target] is one deterministic destination: a failed finding whose affected selection is recorded in
 * the same acknowledged revision. Unknown, skipped and passed observations never become remediation
 * targets. A failed finding that names no recorded selection is counted but offers no destination.
 */
class PreviewCurrentFindingSummary private constructor(
    val passed: Int,
    val failed: Int,
    val failedErrors: Int,
    val failedWarnings: Int,
    val failedInfo: Int,
    val unknown: Int,
    val skipped: Int,
    val target: Target?,
) {
    /** The affected recorded selection of the highest-ranked failed observation. No remedy is inferred. */
    class Target internal constructor(val ruleId: String, val severity: String, val selectionId: String) {
        override fun toString() = "PreviewCurrentFindingSummary.Target"
    }

    override fun toString() = "PreviewCurrentFindingSummary"

    companion object {
        /**
         * Ranking is independent of the evaluator's finding order: severity (error, warning, info, then any
         * other value), then the earliest recorded position of an affected selection, then the rule ID.
         * Selection IDs not present in [recordedSelectionIds] are never offered as a destination.
         */
        fun of(recordedSelectionIds: List<String>, findings: List<DraftRuleFinding>): PreviewCurrentFindingSummary {
            val position = HashMap<String, Int>()
            recordedSelectionIds.forEachIndexed { index, id -> position.putIfAbsent(id, index) }
            val failed = findings.filter { it.outcome == FAIL }
            val candidates = failed.mapNotNull { finding ->
                finding.selectionIds.filter(position::containsKey).minByOrNull(position::getValue)?.let { finding to it }
            }
            val best = candidates.minWithOrNull(compareBy<Pair<DraftRuleFinding, String>>(
                { severityRank(it.first.severity) }, { position.getValue(it.second) }, { it.first.ruleId }))
            return PreviewCurrentFindingSummary(
                passed = findings.count { it.outcome == "pass" },
                failed = failed.size,
                failedErrors = failed.count { it.severity == "error" },
                failedWarnings = failed.count { it.severity == "warning" },
                failedInfo = failed.count { it.severity == "info" },
                unknown = findings.count { it.outcome == "unknown" },
                skipped = findings.count { it.outcome == "skipped" },
                target = best?.let { (finding, selection) -> Target(finding.ruleId, finding.severity, selection) },
            )
        }

        private const val FAIL = "fail"
        private fun severityRank(severity: String) = when (severity) {
            "error" -> 0
            "warning" -> 1
            "info" -> 2
            else -> 3
        }
    }
}
