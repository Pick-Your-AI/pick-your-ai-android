package ai.pickyour.core.preview

import ai.pickyour.core.drafts.DraftStorageFailure
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path

class PreviewDraftWriteFaultIsolationTest {
    @TempDir lateinit var root: Path
    private fun library() = PreviewDraftLibrary(root)
    private fun created() = library().create() as PreviewLibraryCreate.Saved
    private fun entries() = (library().list() as PreviewLibraryRead.Available).entries
    private fun record(id: PreviewDraftId): PreviewStoredDraft =
        (library().open(id).load() as PreviewDraftLoad.Available).record

    @Test fun `createAndDeleteWriteFaultsNeverDisturbOtherValidDrafts`() {
        val kept = created()
        val other = created()
        val keptBefore = record(kept.id)
        val otherBefore = record(other.id)

        val faulted = PreviewDraftLibrary(root, { if (it == LibraryCheckpoint.AFTER_SAVE) throw IOException("injected") })
            .create() as PreviewLibraryCreate.Unconfirmed
        assertTrue(entries().any { it.id == faulted.id })
        assertTrue(entries().single { it.id == faulted.id }.state is PreviewDraftLoad.Available)
        assertTrue(entries().any { it.id == kept.id })
        assertTrue(entries().any { it.id == other.id })
        assertEquals(keptBefore.baselineIdentity, record(kept.id).baselineIdentity)
        assertEquals(keptBefore.revision, record(kept.id).revision)
        assertEquals(otherBefore.baselineIdentity, record(other.id).baselineIdentity)
        assertEquals(otherBefore.revision, record(other.id).revision)

        for (point in LibraryDeleteCheckpoint.entries) {
            val survivor = created()
            val removed = created()
            val survivorBefore = record(survivor.id)
            val faulty = PreviewDraftLibrary(root, {}, { if (it == point) throw IOException("injected") })
            assertEquals(
                PreviewLibraryDelete.Unconfirmed(DraftStorageFailure.IO_FAILURE),
                faulty.delete(removed.id, removed.record),
            )
            val row = entries().find { it.id == removed.id }
            if (point != LibraryDeleteCheckpoint.TOMBSTONE_REMOVED) {
                assertNotNull(row)
                assertTrue(row!!.deletionPending)
                assertTrue(row.state is PreviewDraftLoad.Failed)
            } else assertNull(row)
            assertEquals(survivorBefore.baselineIdentity, record(survivor.id).baselineIdentity)
            assertEquals(survivorBefore.revision, record(survivor.id).revision)

            assertEquals(PreviewLibraryDelete.Deleted, library().delete(removed.id, null))
            assertEquals(survivorBefore.baselineIdentity, record(survivor.id).baselineIdentity)
            assertEquals(survivorBefore.revision, record(survivor.id).revision)
        }
    }
}
