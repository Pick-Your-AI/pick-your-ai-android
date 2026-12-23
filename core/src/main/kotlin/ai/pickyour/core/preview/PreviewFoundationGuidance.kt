package ai.pickyour.core.preview

import ai.pickyour.core.drafts.DraftFoundationRequirement
import ai.pickyour.core.drafts.LocalSelection
import java.util.Collections

/**
 * Why one required T0/T1 foundation kind is still incomplete in an acknowledged saved revision.
 * These are unanswered choices, not rule failures, compatibility findings or catalog facts.
 */
enum class FoundationChoiceGap {
    /** No selection of this kind is recorded. */
    NOT_SELECTED,
    /** Selections of this kind are recorded, but every one of them is disabled. */
    NOT_ENABLED,
    /** At least one selection of this kind is enabled, but none of the enabled ones has the primary role. */
    NO_ENABLED_PRIMARY,
}

class MissingFoundationChoice(val kind: String, val gap: FoundationChoiceGap) {
    override fun equals(other: Any?) = other is MissingFoundationChoice && kind == other.kind && gap == other.gap
    override fun hashCode() = 31 * kind.hashCode() + gap.hashCode()
    override fun toString() = "MissingFoundationChoice($kind, $gap)"
}

/**
 * Local completion guidance for the frozen rule.required.foundation kinds only. It applies the same
 * required-presence check as snapshot preparation to one acknowledged revision's selections. It does
 * not evaluate the ruleset, decide compatibility, placement or readiness, and it never picks,
 * enables or re-roles a selection. Pending, unsaved or unconfirmed component state stays unavailable.
 */
sealed interface PreviewFoundationGuidance {
    data object Unavailable : PreviewFoundationGuidance
    class Missing(choices: List<MissingFoundationChoice>) : PreviewFoundationGuidance {
        val choices: List<MissingFoundationChoice> = Collections.unmodifiableList(ArrayList(choices))
        init { require(this.choices.isNotEmpty()) { "EMPTY_MISSING_FOUNDATION" } }
    }
    data object Answered : PreviewFoundationGuidance

    companion object {
        /** Null means no acknowledged saved revision is available to inspect. */
        fun assess(selections: List<LocalSelection>?): PreviewFoundationGuidance {
            if (selections == null) return Unavailable
            val missing = DraftFoundationRequirement.kinds.mapNotNull { kind ->
                val ofKind = selections.filter { it.kind == kind }
                val enabled = ofKind.filter { it.enabled }
                val gap = when {
                    ofKind.isEmpty() -> FoundationChoiceGap.NOT_SELECTED
                    enabled.isEmpty() -> FoundationChoiceGap.NOT_ENABLED
                    enabled.count { it.role == DraftFoundationRequirement.PRIMARY_ROLE } != 1 ->
                        FoundationChoiceGap.NO_ENABLED_PRIMARY
                    else -> null
                }
                gap?.let { MissingFoundationChoice(kind, it) }
            }
            return if (missing.isEmpty()) Answered else Missing(missing)
        }
    }
}
