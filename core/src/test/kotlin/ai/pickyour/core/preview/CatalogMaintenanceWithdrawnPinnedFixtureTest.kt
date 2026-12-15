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
 * Withdrawn display right / superseded pin. Issue #55 catalog maintenance: a pin names the catalog it was
 * taken from. When a newer catalog no longer lists the pinned version (and lists a later one), the pin still
 * resolves from the retained bytes of its own catalog (PreviewCatalogPinResolver.kt:31), reports a missing
 * snapshot when those bytes are gone, and reports EXACT_VERSION_MISSING when it is read against a catalog that
 * does not list its version; it never takes the later version (PreviewCatalogPinResolver.kt:78-80).
 * No production code is changed.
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
    fun `a pinned version withdrawn from a newer catalog still resolves only from its own retained bytes`() {
        val catalogA = document()
        val pinned = model(catalogA)
        pinned.put("version", "v09-recorded")
        val bytesA = bytes(catalogA)
        val pin = PreviewCatalogPin(pinned["id"].textValue(), "v09-recorded", hash(bytesA).hex)

        // Catalog B withdraws v09-recorded and lists a later version of the same identity.
        val catalogB = catalogA.deepCopy()
        val items = catalogB["items"] as ArrayNode
        val index = (0 until items.size()).single { items[it]["version"]?.textValue() == "v09-recorded" }
        items.remove(index)
        items.add((pinned.deepCopy() as ObjectNode).put("version", "v100-latest"))
        val capturedB = browser(catalogB)

        val retained = PreviewCatalogPinResolver { CacheRead.Available(hash(bytesA), bytesA) }
        val resolved = retained.resolve(pin, capturedB) as PreviewCatalogPinResolution.Available
        assertEquals("v09-recorded", resolved.detail.item.version)
        assertEquals(PreviewCatalogPinSource.RETAINED_SNAPSHOT, resolved.source)

        // Without the retained bytes nothing is substituted from the newer catalog.
        val gone = PreviewCatalogPinResolver { CacheRead.Missing }.resolve(pin, capturedB) as PreviewCatalogPinResolution.Unavailable
        assertEquals(PreviewCatalogPinProblem.SNAPSHOT_MISSING, gone.problem)

        // A pin that names catalog B itself, but the withdrawn version, is missing, not upgraded.
        val againstB = pin.copy(snapshotHash = capturedB.hash)
        val missing = retained.resolve(againstB, capturedB) as PreviewCatalogPinResolution.Unavailable
        assertEquals(PreviewCatalogPinProblem.EXACT_VERSION_MISSING, missing.problem)
    }
}
