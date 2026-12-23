package ai.pickyour.core.preview

import ai.pickyour.core.cache.CacheWritePoint
import ai.pickyour.core.cache.VerifiedArtifactCache
import ai.pickyour.core.drafts.DraftContent
import ai.pickyour.core.drafts.DraftStorageFailure
import ai.pickyour.core.drafts.LocalDraftStore
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * The two validation journeys named by Android #86, run against the canonical library with every
 * reopen in a fresh JVM. A separate JVM is the closest JVM-level stand-in for process recreation;
 * it is not an installed Android, device filesystem or power-loss observation. Storage-full is an
 * injected `FileSystemException` ("No space left on device") at the store's pre-activation write
 * points, not a real ENOSPC.
 */
class PreviewDraftLibraryJourneyTest {
    @TempDir lateinit var root: Path
    private fun library() = PreviewDraftLibrary(root)
    private fun created() = library().create() as PreviewLibraryCreate.Saved
    private fun load(id: PreviewDraftId) = (library().open(id).load() as PreviewDraftLoad.Available).record
    private fun save(id: PreviewDraftId, expected: PreviewStoredDraft, fields: PreviewDraftFields,
        context: PreviewDraftContext? = null) =
        (library().open(id).save(expected, fields, context) as PreviewDraftSave.Saved).record

    @Test fun `empty and partial builds keep identity revisions and content through rename duplicate reopen and delete across processes`() {
        val empty = created()
        val partialCreated = created()
        val partial = save(partialCreated.id, partialCreated.record, PreviewDraftFields("partial"),
            PreviewDraftContext(objective = "objective only"))
        val renamed = save(partialCreated.id, partial, PreviewDraftFields("renamed partial"))
        // Snapshot the source before duplicating and selecting it, so a rewrite by either is caught.
        val partialFiles = files(partialCreated.id)
        val emptyFiles = files(empty.id)
        val duplicate = library().duplicate(renamed) as PreviewLibraryCreate.Saved
        assertEquals(PreviewActiveWrite.Saved, PreviewActiveDraftStore(root).select(partialCreated.id))

        val reopened = inventory()
        assertEquals(partialCreated.id.value, reopened.active)
        assertEquals(setOf(empty.id.value, partialCreated.id.value, duplicate.id.value), reopened.entries.keys)
        assertEquals(3, setOf(empty.id, partialCreated.id, duplicate.id).size)
        with(reopened.entries.getValue(empty.id.value)) {
            assertEquals("available", state)
            assertEquals(empty.record.baselineIdentity, baseline)
            assertEquals("", title)
            assertEquals("-", objective)
            assertEquals("-", context)
            assertEquals("1", history)
            assertEquals("-", sourceId)
        }
        with(reopened.entries.getValue(partialCreated.id.value)) {
            assertEquals("available", state)
            assertEquals(renamed.baselineIdentity, baseline)
            assertEquals("2", baseline.substringBefore(':'))
            assertEquals("renamed partial", title)
            // Partial content stays partial: the rename keeps the objective and fabricates no context.
            assertEquals("objective only", objective)
            assertEquals("-", context)
            assertEquals("3", history)
        }
        with(reopened.entries.getValue(duplicate.id.value)) {
            assertEquals("available", state)
            assertEquals(duplicate.record.baselineIdentity, baseline)
            assertEquals("0", baseline.substringBefore(':'))
            assertEquals("renamed partial", title)
            assertEquals("objective only", objective)
            assertEquals("1", history)
            assertEquals(partialCreated.id.value, sourceId)
            assertEquals("2", sourceRevision)
            assertEquals(renamed.baselineIdentity.substringAfter(':'), sourceHash)
        }
        assertEquals(partialFiles, files(partialCreated.id), "duplicate and selection must not rewrite the source")

        assertEquals("Deleted", probe("delete", duplicate.id.value).single())
        val afterDelete = inventory()
        assertEquals(setOf(empty.id.value, partialCreated.id.value), afterDelete.entries.keys)
        assertEquals(partialCreated.id.value, afterDelete.active)
        assertEquals(reopened.entries.getValue(empty.id.value), afterDelete.entries.getValue(empty.id.value))
        assertEquals(reopened.entries.getValue(partialCreated.id.value), afterDelete.entries.getValue(partialCreated.id.value))
        assertEquals(emptyFiles, files(empty.id))
        assertEquals(partialFiles, files(partialCreated.id))
        assertFalse(Files.exists(root.resolve(duplicate.id.value)))
        assertThrows(IllegalArgumentException::class.java) { library().open(duplicate.id) }

        // The empty build is still an ordinary editable draft with no fabricated selections.
        val emptyRecord = load(empty.id)
        assertEquals(PreviewDraftFields(), emptyRecord.fields)
        assertEquals(PreviewDraftContext(), emptyRecord.contextInput)
        assertEquals(DraftContent().components, emptyRecord.components)
        assertEquals(DraftContent().workload, emptyRecord.workloadInput)
        assertEquals(1L, save(empty.id, emptyRecord, PreviewDraftFields("named later")).revision)
        assertEquals("named later", inventory().entries.getValue(empty.id.value).title)
    }

