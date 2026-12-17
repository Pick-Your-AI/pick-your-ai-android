package ai.pickyour.core.evaluation

import ai.pickyour.core.drafts.DraftSelections
import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import ai.pickyour.core.invalidation.DeploymentMode
import java.util.Collections

/** Whether the frozen registry activation makes a T1/T2 kind applicable under the resolved mode. */
enum class ModeRequirement { NEEDED, NOT_NEEDED, DEPENDS_ON_MODE, OPTIONAL }

/** Why a requirement was derived. Wording stays in the UI; this is a stable key, not a verdict. */
enum class ModeRequirementReason {
    /** Registry activation `always`. */
    ALWAYS,
    /** Registry activation `non_api` with a resolved mode other than `api`. */
    NON_API_MODE,
    /** Registry activation `non_api` with the resolved mode `api`. */
    API_MODE,
    /** Registry activation `self_hosted` with the resolved mode `self_hosted`. */
    SELF_HOSTED_MODE,
    /** Registry activation `self_hosted` with a resolved `api` or `managed` mode. */
    NOT_SELF_HOSTED_MODE,
    /**
     * Registry activation `self_hosted` in `hybrid` mode. Frozen v1 limits it to local-serving
     * paths, and no accepted hybrid serving-path policy exists, so this is never decided here.
     */
    HYBRID_SERVING_PATH_UNDECIDED,
    /** Mode-dependent activation while no single enabled primary deployment mode resolves. */
    MODE_UNRESOLVED,
    /** Registry activation `optional`. */
    OPTIONAL_KIND,
}

/** Presence of saved selections against the requirement. Selections are never removed or edited. */
enum class SlotStatus {
    /** Needed, or optional, and an enabled `primary` selection exists. */
    SATISFIED,
    /** Needed, with no enabled selection of this kind. Disabled selections stay listed. */
    MISSING,
    /** Needed, with enabled selections but none in the `primary` role that frozen rules dereference. */
    PRIMARY_MISSING,
    /** Not needed in this mode, but saved selections are retained exactly as entered. */
    RETAINED_NOT_NEEDED,
    /** Not needed, or optional, and nothing is saved for this kind. */
    NOT_SELECTED,
    /**
     * Applicability is not decided here; any saved selections are retained. This covers two cases,
     * so presentation must branch on [ModeRequirementReason]: [ModeRequirementReason.MODE_UNRESOLVED]
     * waits for a mode decision, while [ModeRequirementReason.HYBRID_SERVING_PATH_UNDECIDED] has a
     * resolved `hybrid` mode and waits for a serving-path decision.
     */
    AWAITING_MODE,
    /** Optional, with enabled selections but none in the `primary` role. */
    SELECTED_WITHOUT_PRIMARY,
}

/**
 * One frozen registry kind. Selection IDs are listed in saved order; disabled selections are kept
 * separately so a mode switch can show them without re-enabling, deleting or promoting anything.
 */
class KindRequirementGuidance internal constructor(
    val kind: String,
    val tier: String,
    /** Frozen registry cardinality, `one` or `many`. */
    val cardinality: String,
    val requirement: ModeRequirement,
    val reason: ModeRequirementReason,
    val status: SlotStatus,
    enabledSelectionIds: List<String>,
    disabledSelectionIds: List<String>,
) {
    val enabledSelectionIds: List<String> = Collections.unmodifiableList(ArrayList(enabledSelectionIds))
    val disabledSelectionIds: List<String> = Collections.unmodifiableList(ArrayList(disabledSelectionIds))
    /** Needed but not satisfied by an enabled primary selection. */
    val unmet: Boolean get() = status == SlotStatus.MISSING || status == SlotStatus.PRIMARY_MISSING
    override fun equals(other: Any?) = other is KindRequirementGuidance && kind == other.kind && tier == other.tier &&
        cardinality == other.cardinality && requirement == other.requirement && reason == other.reason &&
        status == other.status && enabledSelectionIds == other.enabledSelectionIds &&
        disabledSelectionIds == other.disabledSelectionIds
    override fun hashCode() = listOf(kind, requirement, reason, status, enabledSelectionIds, disabledSelectionIds).hashCode()
    override fun toString() = "KindRequirementGuidance($kind, $requirement, $status)"
}

