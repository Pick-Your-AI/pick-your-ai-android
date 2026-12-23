package ai.pickyour.core.contracts

import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Compatibility of opaque, fictional v1 extension data; this defines no extension semantics. */
class FrozenCatalogExtensionCompatibilityTest {
    private val decoder = FrozenCatalogDecoder()

    private fun parse(bytes: ByteArray): ObjectNode =
        (BoundedJsonReader().read(bytes.inputStream()) as JsonInputResult.Parsed).value

    @Test fun `v1 snapshot preserves opaque item extension and rejects incompatible documents`() {
        val original = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/catalog.json"))
            .use { parse(it.readBytes()) }
        val first = original["items"][0] as ObjectNode
        val opaque = first.objectNode().put("revision", "0001.2300").putNull("unknown")
        opaque.set<JsonNode>("nested", first.arrayNode().add(true).add(first.objectNode().put("value", "future")))
        first.set<ObjectNode>("extensions", first.objectNode().set<ObjectNode>("x_fixture", opaque))

        val decoded = decoder.decodeSnapshot(original.toString().byteInputStream())
        assertTrue(decoded is FrozenCatalogDecoding.Decoded)
        val snapshot = (decoded as FrozenCatalogDecoding.Decoded).value
        assertEquals(original, parse(snapshot.json.toByteArray()))
        assertEquals(opaque, parse(snapshot.items.first().extensionsJson!!.toByteArray())["x_fixture"])
        val replay = decoder.decodeSnapshot(snapshot.json.byteInputStream())
        assertTrue(replay is FrozenCatalogDecoding.Decoded)
        assertEquals(original, parse((replay as FrozenCatalogDecoding.Decoded).value.json.toByteArray()))

        val unsupported = original.deepCopy().put("schema_version", "2.0.0")
        assertEquals(FrozenCatalogDecoding.UnsupportedVersion, decoder.decodeSnapshot(unsupported.toString().byteInputStream()))
        val unnamespaced = original.deepCopy()
        ((unnamespaced["items"][0] as ObjectNode)["extensions"] as ObjectNode).set<JsonNode>("fixture", opaque)
        assertEquals(FrozenCatalogDecoding.SchemaMismatch, decoder.decodeSnapshot(unnamespaced.toString().byteInputStream()))
        val unknownField = original.deepCopy()
        (unknownField["items"][0] as ObjectNode).put("fixture", "unapproved")
        assertEquals(FrozenCatalogDecoding.SchemaMismatch, decoder.decodeSnapshot(unknownField.toString().byteInputStream()))
    }
}
