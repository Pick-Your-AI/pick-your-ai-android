package ai.pickyour.core.crossclient

import ai.pickyour.core.drafts.DraftLoad
import ai.pickyour.core.drafts.DraftProjectionPreparation
import ai.pickyour.core.drafts.DraftSave
import ai.pickyour.core.drafts.DraftSnapshotArchival
import ai.pickyour.core.drafts.DraftSnapshotIdentity
import ai.pickyour.core.drafts.LocalDraftStore
import ai.pickyour.core.drafts.LocalSnapshotArchive
import ai.pickyour.core.drafts.ProjectionFixtures
import ai.pickyour.core.drafts.SnapshotArchiveKey
import ai.pickyour.core.drafts.SnapshotArchiveLoad
import ai.pickyour.core.drafts.SnapshotArchiveRead
import ai.pickyour.core.drafts.StoredDraft
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path

/**
 * Local idempotency and immutable-source behaviour that exists in :core today. Everything here is a
 * single-process, single-thread check on a temporary directory. A stale token is a local
 * compare-and-set conflict only; nothing here is a claim about concurrent writers or about a service.
 */
class IdempotencyAndImmutableShareTest {
    @TempDir lateinit var root: Path
    private val buildId = "build.local.archive"
    private val revision19 = BigInteger.valueOf(19)
    private val revision20 = BigInteger.valueOf(20)
    private val sourcePath get() = directory("source")
    private val archivePath get() = directory("archive")
    private fun directory(name: String) = root.resolve(name).also { Files.createDirectories(it) }
    private fun store() = LocalDraftStore(sourcePath)
    private fun archive() = LocalSnapshotArchive(archivePath)
    private fun current(archive: LocalSnapshotArchive = archive()) = (archive.load() as SnapshotArchiveLoad.Available).state
    private fun complete(): StoredDraft =
        (store().save(null, ProjectionFixtures.content(allKinds = true), mapOf("opaque" to "retain only")) as DraftSave.Saved).draft
    private fun review(source: StoredDraft, revision: BigInteger = revision19): DraftProjectionPreparation.Review {
        val base = ProjectionFixtures.identity(buildId)
        val identity = DraftSnapshotIdentity(base.id, revision, base.name, base.ownerRef, base.createdAt, base.updatedAt)
        return store().prepareSnapshotCandidate(source.version, ProjectionFixtures.inputs(identity)) as DraftProjectionPreparation.Review
    }
    private fun save(review: DraftProjectionPreparation.Review) = store().archiveSnapshotCandidate(
        review, review.acknowledgeRetainedOnly(review.retainedOnlyPaths.toSet()), archive(), current().version)
    private fun archived(result: DraftSnapshotArchival) = result as DraftSnapshotArchival.Archived
    private fun read(key: SnapshotArchiveKey) = (archive().read(key) as SnapshotArchiveRead.Available).snapshot

    /**
     * Saving equal content with the current token returns the stored revision (same number, same hash,
     * no new file). The same call with a stale token is a conflict, not a save, even though the
     * content is unchanged.
     */
    @Test fun repeatedSaveOfUnchangedContentReturnsTheSameRevision() {
        val store = store()
        val metadata = mapOf("opaque" to "retain only")
        val first = (store.save(null, ProjectionFixtures.content(allKinds = true), metadata) as DraftSave.Saved).draft
        assertEquals(0L, first.version.number, "the first save is revision number 0")
        val afterFirst = ScenarioFixtures.directoryHashes(sourcePath)

        val again = (store.save(first.version, ProjectionFixtures.content(allKinds = true), metadata) as DraftSave.Saved).draft
        assertEquals(first.version.number, again.version.number, "an unchanged save must report the same revision number")
        assertEquals(first.version.hash, again.version.hash, "an unchanged save must report the same revision hash")
        assertEquals(1, again.history.size, "an unchanged save must not append history")
        assertEquals(afterFirst, ScenarioFixtures.directoryHashes(sourcePath), "an unchanged save must add and change no stored file")

        val edited = (store.save(again.version, again.content, metadata + ("later" to "edit")) as DraftSave.Saved).draft
        assertEquals(1L, edited.version.number, "a real change is the next revision number")
        assertNotEquals(first.version.hash, edited.version.hash, "a real change has a new hash")
        val afterEdit = ScenarioFixtures.directoryHashes(sourcePath)
        assertNotEquals(afterFirst, afterEdit, "control: the file hash map must see a new revision")

        val repeatEdited = (store.save(edited.version, edited.content, edited.metadata) as DraftSave.Saved).draft
        assertEquals(1L, repeatEdited.version.number, "repeating the current content keeps revision number 1")
        assertEquals(edited.version.hash, repeatEdited.version.hash, "repeating the current content keeps the hash")
        assertEquals(afterEdit, ScenarioFixtures.directoryHashes(sourcePath), "the repeat adds no file")

        // Stale token, content equal to the current head: still a conflict, never an acknowledged save.
        assertEquals(DraftSave.Conflict, store.save(first.version, edited.content, edited.metadata),
            "a stale token must conflict even when the content is unchanged")
        assertEquals(afterEdit, ScenarioFixtures.directoryHashes(sourcePath), "a conflict adds and changes no stored file")
        val head = (store.load() as DraftLoad.Available).draft
        assertEquals(1L, head.version.number, "the head is still revision number 1")
        assertEquals(edited.version.hash, head.version.hash, "the head hash is unchanged after the conflict")
    }