/** T1 then T2 guidance in frozen registry order for one resolved (or unresolved) mode. */
class DeploymentModeRequirements internal constructor(val mode: DeploymentMode?, kinds: List<KindRequirementGuidance>) {
    val kinds: List<KindRequirementGuidance> = Collections.unmodifiableList(ArrayList(kinds))
    fun kind(kind: String): KindRequirementGuidance? = kinds.firstOrNull { it.kind == kind }
    val unmetKinds: List<String> get() = kinds.filter { it.unmet }.map { it.kind }
    val retainedNotNeededKinds: List<String> get() = kinds.filter { it.status == SlotStatus.RETAINED_NOT_NEEDED }.map { it.kind }
    /** Kinds in [SlotStatus.AWAITING_MODE]; read each kind's reason to tell a mode wait from a hybrid serving-path wait. */
    val awaitingModeKinds: List<String> get() = kinds.filter { it.status == SlotStatus.AWAITING_MODE }.map { it.kind }
    override fun equals(other: Any?) = other is DeploymentModeRequirements && mode == other.mode && kinds == other.kinds
    override fun hashCode() = 31 * (mode?.hashCode() ?: 0) + kinds.hashCode()
    override fun toString() = "DeploymentModeRequirements($mode)"
}

/** Kinds whose guidance changed between two recomputations, for a visible change description. */
class RequirementTransition internal constructor(
    val before: DeploymentModeRequirements,
    val after: DeploymentModeRequirements,
) {
    private fun changed(test: (KindRequirementGuidance?, KindRequirementGuidance) -> Boolean) =
        Collections.unmodifiableList(after.kinds.filter { test(before.kind(it.kind), it) }.map { it.kind })
    /** Needed and unmet now, but not unmet before (including a kind that only became needed). */
    val newlyUnmet: List<String> = changed { old, new -> new.unmet && old?.unmet != true }
    /**
     * Unmet before and no longer unmet: satisfied, or no longer needed. A kind that only moved into
     * [SlotStatus.AWAITING_MODE] is undecided, not resolved, and is listed in [newlyAwaitingMode].
     */
    val resolved: List<String> = changed { old, new ->
        old?.unmet == true && !new.unmet && new.status != SlotStatus.AWAITING_MODE
    }
    /** Kinds that moved into [SlotStatus.AWAITING_MODE], whatever they were before (for example a gap left undecided). */
    val newlyAwaitingMode: List<String> = changed { old, new ->
        new.status == SlotStatus.AWAITING_MODE && old?.status != SlotStatus.AWAITING_MODE
    }
    /** Saved selections that this change left in place while their kind stopped being needed. */
    val newlyRetainedNotNeeded: List<String> = changed { old, new ->
        new.status == SlotStatus.RETAINED_NOT_NEEDED && old?.status != SlotStatus.RETAINED_NOT_NEEDED
    }
    /** Every kind whose requirement or reason changed, whatever its presence. */
    val requirementChanged: List<String> = changed { old, new -> old?.requirement != new.requirement || old.reason != new.reason }
    /** True when no guidance changed at all. */
    val unchanged: Boolean get() = before == after
    override fun toString() = "RequirementTransition"
}

/**
 * Pure recomputation of T1/T2 "needed / not needed / depends on mode" guidance from the frozen
 * component registry's `activation` values and an already resolved deployment mode.
 *
 * This is planning guidance, not compatibility. It does not evaluate rules, resolve catalog items,
 * enable tiers, mutate or delete selections, repair links, or claim that a satisfied kind is valid.
 * Frozen rules (for example `rule.selfhost.requires.infrastructure`) remain the compatibility authority.
 */
object DeploymentModeRequirementGuidance {
    private const val PRIMARY = "primary"
    private val guidedTiers = listOf("T1", "T2")

    private class RegistryKind(val kind: String, val tier: String, val cardinality: String, val activation: String)

