package ai.pickyour.core.preview

import ai.pickyour.core.drafts.DraftFoundationRequirement
import ai.pickyour.core.drafts.DraftProjectionProblem
import ai.pickyour.core.drafts.DraftSelections
import ai.pickyour.core.drafts.DraftSnapshotProjection
import ai.pickyour.core.drafts.LocalSelection
import ai.pickyour.core.drafts.ProjectionFixtures
import ai.pickyour.core.drafts.ProjectionInspection
import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PreviewFoundationGuidanceTest {
    private fun selection(kind: String, role: String = "primary", enabled: Boolean = true, id: String = "sel_${kind}_$role") =
        LocalSelection.fromJson(ProjectionFixtures.selection(kind).toJson().put("id", id).put("role", role).put("enabled", enabled))

    private fun complete() = DraftFoundationRequirement.kinds.map { selection(it) }

    private fun missing(selections: List<LocalSelection>) =
        (PreviewFoundationGuidance.assess(selections) as PreviewFoundationGuidance.Missing).choices

    private fun projectionMissingKinds(selections: List<LocalSelection>): Set<String> {
        val content = ProjectionFixtures.content(components = DraftSelections(selections))
        return when (val result = DraftSnapshotProjection.inspect(content, ProjectionFixtures.inputs())) {
            is ProjectionInspection.Withheld -> result.findings.filter { it.problem == DraftProjectionProblem.MISSING_FOUNDATION }
                .map { it.relatedValues.first() }.toSet()
            is ProjectionInspection.Ready -> emptySet()
        }
    }

    @Test fun foundationGuidanceKindsAndRoleExactlyMatchFrozenRequiredFoundationRule() {
        val stream = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/baseline/core-ruleset.json"))
        val root = stream.use { (BoundedJsonReader().read(it) as JsonInputResult.Parsed).value }
        val rule = root.path("rules").single { it.path("id").asText() == "rule.required.foundation" }
        val refs = rule.path("assert").path("args").map { it.path("value").path("ref") }
        assertEquals(DraftFoundationRequirement.kinds, refs.map { it.path("kind").asText() })
        assertEquals(setOf(DraftFoundationRequirement.PRIMARY_ROLE), refs.map { it.path("role").asText() }.toSet())
        assertEquals(DraftFoundationRequirement.kinds, rule.path("affected_kinds").map { it.asText() })
        assertThrows(UnsupportedOperationException::class.java) { (DraftFoundationRequirement.kinds as MutableList).clear() }
    }

    @Test fun emptyDraftListsEveryRequiredFoundationAsNotSelectedInFrozenOrder() {
        val choices = missing(emptyList())
        assertEquals(DraftFoundationRequirement.kinds, choices.map { it.kind })
        assertTrue(choices.all { it.gap == FoundationChoiceGap.NOT_SELECTED })
        assertThrows(UnsupportedOperationException::class.java) { (choices as MutableList).clear() }
        assertEquals(PreviewFoundationGuidance.Unavailable, PreviewFoundationGuidance.assess(null))
        assertEquals(PreviewFoundationGuidance.Answered, PreviewFoundationGuidance.assess(complete()))
    }

    @Test fun disabledAndNonPrimaryChoicesStayIncompleteWithDistinctGaps() {
        val disabled = complete().filter { it.kind != "workload" } + selection("workload", enabled = false)
        assertEquals(listOf(MissingFoundationChoice("workload", FoundationChoiceGap.NOT_ENABLED)), missing(disabled))

        val backup = complete().filter { it.kind != "model" } + selection("model", role = "backup")
        assertEquals(listOf(MissingFoundationChoice("model", FoundationChoiceGap.NO_ENABLED_PRIMARY)), missing(backup))

        val disabledPrimary = complete().filter { it.kind != "model" } +
            selection("model", role = "backup") + selection("model", role = "primary", enabled = false)
        assertEquals(listOf(MissingFoundationChoice("model", FoundationChoiceGap.NO_ENABLED_PRIMARY)), missing(disabledPrimary))

        val extraModels = complete() + selection("model", role = "router")
        assertEquals(PreviewFoundationGuidance.Answered, PreviewFoundationGuidance.assess(extraModels))

        val optionalOnly = listOf(selection("model_provider"))
        assertEquals(DraftFoundationRequirement.kinds, missing(optionalOnly).map { it.kind })
    }

    @Test fun guidanceNamesExactlyTheFoundationsThatSnapshotPreparationWithholds() {
        val cases = listOf(
            emptyList(),
            complete(),
            complete().filter { it.kind != "deployment_mode" },
            complete().filter { it.kind != "context_policy" } + selection("context_policy", enabled = false),
            complete().filter { it.kind != "workload" } + selection("workload", role = "backup"),
            DraftFoundationRequirement.kinds.map { selection(it, role = "backup", enabled = false) },
            complete() + selection("model", role = "router", enabled = false),
        )
        for (selections in cases) {
            val expected = projectionMissingKinds(selections)
            val actual = when (val guidance = PreviewFoundationGuidance.assess(selections)) {
                PreviewFoundationGuidance.Answered -> emptySet()
                is PreviewFoundationGuidance.Missing -> guidance.choices.map { it.kind }.toSet()
                PreviewFoundationGuidance.Unavailable -> fail("acknowledged selections are always assessed")
            }
            assertEquals(expected, actual)
        }
    }

    @Test fun assessmentNeverChangesSelectionsAndMissingRejectsAnEmptyList() {
        val selections = complete().filter { it.kind != "model" } + selection("model", role = "backup", enabled = false)
        val before = selections.map { it.toJson() }
        PreviewFoundationGuidance.assess(selections)
        assertEquals(before, selections.map { it.toJson() })
        assertThrows(IllegalArgumentException::class.java) { PreviewFoundationGuidance.Missing(emptyList()) }
    }
}
