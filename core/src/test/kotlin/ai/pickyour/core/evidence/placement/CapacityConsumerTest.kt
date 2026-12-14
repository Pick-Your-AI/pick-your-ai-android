package ai.pickyour.core.evidence.placement

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.math.BigInteger

/** The fixture supplies a synthetic budget; it does not establish measured hardware capacity. */
class CapacityConsumerTest {
    @Test
    fun presentCapacityWithoutQualificationCannotProduceAPass() {
        val case = PlacementMemoryDraft().freeze()
        val qualified = case.result().poolChecks().single()
        assertEquals(BigInteger.valueOf(24), qualified.capacityLower)
        assertEquals(BigInteger.valueOf(18), qualified.demandUpper)
        assertEquals(PlacementOutcome.PASS, qualified.outcome)

        // Keep the same answer bytes and demand, but withhold the bound's qualification.
        val unqualified = case.result {
            it.key.requestedPath == "/pools/pool.1/budget/capacity/lower"
        }.poolChecks().single()
        assertEquals(PlacementOutcome.UNKNOWN, unqualified.outcome)
        assertFalse(unqualified.mayNotFit)
    }
}