    /** The second archive of the same candidate reports it was already present and changes nothing. */
    @Test fun repeatedArchiveOfTheSameCandidateReportsAlreadyPresent() {
        val review = review(complete())
        val first = archived(save(review))
        assertFalse(first.alreadyPresent, "the first archive of a candidate is new")
        assertEquals(1, first.version.generation, "the first archive moves the index to generation 1")
        val before = ScenarioFixtures.directoryHashes(archivePath)

        val retry = archived(save(review))
        assertTrue(retry.alreadyPresent, "the second archive of the same candidate must report alreadyPresent")
        assertEquals(first.version.hash, retry.version.hash, "the index version hash must not move on a repeat")
        assertEquals(first.version.generation, retry.version.generation, "the index generation must not move on a repeat")
        assertEquals(first.entry.key, retry.entry.key, "the repeat returns the same build key")
        assertEquals(first.entry.bundleHash, retry.entry.bundleHash, "the repeat returns the same bundle")
        assertEquals(before, ScenarioFixtures.directoryHashes(archivePath), "the repeat must add and change no archive file")
        assertEquals(1, current().entries.size, "the archive still holds exactly one entry")
    }

    /**
     * PROVISIONAL (question Q2 on issue #70): the archive entry is what this scaffold treats as the immutable share source.
     * There is no recipient or edit permission in :core; this pins only that an archived source cannot
     * be replaced under its identity.
     */
    @Test fun sameIdentityWithDifferentBytesIsRefusedAndTheOriginalStaysReadable() {
        val original = complete()
        val originalReview = review(original)
        val firstResult = archived(save(originalReview))
        val key = firstResult.entry.key
        assertEquals(SnapshotArchiveKey(buildId, revision19), key, "the key is the build id and revision 19")
        val before = ScenarioFixtures.directoryHashes(archivePath)

        val changed = (store().save(original.version, original.content, mapOf("different" to "retained only")) as DraftSave.Saved).draft
        val conflicting = review(changed)
        assertArrayEquals(originalReview.candidateBytes, conflicting.candidateBytes, "control: the build bytes are the same")
        assertFalse(originalReview.sourceBytes.contentEquals(conflicting.sourceBytes), "control: the retained-only source bytes differ")
        assertEquals(DraftSnapshotArchival.IdentityConflict, save(conflicting),
            "the same build id and revision with different source bytes must be an identity conflict")
        assertEquals(before, ScenarioFixtures.directoryHashes(archivePath), "the refused archive adds and changes no file")

        val after = read(key)
        assertArrayEquals(originalReview.sourceBytes, after.sourceBytes(), "the original source bytes stay readable byte for byte")
        assertArrayEquals(originalReview.candidateBytes, after.bytes(), "the original build bytes stay readable byte for byte")
        assertEquals(firstResult.entry.bundleHash, after.entry.bundleHash, "the key still points at the original bundle")
        assertEquals(1, current().entries.size, "the refusal added no entry")

        val next = archived(save(review(changed, revision20)))
        assertFalse(next.alreadyPresent, "revision 20 is a new entry, not a repeat")
        assertEquals(2, next.version.generation, "revision 20 moves the index to generation 2")
        assertEquals(SnapshotArchiveKey(buildId, revision20), next.entry.key, "revision 20 has its own key")
        assertNotEquals(key, next.entry.key, "revision 19 and revision 20 are distinct entries")
        assertArrayEquals(conflicting.sourceBytes, read(next.entry.key).sourceBytes(), "revision 20 keeps its own source bytes")
        assertArrayEquals(originalReview.sourceBytes, read(key).sourceBytes(), "revision 19 is still the original after revision 20")
        assertEquals(2, current().entries.size, "the archive holds both entries")
    }
}