    @Test fun `corrupt record and storage full save among valid builds stay isolated and keep acknowledged data across processes`() {
        val alpha = created().let { save(it.id, it.record, PreviewDraftFields("alpha")) to it.id }
        val bravo = created().let { save(it.id, it.record, PreviewDraftFields("bravo")) to it.id }
        val charlie = created().let { save(it.id, it.record, PreviewDraftFields("charlie")) to it.id }
        val pointer = root.resolve(bravo.second.value).resolve("revisions/active")
        Files.writeString(pointer, "synthetic unreadable pointer")
        val bravoFiles = files(bravo.second)

        for (point in listOf(CacheWritePoint.STAGED, CacheWritePoint.ARTIFACT_PUBLISHED, CacheWritePoint.POINTER_STAGED)) {
            val full = PreviewDraftPersistence(LocalDraftStore(root.resolve(charlie.second.value), { directory ->
                VerifiedArtifactCache(directory, LocalDraftStore.MAX_BYTES, null) {
                    if (it == point) throw FileSystemException(directory.toString(), null, "No space left on device")
                }
            }, {}), null)
            val result = full.save(charlie.first, PreviewDraftFields("charlie never acknowledged"))
            // Fails before activation: a typed failure, not Uncertain (reopen) or Conflict (stale token).
            assertEquals(PreviewDraftSave.Failed(DraftStorageFailure.IO_FAILURE), result, "$point")
        }
        val alphaFiles = files(alpha.second)

        val reopened = inventory()
        assertEquals(setOf(alpha.second.value, bravo.second.value, charlie.second.value), reopened.entries.keys)
        with(reopened.entries.getValue(alpha.second.value)) {
            assertEquals("available", state)
            assertEquals(alpha.first.baselineIdentity, baseline)
            assertEquals("alpha", title)
        }
        assertEquals("failed:${DraftStorageFailure.CORRUPT}", reopened.entries.getValue(bravo.second.value).state)
        assertEquals("synthetic unreadable pointer", Files.readString(pointer), "listing must not repair or drop the corrupt row")
        assertEquals(bravoFiles, files(bravo.second), "listing must leave every byte of the corrupt row untouched")
        with(reopened.entries.getValue(charlie.second.value)) {
            assertEquals("available", state)
            assertEquals(charlie.first.baselineIdentity, baseline, "last acknowledged revision survives storage-full")
            assertEquals("charlie", title)
            assertEquals("2", history)
        }

        // A neighbor stays openable and editable while the corrupt row is still listed.
        val alphaNext = save(alpha.second, load(alpha.second), PreviewDraftFields("alpha edited"))
        assertEquals(2L, alphaNext.revision)
        // Once space returns, the same acknowledged token can save again.
        val charlieNext = save(charlie.second, charlie.first, PreviewDraftFields("charlie after space"))
        assertEquals(2L, charlieNext.revision)
        val charlieFiles = files(charlie.second)
        val alphaEditedFiles = files(alpha.second)
        assertNotEquals(alphaFiles, alphaEditedFiles)

        assertEquals("Deleted", probe("delete-unreadable", bravo.second.value).single())
        val afterCleanup = inventory()
        assertEquals(setOf(alpha.second.value, charlie.second.value), afterCleanup.entries.keys)
        assertEquals(alphaNext.baselineIdentity, afterCleanup.entries.getValue(alpha.second.value).baseline)
        assertEquals(charlieNext.baselineIdentity, afterCleanup.entries.getValue(charlie.second.value).baseline)
        assertEquals("charlie after space", afterCleanup.entries.getValue(charlie.second.value).title)
        assertEquals(alphaEditedFiles, files(alpha.second))
        assertEquals(charlieFiles, files(charlie.second))
    }

