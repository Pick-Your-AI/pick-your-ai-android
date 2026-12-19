package ai.pickyour.core.pricing

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * Stale price, recorded-cost side. Issue #55 catalog maintenance: an estimate recorded against a
 * pricebook the build no longer pins must be rejected, never shown as current pricing. Through the
 * public entry CostEstimateAdapter.inspect (CostEstimateAdapter.kt:84) the pricebook binding is
 * compared with the build's lock (CostEstimateAdapter.kt:93-95). No production code is changed.
 */
class CatalogMaintenanceRecordedCostFixtureTest {
    private val mapper = ObjectMapper()
    private val adapter = CostEstimateAdapter()
    private fun fixture(name: String): ObjectNode =
        javaClass.getResourceAsStream("/contracts/v1/examples/$name.json").use { mapper.readTree(it) as ObjectNode }

    @Test
    fun `a recorded cost bound to a superseded pricebook is rejected, not shown as current pricing`() {
        val estimate = fixture("cost-estimate")
        val build = fixture("build")
        val pinned = build["locks"]["pricebook_id"].textValue()
        // Control: the estimate recorded against the pinned pricebook is inspected.
        assertTrue(adapter.inspect(build.toString().byteInputStream(), estimate.toString().byteInputStream()) is CostReception.Inspected)
        // The build has moved to a newer pricebook; the estimate still names the old one.
        val moved = build.deepCopy()
        (moved["locks"] as ObjectNode).put("pricebook_id", pinned.dropLast(1) + if (pinned.last() == 'a') "b" else "a")
        val result = adapter.inspect(moved.toString().byteInputStream(), estimate.toString().byteInputStream())
        assertEquals(CostRejection.BINDING_MISMATCH, (result as CostReception.Rejected).reason)
    }
}