    private val registry: List<RegistryKind> by lazy {
        requireNotNull(javaClass.getResourceAsStream("/contracts/v1/schemas/component-registry.json")).use { stream ->
            val kinds = (BoundedJsonReader().read(stream) as JsonInputResult.Parsed).value["kinds"]
            kinds.properties().map { (kind, definition) ->
                RegistryKind(kind, definition["tier"].textValue(), definition["cardinality"].textValue(),
                    definition["activation"].textValue())
            }.filter { it.tier in guidedTiers }.sortedBy { guidedTiers.indexOf(it.tier) }
        }
    }

    /** A null mode means unresolved: absent, disabled, ambiguous or an unrecognized catalog mode. */
    fun of(components: DraftSelections, mode: DeploymentMode?): DeploymentModeRequirements =
        DeploymentModeRequirements(mode, registry.map { guide(it, components, mode) })

    /** Recompute both sides independently; neither input is changed. */
    fun transition(before: DeploymentModeRequirements, after: DeploymentModeRequirements) = RequirementTransition(before, after)

    private fun guide(entry: RegistryKind, components: DraftSelections, mode: DeploymentMode?): KindRequirementGuidance {
        val (requirement, reason) = requirement(entry.activation, mode)
        val saved = components.selections.filter { it.kind == entry.kind }
        val enabled = saved.filter { it.enabled }
        val hasPrimary = enabled.any { it.role == PRIMARY }
        val status = when (requirement) {
            ModeRequirement.NEEDED -> when {
                hasPrimary -> SlotStatus.SATISFIED
                enabled.isNotEmpty() -> SlotStatus.PRIMARY_MISSING
                else -> SlotStatus.MISSING
            }
            ModeRequirement.NOT_NEEDED -> if (saved.isEmpty()) SlotStatus.NOT_SELECTED else SlotStatus.RETAINED_NOT_NEEDED
            ModeRequirement.DEPENDS_ON_MODE -> SlotStatus.AWAITING_MODE
            ModeRequirement.OPTIONAL -> when {
                hasPrimary -> SlotStatus.SATISFIED
                enabled.isNotEmpty() -> SlotStatus.SELECTED_WITHOUT_PRIMARY
                else -> SlotStatus.NOT_SELECTED
            }
        }
        return KindRequirementGuidance(entry.kind, entry.tier, entry.cardinality, requirement, reason, status,
            enabled.map { it.id }, saved.filterNot { it.enabled }.map { it.id })
    }

    private fun requirement(activation: String, mode: DeploymentMode?): Pair<ModeRequirement, ModeRequirementReason> =
        when (activation) {
            "always" -> ModeRequirement.NEEDED to ModeRequirementReason.ALWAYS
            "optional" -> ModeRequirement.OPTIONAL to ModeRequirementReason.OPTIONAL_KIND
            "non_api" -> when (mode) {
                null -> ModeRequirement.DEPENDS_ON_MODE to ModeRequirementReason.MODE_UNRESOLVED
                DeploymentMode.API -> ModeRequirement.NOT_NEEDED to ModeRequirementReason.API_MODE
                else -> ModeRequirement.NEEDED to ModeRequirementReason.NON_API_MODE
            }
            "self_hosted" -> when (mode) {
                null -> ModeRequirement.DEPENDS_ON_MODE to ModeRequirementReason.MODE_UNRESOLVED
                DeploymentMode.SELF_HOSTED -> ModeRequirement.NEEDED to ModeRequirementReason.SELF_HOSTED_MODE
                DeploymentMode.HYBRID -> ModeRequirement.DEPENDS_ON_MODE to ModeRequirementReason.HYBRID_SERVING_PATH_UNDECIDED
                DeploymentMode.API, DeploymentMode.MANAGED -> ModeRequirement.NOT_NEEDED to ModeRequirementReason.NOT_SELF_HOSTED_MODE
            }
            // Frozen v1 registry values are closed; an unknown value is a contract change, never guessed.
            else -> error("UNSUPPORTED_REGISTRY_ACTIVATION")
        }
}