    private class Inventory(val active: String, val entries: Map<String, Row>)
    private data class Row(val state: String, val baseline: String, val title: String, val objective: String,
        val context: String, val history: String, val sourceId: String, val sourceRevision: String, val sourceHash: String)

    private fun inventory(): Inventory {
        val lines = probe("inventory")
        val active = lines.first().removePrefix("ACTIVE\t")
        val rows = lines.drop(1).associate { line ->
            val parts = line.split('\t')
            assertEquals(11, parts.size, line)
            assertEquals("ENTRY", parts[0])
            parts[1] to Row(parts[2], parts[3], parts[4], parts[5], parts[6], parts[7], parts[8], parts[9], parts[10])
        }
        return Inventory(active, rows)
    }

    /** Runs one library operation in a new JVM so no in-process cache, lock or object survives. */
    private fun probe(vararg args: String): List<String> {
        // The worker's own classpath, so the child also sees core resources (frozen schemas) and the
        // validator that decoding a draft with component selections needs.
        val classpath = System.getProperty("java.class.path")
        val output = Files.createTempFile("journey-probe-", ".stdout")
        val errors = Files.createTempFile("journey-probe-", ".stderr")
        // Both streams go to files, so a hung child cannot block a pipe read before the timeout.
        val process = ProcessBuilder(listOf(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", classpath, PreviewLibraryJourneyProbe::class.java.name, args[0], root.toString()) + args.drop(1))
            .redirectOutput(output.toFile()).redirectError(errors.toFile()).start()
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Journey probe timed out")
            val diagnostic = Files.newInputStream(errors).use { String(it.readNBytes(8192), Charsets.UTF_8) }
                .lines().filterNot { it.startsWith("Picked up ") }.joinToString("\n")
            assertEquals(0, process.exitValue(), diagnostic)
            return Files.readAllLines(output, Charsets.UTF_8).filter { it.isNotEmpty() }
        } finally {
            if (process.isAlive) process.destroyForcibly()
            Files.deleteIfExists(output)
            Files.deleteIfExists(errors)
        }
    }

    private fun files(id: PreviewDraftId): Map<String, String> {
        val directory = root.resolve(id.value)
        return Files.walk(directory).use { paths ->
            paths.filter(Files::isRegularFile).toList().associate { path ->
                directory.relativize(path).toString() to MessageDigest.getInstance("SHA-256")
                    .digest(Files.readAllBytes(path)).joinToString("") { "%02x".format(it.toInt() and 255) }
            }
        }
    }
}

/** Child-process entry point for [PreviewDraftLibraryJourneyTest]; prints tab-separated synthetic rows. */
internal object PreviewLibraryJourneyProbe {
    @JvmStatic fun main(args: Array<String>) {
        val root = Path.of(args[1])
        val library = PreviewDraftLibrary(root)
        when (args[0]) {
            "inventory" -> {
                val active = when (val read = PreviewActiveDraftStore(root).read()) {
                    is PreviewActiveRead.Selected -> read.id.value
                    PreviewActiveRead.None -> "-"
                    is PreviewActiveRead.Failed -> "failed:${read.reason}"
                }
                println("ACTIVE\t$active")
                val entries = (library.list() as PreviewLibraryRead.Available).entries
                for (entry in entries) {
                    val row = when (val state = entry.state) {
                        is PreviewDraftLoad.Available -> {
                            val record = state.record
                            val metadata = record.draft.metadata
                            listOf("available", record.baselineIdentity, record.fields.title,
                                record.contextInput.objective ?: "-", record.contextInput.context ?: "-",
                                record.history.size.toString(), metadata["preview.duplicateSourceId"] ?: "-",
                                metadata["preview.duplicateSourceRevision"] ?: "-", metadata["preview.duplicateSourceHash"] ?: "-")
                        }
                        PreviewDraftLoad.Missing -> listOf("missing") + List(8) { "-" }
                        is PreviewDraftLoad.Failed -> listOf("failed:${state.reason}") + List(8) { "-" }
                    }
                    println((listOf("ENTRY", entry.id.value) + row).joinToString("\t"))
                }
            }
            "delete" -> {
                val id = PreviewDraftId(args[2])
                val record = (library.open(id).load() as PreviewDraftLoad.Available).record
                println(library.delete(id, record))
            }
            "delete-unreadable" -> println(library.delete(PreviewDraftId(args[2]), null))
            else -> error("unknown probe command")
        }
    }
}
