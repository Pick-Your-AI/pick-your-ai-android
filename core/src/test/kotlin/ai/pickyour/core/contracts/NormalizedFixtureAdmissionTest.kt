package ai.pickyour.core.contracts

import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Consumer regression for a fictional normalization golden, not an intake or publication validator. */
class NormalizedFixtureAdmissionTest {
    @Test fun `fictional normalized catalog and rates retain their recorded associations`() {
        val root = requireNotNull(javaClass.getResourceAsStream("/contracts/normalization/fictional-expected.json")).use {
            (BoundedJsonReader().read(it) as JsonInputResult.Parsed).value
        }
        val catalogInput = root["catalog_snapshot"]
        val pricebookInput = root["pricebook"]
        val catalog = (FrozenCatalogDecoder().decodeSnapshot(catalogInput.toString().byteInputStream())
            as FrozenCatalogDecoding.Decoded).value
        val book = (FrozenPricebookDecoder().decode(pricebookInput.toString().byteInputStream())
            as FrozenPricebookDecoding.Decoded).pricebook

        val items = catalog.items.associateBy { it.id }
        assertEquals(4, items.size)
        assertEquals("fixture-r2", items.getValue("cat.d18.model").version)
        assertEquals("fixture-r1", items.getValue("cat.d18.compute").version)
        val rates = book.rates.associateBy { it.id }
        assertEquals(2, rates.size)
        val compute = rates.getValue("rate.d18.compute")
        assertEquals("cat.d18.compute", compute.catalogItemId)
        assertEquals(items.getValue(compute.catalogItemId).version, compute.catalogItemVersion)
        assertEquals("gpu_hour", compute.meter.encoded)
        assertEquals("9007199254740993.123456789010", compute.unitPrice.amount)
        assertEquals(emptyList<String>(), compute.conditions)
        val model = rates.getValue("rate.d18.model")
        assertEquals("cat.d18.model", model.catalogItemId)
        assertEquals(items.getValue(model.catalogItemId).version, model.catalogItemVersion)
        assertEquals("input_tokens_1m", model.meter.encoded)
        assertEquals("0.123456780", model.unitPrice.amount)
        assertEquals(listOf("plan=fixture-alpha", "term=fixture-month"), model.conditions)
        assertEquals("2026-11-03T12:34:56Z", model.validFrom)
        assertEquals("2027-01-01T00:00:00Z", model.validUntil)
        assertEquals("urn:fixture:android28:rate:model", model.provenance.sourceUri)
    }

    @Test fun `swapped fictional associations remain distinguishable`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/contracts/normalization/fictional-expected.json"))
            .bufferedReader().use { it.readText() }
        val computePair = "\"catalog_item_id\": \"cat.d18.compute\",\n        \"catalog_item_version\": \"fixture-r1\""
        val modelPair = "\"catalog_item_id\": \"cat.d18.model\",\n        \"catalog_item_version\": \"fixture-r2\""
        val swapped = source.replace(computePair, "SWAP_MARKER").replace(modelPair, computePair)
            .replace("SWAP_MARKER", modelPair)
        val root = (BoundedJsonReader().read(swapped.byteInputStream()) as JsonInputResult.Parsed).value
        val book = (FrozenPricebookDecoder().decode(root["pricebook"].toString().byteInputStream())
            as FrozenPricebookDecoding.Decoded).pricebook
        val rates = book.rates.associateBy { it.id }
        assertEquals("cat.d18.model", rates.getValue("rate.d18.compute").catalogItemId)
        assertEquals("fixture-r2", rates.getValue("rate.d18.compute").catalogItemVersion)
        assertEquals("cat.d18.compute", rates.getValue("rate.d18.model").catalogItemId)
        assertEquals("fixture-r1", rates.getValue("rate.d18.model").catalogItemVersion)
    }

}
