package ai.pickyour.core.comparison

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream

/**
 * Engine-boundary admission rules for a selected cost estimate: a blank requested identity is
 * refused before matching, a duplicate line id keeps its own rejection reason, and a rejected
 * input never becomes a recorded comparison. Facts about supplied records only.
 */
class SelectedCostAdmissionReasonTest {
    private val mapper = ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
    private fun fixture(name: String): ObjectNode =
        javaClass.getResourceAsStream("/contracts/v1/examples/$name.json").use {
            mapper.readTree(it) as ObjectNode
        }
    private fun snapshot(build: ObjectNode): ComparisonSnapshot =
        assertInstanceOf(SnapshotRead.Available::class.java,
            ComparisonSnapshot.read(build.toString().byteInputStream(),
                SnapshotIdentity(build["id"].textValue(), build["revision"].bigIntegerValue()))
        ).snapshot
    private fun load(
        selected: ComparisonSnapshot, estimate: ObjectNode,
        expected: String = estimate["id"].textValue(),
    ): HistoricalCostInput =
        SelectedCostEstimate.read(selected, expected, estimate.toString().byteInputStream())
    private fun rejected(reason: HistoricalCostProblem, result: HistoricalCostInput) {
        assertEquals(HistoricalCostInput.Unavailable(reason), result)
    }
    private fun admitted(
        selected: ComparisonSnapshot, estimate: ObjectNode = fixture("cost-estimate"),
    ): HistoricalCostInput.Available =
        assertInstanceOf(HistoricalCostInput.Available::class.java, load(selected, estimate))
    private class TrackedInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() { closed = true }
    }

    @Test fun `blank requested estimate identity is refused before matching`() {
        val selected = snapshot(fixture("build"))
        val estimate = fixture("cost-estimate")
        val input = TrackedInput(estimate.toString().toByteArray())
        for (requested in listOf("", "   ")) {
            assertThrows(IllegalArgumentException::class.java) {
                SelectedCostEstimate.read(selected, requested, input)
            }
        }
        assertFalse(input.closed)
        assertEquals("estimate.fixture.1", estimate["id"].textValue())
    }

    @Test fun `duplicate line id keeps its own rejection reason at the selected boundary`() {
        val selected = snapshot(fixture("build"))
        val duplicate = fixture("cost-estimate")
        val duplicated = duplicate["line_items"][0].deepCopy<ObjectNode>()
        (duplicate["line_items"] as ArrayNode).add(duplicated)
        val input = TrackedInput(duplicate.toString().toByteArray())
        val unavailable = SelectedCostEstimate.read(
            selected, duplicate["id"].textValue(), input)
        rejected(HistoricalCostProblem.DUPLICATE_ID, unavailable)
        assertFalse(input.closed)
        val compared = SelectedCostComparator.compare(
            selected, selected, unavailable, admitted(selected))
        assertNull(compared.recorded)
        assertSame(unavailable, compared.beforeInput)
        assertEquals(SelectedCostComparisonState.NOT_COMPARED, compared.state)
        val reversed = SelectedCostComparator.compare(
            selected, selected, admitted(selected), unavailable)
        assertNull(reversed.recorded)
        assertSame(unavailable, reversed.afterInput)
        assertEquals(SelectedCostComparisonState.NOT_COMPARED, reversed.state)
    }
}
