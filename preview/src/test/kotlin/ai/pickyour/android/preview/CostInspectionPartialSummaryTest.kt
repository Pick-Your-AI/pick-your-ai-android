package ai.pickyour.android.preview

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import android.view.View
import ai.pickyour.core.preview.PreviewComparedValue
import ai.pickyour.core.preview.PreviewComparedValueKind
import ai.pickyour.core.pricing.CostEstimateAdapter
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
    private fun literal(context: Context, raw: String): String {
        val value = PreviewComparedValue.from(raw)
        val escaped = when (value.kind) {
            PreviewComparedValueKind.EMPTY -> "\"\""
            PreviewComparedValueKind.TEXT -> requireNotNull(value.quotedLiteral)
            PreviewComparedValueKind.ABSENT -> error("A recorded cost field cannot be absent here")
        }
        if (value.truncated) return ltr(context, context.getString(R.string.cost_display_truncated, escaped))
        return ltr(context, escaped)
    }
    private fun ltr(context: Context, value: String): String {
        val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        return BidiFormatter.getInstance(rtl).unicodeWrap(value, TextDirectionHeuristics.LTR)
    }
    private fun entriesText(context: Context, values: Collection<String>): String {
        if (values.isEmpty()) return context.getString(R.string.cost_none_declared)
        val shown = values.take(8)
        return context.resources.getQuantityString(R.plurals.cost_display_entries, values.size,
            shown.size, values.size, shown.joinToString("\n") { literal(context, it) })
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
        val expected = context.getString(R.string.cost_unpriced,
            entriesText(context, value.reportedUnpricedSelectionIds))
        assertTrue("Summary carries the unpriced entry line exactly as rendered", text.contains(expected))
        assertTrue("The unpriced selection id stays visible as a quoted literal",
            text.contains(literal(context, "sel_cost_policy")))
        assertTrue(value.reportedUnpricedSelectionIds.contains("sel_cost_policy"))
    }

    @Test fun partialStackSummaryClaimsNoCompleteTotal() {
        val context = context()
        val value = partialStack()
        val text = CostInspectionText.describe(context, value)
        val partialCoverage = context.getString(R.string.cost_coverage, "PARTIAL")
        val completeCoverage = context.getString(R.string.cost_coverage, "COMPLETE")
        assertTrue("Partial coverage stays named on the summary", text.contains(partialCoverage))
        assertFalse("A partial stack never claims complete coverage", text.contains(completeCoverage))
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
