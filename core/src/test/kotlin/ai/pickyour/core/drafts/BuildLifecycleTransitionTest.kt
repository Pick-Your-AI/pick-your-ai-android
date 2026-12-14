package ai.pickyour.core.drafts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class BuildLifecycleTransitionTest {
    @TempDir lateinit var root: Path

    @Test fun `a local draft revision preserves the original content across reload`() {
        val store = LocalDraftStore(root)
        val created = (store.save(null, DraftContent(context = "fictional initial build")) as DraftSave.Saved).draft
        val revised = (store.save(created.version, DraftContent(context = "fictional revised build")) as DraftSave.Saved).draft

        val reloaded = (LocalDraftStore(root).load() as DraftLoad.Available).draft
        assertEquals(revised.version, reloaded.version)
        assertNotEquals(created.version.hash, revised.version.hash)
        assertEquals(listOf(created.version.number, revised.version.number), reloaded.history.map { it.number })
        assertEquals(listOf("fictional initial build", "fictional revised build"), reloaded.history.map { it.content.context })
        assertEquals("fictional initial build", created.content.context)
    }
}
