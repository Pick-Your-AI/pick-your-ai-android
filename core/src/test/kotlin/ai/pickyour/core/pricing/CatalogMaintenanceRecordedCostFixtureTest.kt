package ai.pickyour.core.pricing

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * Stale price, recorded-cost side. Issue #55 catalog maintenance: a recorded
 * price whose freshness is not established must say so, never present as accepted pricing.
 * Through the public entry CostEstimateAdapter.inspect (CostEstimateAdapter.kt:84), the
 * InspectedCostEstimate reports CostEvidence.NOT_ESTABLISHED for freshness, free/included
 * treatment and budget pass (CostEstimateAdapter.kt:62-64). No production code is changed.
 */
class CatalogMaintenanceRecordedCostFixtureTest {
    private val mapper = ObjectMapper()
    private val adapter = CostEstimateAdapter()
    private fun fixture(name: String): ObjectNode =
        javaClass.getResourceAsStream("/contracts/v1/examples/$name.json").use { mapper.readTree(it) as ObjectNode }
    private fun inspected(e: ObjectNode = fixture("cost-estimate"), b: ObjectNode = fixture("build")) =
        (adapter.inspect(b.toString().byteInputStream(), e.toString().byteInputStream()) as CostReception.Inspected).estimate

    @Test
    fun `a recorded price with unestablished freshness never presents as accepted pricing`() {
        val result = inspected()
        assertEquals(CostEvidence.NOT_ESTABLISHED, result.freshness)
        assertEquals(CostEvidence.NOT_ESTABLISHED, result.freeOrIncludedTreatment)
        assertEquals(CostEvidence.NOT_ESTABLISHED, result.budgetPass)
    }
}