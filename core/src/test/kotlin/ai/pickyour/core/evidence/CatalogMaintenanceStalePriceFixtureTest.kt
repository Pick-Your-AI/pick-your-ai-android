package ai.pickyour.core.evidence

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * Stale price, evidence side. Issue #55 catalog maintenance: a CURRENT_STATE
 * price fact that carries no capture date must never present as a dated or version-pinned answer.
 * Through the public entry EvidencePresentationPolicy.present (EvidencePresentationPolicy.kt:74),
 * the freshness for a date-less CURRENT_STATE claim is EvidenceFreshness.DateUnavailable
 * (EvidencePresentationPolicy.kt:84-88). No production code is changed; this is test-only.
 */
class CatalogMaintenanceStalePriceFixtureTest {
    private val identity = EvidenceIdentity("claim.catalog-price", "release.1", "snapshot.fixture", 1)
    private fun claim() = EvidenceClaim(identity, FrozenVerificationStatus.VERIFIED, FactClass.VERSION_PINNED)

    @Test
    fun `a date-less current-state price never presents as dated or version-pinned`() {
        val result = EvidencePresentationPolicy.present(claim().copy(factClass = FactClass.CURRENT_STATE))
        assertEquals(EvidenceFreshness.DateUnavailable(identity), result.freshness)
        assertNull(result.capturedAt)
        // It is neither an AsOf (dated) nor a VersionPinned answer.
        assertFalse(result.freshness is EvidenceFreshness.AsOf)
        assertFalse(result.freshness is EvidenceFreshness.VersionPinned)
    }
}