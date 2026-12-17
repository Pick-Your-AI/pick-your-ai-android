package ai.pickyour.android.preview

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import ai.pickyour.core.pricing.CostEstimateAdapter
import ai.pickyour.core.pricing.CostEvidence
import ai.pickyour.core.pricing.CostReception
import ai.pickyour.core.pricing.InspectedCostEstimate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

/** A partially priced stack names its unpriced entries on the summary and never claims complete coverage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CostInspectionPartialSummaryTest {
    private fun context(locale: Locale = Locale.US): Context {
        val application = RuntimeEnvironment.getApplication()
        val config = Configuration(application.resources.configuration)
        config.setLocales(LocaleList(locale))
        return application.createConfigurationContext(config)
    }
    private fun fixture(name: String): JSONObject =
        context().assets.open("$name.json").bufferedReader(Charsets.UTF_8).use { reader ->
            JSONObject(reader.readText())
        }
    private fun inspect(estimate: JSONObject): InspectedCostEstimate {
        val result = CostEstimateAdapter().inspect(
            fixture("build").toString().byteInputStream(), estimate.toString().byteInputStream())
        assertTrue("Synthetic setup must pass the existing adapter before presentation",
            result is CostReception.Inspected)
        return (result as CostReception.Inspected).estimate
    }
    /** A priced selection keeps its lines; one enabled selection is explicitly unpriced. */
    private fun partialStack(): InspectedCostEstimate {
        val estimate = fixture("cost-estimate").put("coverage", "partial")
        estimate.put("unpriced_selection_ids", JSONArray().put("sel_cost_policy"))
        return inspect(estimate)
    }

    @Test fun partialStackSummaryNamesTheUnpricedSelections() {
        val context = context()
        val value = partialStack()
        val text = CostInspectionText.describe(context, value)
        assertEquals(setOf("sel_cost_policy"), value.reportedUnpricedSelectionIds.toSet())
        val entries = context.resources.getQuantityString(R.plurals.cost_display_entries, 1,
            1, 1, "\"sel_cost_policy\"")
        val expected = context.getString(R.string.cost_unpriced, entries)
        assertTrue("Summary carries the unpriced selection as a quoted literal", text.contains(expected))
    }

    @Test fun partialSummarySeparatesDeclaredZeroUnclassifiedAndUnpricedSelections() {
        val context = context()
        val estimate = fixture("cost-estimate").put("coverage", "partial")
            .put("unpriced_selection_ids", JSONArray().put("sel_cost_policy"))
        val lines = estimate.getJSONArray("line_items")
        for (index in 0 until lines.length()) {
            lines.getJSONObject(index).getJSONObject("amount").put("amount", "0.00")
        }
        for (name in listOf("subtotal", "tax", "total")) {
            estimate.getJSONObject(name).put("amount", "0.00")
        }
        val value = inspect(estimate)
        val text = CostInspectionText.describe(context, value)
        assertEquals("0.00", value.reportedSubtotal.amount.encoded)
        assertEquals(CostEvidence.NOT_ESTABLISHED, value.freeOrIncludedTreatment)
        assertTrue(text.contains("Known declared line subtotal: 0.00 (canonical \"0.00\"); currency USD"))
        assertTrue(text.contains("Zero recorded amounts do not prove free or included billing."))
        assertTrue(value.unclassifiedActiveSelectionIds.contains("sel_workload"))
        assertTrue(text.contains("Active selections without priced or unpriced classification:"))
        assertTrue(text.contains("Missing classification never means zero cost."))
        assertTrue(text.contains("Explicitly unpriced selections:"))
        assertTrue(text.contains("\"sel_cost_policy\""))
    }

    @Test fun partialStackSummaryClaimsNoCompleteTotal() {
        val context = context()
        val value = partialStack()
        val text = CostInspectionText.describe(context, value)
        val partialCoverage = context.getString(R.string.cost_coverage, "PARTIAL")
        val completeCoverage = context.getString(R.string.cost_coverage, "COMPLETE")
        assertTrue("Partial coverage stays named on the summary", text.contains(partialCoverage))
        assertFalse("A partial stack never claims complete coverage", text.contains(completeCoverage))
        val partialAmounts = Regex(
            """
            Known declared line subtotal: .+
            Declared tax: .+
            Producer-declared sum: .+
            This is not a complete stack price or a proven lower bound\.
            """.trimIndent()
        )
        assertTrue("The subtotal and declared sum stay qualified as partial amounts",
            text.split("\n\n").any(partialAmounts::matches))
        var cursor = -1
        val ordered = listOf(context.getString(R.string.cost_fixture_notice), partialCoverage,
            context.getString(R.string.cost_evidence_limits),
            context.getString(R.string.cost_arithmetic_notice))
        for (line in ordered) {
            val at = text.indexOf(line)
            assertTrue("Summary keeps its lines in order: $line", at > cursor)
            cursor = at
        }
    }
}
