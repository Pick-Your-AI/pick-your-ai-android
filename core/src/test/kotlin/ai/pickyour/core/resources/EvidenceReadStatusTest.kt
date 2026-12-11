package ai.pickyour.core.resources

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier

/**
 * Watched-red contract for [EvidenceReadClassifier]: one test per state, one order test and one
 * no-value-escapes test, each named after the behaviour it pins. The existing receiving-side tests
 * in this package are untouched and this class adds no fixture.
 */
class EvidenceReadStatusTest {
    private val classifier = EvidenceReadClassifier()

    private fun facts(
        access: EvidenceAccessDecision = EvidenceAccessDecision.PERMITTED,
        exists: Boolean = true,
        versionCompatible: Boolean = true,
        complete: Boolean = true,
        current: Boolean = true,
    ) = EvidenceReadFacts(access, exists, versionCompatible, complete, current)

    @Test fun `a permitted existing compatible complete current read is available`() {
        assertEquals(EvidenceReadStatus.Available, classifier.classify(facts()))
    }

    @Test fun `missing evidence is absent`() {
        assertEquals(EvidenceReadStatus.Unavailable(EvidenceState.ABSENT),
            classifier.classify(facts(exists = false)))
    }

    @Test fun `an incompatible version is incompatible version`() {
        assertEquals(EvidenceReadStatus.Unavailable(EvidenceState.INCOMPATIBLE_VERSION),
            classifier.classify(facts(versionCompatible = false)))
    }

    @Test fun `an incomplete record is incomplete`() {
        assertEquals(EvidenceReadStatus.Unavailable(EvidenceState.INCOMPLETE),
            classifier.classify(facts(complete = false)))
    }

    @Test fun `a superseded record is stale`() {
        assertEquals(EvidenceReadStatus.Unavailable(EvidenceState.STALE),
            classifier.classify(facts(current = false)))
    }

    @Test fun `a denied reader gets inaccessible and learns nothing about existence`() {
        assertEquals(EvidenceReadStatus.Unavailable(EvidenceState.INACCESSIBLE),
            classifier.classify(facts(access = EvidenceAccessDecision.DENIED)))
    }

    @Test fun `a denied absent read is inaccessible not absent`() {
        assertEquals(EvidenceReadStatus.Unavailable(EvidenceState.INACCESSIBLE), classifier.classify(
            facts(access = EvidenceAccessDecision.DENIED, exists = false)))
    }

    @Test fun `a restricted absent read is refused not absent`() {
        val result = classifier.classify(facts(access = EvidenceAccessDecision.RESTRICTED,
            exists = false, versionCompatible = false, complete = false, current = false))
        assertInstanceOf(EvidenceReadStatus.Refused::class.java, result,
            "a restricted read is refused before any fact is consulted")
        assertFalse(result is EvidenceReadStatus.Unavailable && result.state == EvidenceState.ABSENT,
            "the restricted refusal is not the absent state")
    }

    @Test fun `a refusal and an unavailable result carry no artifact detail`() {
        val refused = classifier.classify(facts(access = EvidenceAccessDecision.RESTRICTED))
        val available = classifier.classify(facts())
        val absent = classifier.classify(facts(exists = false))
        val texts = listOf(refused.toString(), available.toString(), absent.toString())
        fun nonStaticFields(type: Class<*>) =
            type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        assertTrue(nonStaticFields(EvidenceReadStatus.Refused::class.java).isEmpty(),
            "the refusal declares no instance field")
        assertTrue(nonStaticFields(EvidenceReadStatus.Available::class.java).isEmpty(),
            "the available result declares no instance field")
        val absentFields = nonStaticFields(EvidenceReadStatus.Unavailable::class.java)
        assertEquals(1, absentFields.size, "the unavailable result declares exactly one field")
        assertEquals("state", absentFields.single().name)
        texts.forEach { text ->
            assertFalse(text.contains("://"), "no result text carries a URI: $text")
            assertFalse(text.contains("sha256"), "no result text carries a digest: $text")
            assertFalse(text.contains("digest"), "no result text carries a digest marker: $text")
        }
    }
}
