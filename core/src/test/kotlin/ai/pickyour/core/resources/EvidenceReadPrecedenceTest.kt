package ai.pickyour.core.resources

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Checks the permitted-read cascade when several facts fail at once. */
class EvidenceReadPrecedenceTest {
    @Test fun `permitted read failures follow the documented precedence`() {
        val classifier = EvidenceReadClassifier()
        val allFailed = EvidenceReadFacts(
            access = EvidenceAccessDecision.PERMITTED,
            exists = false,
            versionCompatible = false,
            complete = false,
            current = false,
        )

        assertEquals(EvidenceReadStatus.Unavailable(EvidenceState.ABSENT), classifier.classify(allFailed))
        assertEquals(
            EvidenceReadStatus.Unavailable(EvidenceState.INCOMPATIBLE_VERSION),
            classifier.classify(allFailed.copy(exists = true)),
        )
        assertEquals(
            EvidenceReadStatus.Unavailable(EvidenceState.INCOMPLETE),
            classifier.classify(allFailed.copy(exists = true, versionCompatible = true)),
        )
        assertEquals(
            EvidenceReadStatus.Unavailable(EvidenceState.STALE),
            classifier.classify(allFailed.copy(exists = true, versionCompatible = true, complete = true)),
        )
    }
}
