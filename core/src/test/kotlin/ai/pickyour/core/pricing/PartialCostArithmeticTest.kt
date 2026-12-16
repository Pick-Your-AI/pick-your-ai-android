package ai.pickyour.core.pricing

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Synthetic recorded amounts only; this does not calculate a provider quote. */
class PartialCostArithmeticTest {
    private val mapper = ObjectMapper()
    private fun fixture(name: String): ObjectNode =
        javaClass.getResourceAsStream("/contracts/v1/examples/$name.json").use { mapper.readTree(it) as ObjectNode }

    @Test fun `partial recorded amounts add exactly while unpriced selection stays explicit`() {
        val build = fixture("build")
        val estimate = fixture("cost-estimate").put("coverage", "partial")
        (estimate["unpriced_selection_ids"] as ArrayNode).add("sel_compute_profile")
        val lines = estimate["line_items"] as ArrayNode
        (lines[0]["amount"] as ObjectNode).put("amount", "0.10")
        (lines[1]["amount"] as ObjectNode).put("amount", "0.20")
        (estimate["subtotal"] as ObjectNode).put("amount", "0.30")
        (estimate["tax"] as ObjectNode).put("amount", "0.07")
        (estimate["total"] as ObjectNode).put("amount", "0.37")
        val adapter = CostEstimateAdapter()
        fun inspect() = adapter.inspect(build.toString().byteInputStream(), estimate.toString().byteInputStream())

        val result = (inspect() as CostReception.Inspected).estimate
        assertEquals(DeclaredCoverage.PARTIAL, result.declaredCoverage)
        assertEquals(setOf("sel_compute_profile"), result.reportedUnpricedSelectionIds)
        assertEquals(listOf("0.10", "0.20"), result.lines.map { it.amount.amount.encoded })
        assertEquals("0.30", result.reportedSubtotal.amount.encoded)
        assertEquals("0.07", result.reportedTax.amount.encoded)
        assertEquals("0.37", result.reportedTotal.amount.encoded)
        assertEquals(CostEvidence.NOT_ESTABLISHED, result.budgetPass)

        (estimate["total"] as ObjectNode).put("amount", "0.38")
        assertEquals(CostReception.Rejected(CostRejection.INCONSISTENT_AMOUNTS), inspect())
    }
}
