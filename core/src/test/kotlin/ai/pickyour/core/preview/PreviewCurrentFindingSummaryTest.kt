package ai.pickyour.core.preview

import ai.pickyour.core.evaluation.DraftRuleFinding
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Summary counts and the single finding-directed destination; no readiness or remedy is inferred. */
class PreviewCurrentFindingSummaryTest {
    private fun finding(ruleId: String, outcome: String, severity: String = "error", vararg selections: String) =
        DraftRuleFinding(ruleId, outcome, severity, "code.$ruleId", "message $ruleId", "guidance $ruleId", selections.toList())

    @Test fun outcomesAndFailedSeverityStaySeparate() {
        val summary = PreviewCurrentFindingSummary.of(listOf("sel_a"), listOf(
            finding("r.pass", "pass", "error", "sel_a"),
            finding("r.fail.error", "fail", "error"),
            finding("r.fail.warning", "fail", "warning"),
            finding("r.fail.info", "fail", "info"),
            finding("r.unknown", "unknown", "error", "sel_a"),
            finding("r.unknown.2", "unknown", "warning"),
            finding("r.skipped", "skipped", "error", "sel_a"),
        ))
        assertEquals(1, summary.passed)
        assertEquals(3, summary.failed)
        assertEquals(1, summary.failedErrors)
        assertEquals(1, summary.failedWarnings)
        assertEquals(1, summary.failedInfo)
        assertEquals(2, summary.unknown)
        assertEquals(1, summary.skipped)
        assertNull(summary.target, "Failed findings without a recorded selection offer no destination")
    }

    @Test fun unknownSkippedAndPassedObservationsNeverBecomeTargets() {
        val summary = PreviewCurrentFindingSummary.of(listOf("sel_a", "sel_b"), listOf(
            finding("r.unknown", "unknown", "error", "sel_a"),
            finding("r.skipped", "skipped", "error", "sel_b"),
            finding("r.pass", "pass", "error", "sel_a", "sel_b"),
        ))
        assertEquals(0, summary.failed)
        assertNull(summary.target)
    }

    @Test fun severityRanksBeforeRecordOrderAndRuleId() {
        val summary = PreviewCurrentFindingSummary.of(listOf("sel_first", "sel_second", "sel_third"), listOf(
            finding("r.a.warning", "fail", "warning", "sel_first"),
            finding("r.z.error", "fail", "error", "sel_third"),
            finding("r.info", "fail", "info", "sel_first"),
        ))
        val target = requireNotNull(summary.target)
        assertEquals("r.z.error", target.ruleId)
        assertEquals("error", target.severity)
        assertEquals("sel_third", target.selectionId)
    }

    @Test fun equalSeverityUsesEarliestRecordedSelectionThenRuleId() {
        val recorded = listOf("sel_z_primary", "sel_a_01", "sel_m")
        val byPosition = PreviewCurrentFindingSummary.of(recorded, listOf(
            finding("r.a", "fail", "error", "sel_m"),
            // Evaluator affected IDs are sorted; the recorded order still chooses the destination.
            finding("r.b", "fail", "error", "sel_a_01", "sel_z_primary"),
        ))
        assertEquals("r.b", byPosition.target?.ruleId)
        assertEquals("sel_z_primary", byPosition.target?.selectionId)

        val byRule = PreviewCurrentFindingSummary.of(recorded, listOf(
            finding("r.y", "fail", "warning", "sel_a_01"),
            finding("r.x", "fail", "warning", "sel_a_01"),
        ))
        assertEquals("r.x", byRule.target?.ruleId)
        assertEquals("sel_a_01", byRule.target?.selectionId)
    }

    @Test fun rankingDoesNotDependOnFindingOrder() {
        val recorded = listOf("sel_1", "sel_2", "sel_3")
        val rows = listOf(
            finding("r.c", "fail", "warning", "sel_1"),
            finding("r.b", "fail", "error", "sel_3"),
            finding("r.a", "fail", "error", "sel_2", "sel_3"),
            finding("r.u", "unknown", "error", "sel_1"),
        )
        val expected = PreviewCurrentFindingSummary.of(recorded, rows).target
        assertEquals("r.a", expected?.ruleId)
        assertEquals("sel_2", expected?.selectionId)
        for (order in listOf(rows.reversed(), rows.drop(2) + rows.take(2), listOf(rows[1], rows[3], rows[0], rows[2]))) {
            val target = PreviewCurrentFindingSummary.of(recorded, order).target
            assertEquals(expected?.ruleId, target?.ruleId)
            assertEquals(expected?.selectionId, target?.selectionId)
        }
    }

    @Test fun unrecordedSelectionIdsAreNeverOfferedAsDestinations() {
        val summary = PreviewCurrentFindingSummary.of(listOf("sel_saved"), listOf(
            finding("r.error.foreign", "fail", "error", "sel_from_another_revision"),
            finding("r.warning.saved", "fail", "warning", "sel_from_another_revision", "sel_saved"),
        ))
        assertEquals(2, summary.failed)
        val target = requireNotNull(summary.target)
        assertEquals("r.warning.saved", target.ruleId)
        assertEquals("sel_saved", target.selectionId)

        val none = PreviewCurrentFindingSummary.of(emptyList(), listOf(finding("r.e", "fail", "error", "sel_saved")))
        assertEquals(1, none.failed)
        assertNull(none.target)
    }

    @Test fun anEmptyCompletedCheckIsCountedAsEmptyNotAsReadiness() {
        val summary = PreviewCurrentFindingSummary.of(listOf("sel_a"), emptyList())
        assertEquals(0, summary.passed + summary.failed + summary.unknown + summary.skipped)
        assertNull(summary.target)
    }
}
