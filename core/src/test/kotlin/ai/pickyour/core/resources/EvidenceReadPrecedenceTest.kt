package ai.pickyour.core.resources

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Checks the permitted-read cascade when several facts fail at once. */
class EvidenceReadPrecedenceTest {
    @Test fun `absence and incompatible version take precedence over stale information`() {
        val classifier = EvidenceReadClassifier()
        val allFailed = EvidenceReadFacts(
            access = EvidenceAccessDecision.PERMITTED,
            exists = false,
            versionCompatible = false,
            complete = true,
            current = false,
        )

        assertEquals(EvidenceReadStatus.Unavailable(EvidenceState.ABSENT), classifier.classify(allFailed))
        assertEquals(
            EvidenceReadStatus.Unavailable(EvidenceState.INCOMPATIBLE_VERSION),
            classifier.classify(allFailed.copy(exists = true)),
        )
        assertEquals(
            EvidenceReadStatus.Unavailable(EvidenceState.STALE),
            classifier.classify(allFailed.copy(exists = true, versionCompatible = true)),
        )
    }
}
