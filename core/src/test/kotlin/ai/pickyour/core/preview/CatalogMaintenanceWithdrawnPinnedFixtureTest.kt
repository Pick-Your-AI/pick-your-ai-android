package ai.pickyour.core.preview

import ai.pickyour.core.cache.ArtifactHash
import ai.pickyour.core.cache.CacheRead
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.security.MessageDigest

/**
 * Withdrawn display right / superseded pin. Issue #55 catalog maintenance: an
 * exact pin whose recorded version has been withdrawn must report EXACT_VERSION_MISSING and must
 * never substitute a newer "latest" version of the same identity. Through PreviewCatalogPinResolver
 * .resolve (PreviewCatalogPinResolver.kt:31) and its exact() match (PreviewCatalogPinResolver.kt:78-80),
 * a missing exact version yields EXACT_VERSION_MISSING. No production code is changed.
 */
class CatalogMaintenanceWithdrawnPinnedFixtureTest {
    private val mapper = ObjectMapper()
    private fun document() = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/catalog.json"))
        .use { mapper.readTree(it) as ObjectNode }
    private fun model(root: ObjectNode) = root["items"].single { it["kind"].textValue() == "model" } as ObjectNode
    private fun bytes(root: ObjectNode) = mapper.writeValueAsBytes(root)
    private fun hash(bytes: ByteArray) = ArtifactHash(MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun browser(root: ObjectNode) = requireNotNull(PreviewCatalogBrowser.read(bytes(root)))

    @Test
    fun `a withdrawn exact pin reports exact version missing and substitutes no latest`() {
        val root = document()
        val original = model(root)
        original.put("version", "v09-recorded")
        val latest = original.deepCopy() as ObjectNode
        latest.put("version", "v100-latest")
        (root["items"] as ArrayNode).add(latest)
        val payload = bytes(root)
        val resolver = PreviewCatalogPinResolver { CacheRead.Available(hash(payload), payload) }
        // The recorded exact version still resolves to its own bytes.
        val recorded = PreviewCatalogPin(original["id"].textValue(), "v09-recorded", hash(payload).hex)
        val resolved = resolver.resolve(recorded, null) as PreviewCatalogPinResolution.Available
        assertEquals("v09-recorded", resolved.detail.item.version)
        // The withdrawn version is absent: EXACT_VERSION_MISSING, and the latest version is NOT substituted.
        val withdrawn = recorded.copy(version = "v09-recorded-withdrawn")
        val missing = resolver.resolve(withdrawn, browser(root)) as PreviewCatalogPinResolution.Unavailable
        assertEquals(PreviewCatalogPinProblem.EXACT_VERSION_MISSING, missing.problem)
    }
}