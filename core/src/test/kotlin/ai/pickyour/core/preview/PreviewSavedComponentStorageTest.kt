package ai.pickyour.core.preview

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PreviewSavedComponentStorageTest {
    private fun fixture() = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/catalog.json")).use { it.readBytes() }
    private fun browser() = requireNotNull(PreviewCatalogBrowser.read(fixture()))
    private fun ref(item: PreviewCatalogItem) = PreviewSavedComponentReference(item.id, item.version)

    @Test fun `exact recorded pairs in the loaded snapshot are stored and keep record order`() {
        val catalog = browser()
        val chosen = listOf(catalog.items[3], catalog.items[0], catalog.items[3])
        val result = PreviewSavedComponentStorage.of(catalog, chosen.map(::ref))
        assertTrue(result.loaded)
        assertEquals(catalog.identity, result.snapshot)
        assertEquals(List(3) { PreviewLocalComponentStorage.STORED }, result.states)
        assertEquals(3, result.stored)
        assertEquals(0, result.notStored)
    }

    @Test fun `a different version or an unknown ID is not stored and is never matched by name or kind`() {
        val catalog = browser()
        val item = catalog.items.first()
        val result = PreviewSavedComponentStorage.of(catalog, listOf(
            PreviewSavedComponentReference(item.id, item.version + "-other"),
            PreviewSavedComponentReference(item.name, item.version),
            PreviewSavedComponentReference(item.kind, item.version),
            PreviewSavedComponentReference(item.id.uppercase(), item.version),
            ref(item),
        ))
        assertEquals(listOf(PreviewLocalComponentStorage.NOT_STORED, PreviewLocalComponentStorage.NOT_STORED,
            PreviewLocalComponentStorage.NOT_STORED, PreviewLocalComponentStorage.NOT_STORED,
            PreviewLocalComponentStorage.STORED), result.states)
        assertEquals(1, result.stored)
        assertEquals(4, result.notStored)
    }

    @Test fun `a partial snapshot reports the missing reference without dropping it`() {
        val catalog = browser()
        val removed = catalog.items.first { it.kind == "model" }
        val partial = PreviewCatalogBrowser(catalog.hash, catalog.items.filter { it != removed })
        val kept = catalog.items.first { it.kind != "model" }
        val result = PreviewSavedComponentStorage.of(partial, listOf(ref(removed), ref(kept)))
        assertTrue(result.loaded)
        assertNull(result.snapshot, "Manually constructed rows carry no recorded snapshot identity")
        assertEquals(listOf(PreviewLocalComponentStorage.NOT_STORED, PreviewLocalComponentStorage.STORED), result.states)
    }

    @Test fun `without a loaded snapshot every reference is unknown, never not stored`() {
        val item = browser().items.first()
        val result = PreviewSavedComponentStorage.of(null, listOf(ref(item), PreviewSavedComponentReference("x", "y")))
        assertFalse(result.loaded)
        assertNull(result.snapshot)
        assertEquals(List(2) { PreviewLocalComponentStorage.UNKNOWN }, result.states)
        assertEquals(0, result.stored)
        assertEquals(0, result.notStored)
    }

    @Test fun `an empty saved list stays empty and the result cannot be mutated through its input`() {
        val catalog = browser()
        assertTrue(PreviewSavedComponentStorage.of(catalog, emptyList()).states.isEmpty())
        val input = mutableListOf(ref(catalog.items.first()))
        val result = PreviewSavedComponentStorage.of(catalog, input)
        input.clear()
        assertEquals(1, result.states.size)
        assertThrows(UnsupportedOperationException::class.java) {
            @Suppress("UNCHECKED_CAST") (result.states as MutableList<PreviewLocalComponentStorage>).clear()
        }
    }
}
