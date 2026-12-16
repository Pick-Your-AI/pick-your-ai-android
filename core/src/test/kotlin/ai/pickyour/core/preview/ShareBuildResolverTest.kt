package ai.pickyour.core.preview

import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.math.BigInteger

class ShareBuildResolverTest {
    private val resolver = ShareBuildResolver()
    private fun resource(path: String): ByteArray = requireNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() }
    private fun example(): ByteArray = resource("/contracts/v1/examples/build.json")
    private fun parse(bytes: ByteArray): ObjectNode = (BoundedJsonReader().read(bytes.inputStream()) as JsonInputResult.Parsed).value
    private fun resolve(node: ObjectNode): ShareBuildResolution = resolver.resolve(node.toString().toByteArray().inputStream())

    @Test fun `the fixture build resolves to its exact identity and all six lock fields`() {
        val identities = (resolver.resolve(example().inputStream()) as ShareBuildResolution.Resolved).identities
        assertEquals("build.fixture.1", identities.buildId)
        assertEquals(BigInteger.ONE, identities.buildRevision)
        assertEquals("catalog.fixture.1", identities.locks.catalogSnapshotId)
        assertEquals("rules.fixture.1", identities.locks.rulesetId)
        assertEquals("1.0.0", identities.locks.rulesetVersion)
        assertEquals("dependencies.core.1", identities.locks.dependencyGraphId)
        assertEquals(BigInteger.ONE, identities.locks.dependencyGraphRevision)
        assertEquals("prices.fixture.1", identities.locks.pricebookId)
    }

    @Test fun `an absent pricebook id stays absent and is never filled from current data`() {
        val node = parse(example())
        (node["locks"] as ObjectNode).remove("pricebook_id")
        val identities = (resolve(node) as ShareBuildResolution.Resolved).identities
        assertNull(identities.locks.pricebookId)
    }

    @Test fun `malformed build input is rejected as a typed refusal and never throws`() {
        val result = resolver.resolve("{".toByteArray().inputStream())
        assertEquals(ShareBuildResolution.Rejected(ShareRefusal.INVALID_INPUT), result)
    }

    @Test fun `a build with an unsupported schema version is rejected as unsupported version`() {
        val node = parse(example())
        node.put("schema_version", "2.0.0")
        assertEquals(ShareBuildResolution.Rejected(ShareRefusal.UNSUPPORTED_VERSION), resolve(node))
    }

    @Test fun `a build missing a required member is rejected as a schema mismatch`() {
        val node = parse(example())
        node.remove("locks")
        assertEquals(ShareBuildResolution.Rejected(ShareRefusal.SCHEMA_MISMATCH), resolve(node))
    }
}
