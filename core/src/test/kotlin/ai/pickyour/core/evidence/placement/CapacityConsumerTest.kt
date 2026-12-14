package ai.pickyour.core.evidence.placement

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.math.BigInteger

/** Synthetic caller-supplied budgets exercise the consumer, not hardware measurement. */
class CapacityConsumerTest {
    @Test
    fun observedBudgetDoesNotBecomeDeclaredCapacityOrAnUnknownPass() {
        fun budget(capacity: String): PlacementMemoryCase {
            val draft = PlacementMemoryDraft()
            draft.pools[0] = TestPool(capacity = capacity)
            draft.allocations[0] = TestAllocation(bytes = "18")
            return draft.freeze()
        }

        // The first two values stand in for different caller-provided facts. Neither is
        // measured by this fixture, and both results remain conditional on qualification.
        val declared = budget("24").result()
        val observed = budget("16").result()
        assertEquals(PlacementOutcome.PASS, declared.poolChecks().single().outcome)
        assertEquals(BigInteger.valueOf(24), declared.poolChecks().single().capacityLower)
        assertEquals(PlacementOutcome.FAIL, observed.poolChecks().single().outcome)
        assertEquals(BigInteger.valueOf(16), observed.poolChecks().single().capacityLower)
        assertTrue(declared.conditionalCapacity)
        assertTrue(observed.conditionalCapacity)

        // A declared value without the capacity qualification cannot substitute for
        // the missing evidence, even when its arithmetic would otherwise pass.
        val unknown = budget("24").result {
            it.key.requestedPath == "/pools/pool.1/budget/capacity/lower"
        }.poolChecks().single()
        assertEquals(PlacementOutcome.UNKNOWN, unknown.outcome)
        assertFalse(unknown.mayNotFit)
    }
}
