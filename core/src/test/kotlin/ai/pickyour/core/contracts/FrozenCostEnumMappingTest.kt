package ai.pickyour.core.contracts

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FrozenCostEnumMappingTest {
    @Test fun `distinct line enum and decimal values remain paired through typed decoding`() {
        val mapper = ObjectMapper()
        val input = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/cost-estimate.json"))
            .use { mapper.readTree(it) as ObjectNode }
        val first = input["line_items"][0] as ObjectNode
        val second = input["line_items"][1] as ObjectNode
        first.put("meter", "input_tokens_1m").put("method", "measured").put("confidence", "high")
        (first["amount"] as ObjectNode).put("amount", "0.100000000001")
        second.put("meter", "one_time").put("method", "manual_override").put("confidence", "medium")
        (second["amount"] as ObjectNode).put("amount", "123456789.1200")
        input.put("coverage", "unknown")

        val decoder = FrozenCostEstimateDecoder()
        val result = decoder.decode(mapper.writeValueAsBytes(input).inputStream())
        assertTrue(result is FrozenCostEstimateDecoding.Decoded)
        val estimate = (result as FrozenCostEstimateDecoding.Decoded).estimate
        assertEquals(FrozenCostCoverage.UNKNOWN, estimate.coverage)
        assertEquals(2, estimate.lineItems.size)
        with(estimate.lineItems[0]) {
            assertEquals(FrozenCostMeter.INPUT_TOKENS_1M, meter)
            assertEquals(FrozenCostMethod.MEASURED, method)
            assertEquals(FrozenCostConfidence.HIGH, confidence)
            assertEquals("0.100000000001", amount.amount)
        }
        with(estimate.lineItems[1]) {
            assertEquals(FrozenCostMeter.ONE_TIME, meter)
            assertEquals(FrozenCostMethod.MANUAL_OVERRIDE, method)
            assertEquals(FrozenCostConfidence.MEDIUM, confidence)
            assertEquals("123456789.1200", amount.amount)
        }
        val roundTrip = decoder.decode(estimate.json.byteInputStream()) as FrozenCostEstimateDecoding.Decoded
        assertEquals(listOf("0.100000000001", "123456789.1200"), roundTrip.estimate.lineItems.map { it.amount.amount })
        assertEquals(listOf(FrozenCostMethod.MEASURED, FrozenCostMethod.MANUAL_OVERRIDE),
            roundTrip.estimate.lineItems.map { it.method })
    }
}
