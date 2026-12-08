package ai.pickyour.core.drafts

import ai.pickyour.core.cache.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.TimeUnit

/** Host-JVM abrupt termination only; no Android process-death or physical power-loss claim. */
class LocalSnapshotArchiveProcessCrashTest {
    @TempDir lateinit var temporary: Path

    @Test fun `bundle staging crash preserves index and retry discards uncommitted staging`() =
        crashAndRecover("bundles", CacheWritePoint.STAGED)
    @Test fun `bundle publication crash reserves the exact complete orphan identity`() =
        crashAndRecover("bundles", CacheWritePoint.ARTIFACT_PUBLISHED)
    @Test fun `bundle pointer staging crash leaves the previous index authoritative`() =
        crashAndRecover("bundles", CacheWritePoint.POINTER_STAGED)
    @Test fun `bundle pointer activation crash does not publish an archive index entry`() =
        crashAndRecover("bundles", CacheWritePoint.POINTER_ACTIVATED)
    @Test fun `index staging crash preserves the previous index and exact complete orphan`() =
        crashAndRecover("indices", CacheWritePoint.STAGED)
    @Test fun `index publication crash retains an inactive index without activating it`() =
        crashAndRecover("indices", CacheWritePoint.ARTIFACT_PUBLISHED)
    @Test fun `index pointer staging crash preserves the previous index and retry cleans staging`() =
        crashAndRecover("indices", CacheWritePoint.POINTER_STAGED)
    @Test fun `index pointer activation crash reopens the exact published entry idempotently`() =
        crashAndRecover("indices", CacheWritePoint.POINTER_ACTIVATED)

    private fun crashAndRecover(target: String, point: CacheWritePoint) {
        val sourcePath = Files.createDirectory(temporary.resolve("source"))
        val archivePath = Files.createDirectory(temporary.resolve("archive"))
        fun source() = LocalDraftStore(sourcePath)
        fun archive() = LocalSnapshotArchive(archivePath)
        fun state() = (archive().loadExisting() as SnapshotArchiveLoad.Available).state
        val saved = source().save(null, ProjectionFixtures.content(allKinds = true), mapOf("opaque" to "synthetic retained input")) as DraftSave.Saved
        fun review(id: String) = archiveCrashReview(source(), saved.draft, id)
        fun append(review: DraftProjectionPreparation.Review, version: SnapshotArchiveVersion) =
            source().archiveSnapshotCandidate(review, review.acknowledgeRetainedOnly(review.retainedOnlyPaths.toSet()), archive(), version)
        val initialized = (archive().load() as SnapshotArchiveLoad.Available).state
        val priorReview = review(ARCHIVE_CRASH_PRIOR_ID)
        val prior = append(priorReview, initialized.version) as DraftSnapshotArchival.Archived
        val incoming = review(ARCHIVE_CRASH_INCOMING_ID)
        val incomingBytes = SnapshotBundleCodec.encode(DraftSnapshotCandidate(incoming))
        val incomingEntry = SnapshotBundleCodec.decode(incomingBytes).entry
        val sourceBefore = fileHashes(sourcePath)
        val sealBefore = Files.readAllBytes(archivePath.resolve("namespace"))
        val indexPointerBefore = Files.readAllBytes(archivePath.resolve("indices/active"))
        val ready = temporary.resolve("ready")
        val stderr = temporary.resolve("child.stderr")
        val child = ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", childClasspath(), SnapshotArchiveCrashSubprocess::class.java.name,
            sourcePath.toString(), archivePath.toString(), ready.toString(), target, point.name)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(stderr.toFile()).start()
        val lockPaths = listOf(sourcePath.resolve("transaction.lock"), archivePath.resolve("transaction.lock"),
            archivePath.resolve("$target/lock"))
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!Files.exists(ready) && child.isAlive && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue(Files.exists(ready), "Child did not reach the requested archive checkpoint: " + Files.readString(stderr))
            assertEquals("$target:${point.name}", Files.readString(ready))
            assertTrue(child.isAlive, "The child must retain its transaction locks until the halt command")
            assertEquals(DraftLoad.Failed(DraftStorageFailure.BUSY), source().load())
            assertEquals(SnapshotArchiveLoad.Failed(SnapshotArchiveFailure.BUSY), archive().loadExisting())
            lockPaths.forEach { path -> assertOsLock(path, held = true) }
            child.outputStream.use { command -> command.write('H'.code); command.flush() }
            assertTrue(child.waitFor(10, TimeUnit.SECONDS), "Owned child did not halt at the requested checkpoint")
            assertEquals(ARCHIVE_CRASH_EXIT, child.exitValue(), "Accept only the requested Runtime.halt exit")
        } finally {
            // Never discover, signal or wait for unrelated processes.
            try { child.outputStream.close() } finally {
                if (child.isAlive) child.destroyForcibly()
                assertTrue(child.waitFor(10, TimeUnit.SECONDS), "Owned child did not terminate during cleanup")
            }
        }
        lockPaths.forEach { path -> assertOsLock(path, held = false) }

        val activated = target == "indices" && point == CacheWritePoint.POINTER_ACTIVATED
        val reopened = state()
        assertEquals(if (activated) 2 else 1, reopened.version.generation)
        assertEquals(if (activated) listOf(prior.entry.key, incomingEntry.key) else listOf(prior.entry.key), reopened.entries.map { it.key })
        if (!activated) {
            assertEquals(prior.version.hash, reopened.version.hash)
            assertArrayEquals(indexPointerBefore, Files.readAllBytes(archivePath.resolve("indices/active")))
            assertEquals(SnapshotArchiveRead.Missing, archive().read(incomingEntry.key))
        } else {
            assertNotEquals(prior.version.hash, reopened.version.hash)
            assertSnapshot(incoming.candidateBytes, incoming.sourceBytes, archive().read(incomingEntry.key))
            assertEquals(DraftSnapshotArchival.ArchiveConflict, append(incoming, prior.version))
        }
        assertSnapshot(priorReview.candidateBytes, priorReview.sourceBytes, archive().read(prior.entry.key))
        assertSnapshot(priorReview.candidateBytes, priorReview.sourceBytes, archive().readAt(prior.version, prior.entry.key))
        assertEquals(SnapshotArchiveRead.Missing, archive().readAt(prior.version, incomingEntry.key))
        assertArrayEquals(sealBefore, Files.readAllBytes(archivePath.resolve("namespace")))
        assertEquals(sourceBefore, fileHashes(sourcePath), "Archiving/recovery must never rewrite the live source")

        if (target == "indices" && point in setOf(CacheWritePoint.ARTIFACT_PUBLISHED, CacheWritePoint.POINTER_STAGED)) {
            // This exact inactive manifest must survive the halt before any append can regenerate it.
            val expectedIndex = ProjectionFixtures.mapper.createObjectNode().put("archive_index_version", 1).put("generation", 2)
            expectedIndex.putArray("entries").also { entries -> listOf(prior.entry, incomingEntry).forEach { entry ->
                entries.addObject().put("sha256", entry.bundleHash.hex).put("bytes", entry.bundleBytes)
                    .set<com.fasterxml.jackson.databind.node.ObjectNode>("identity", SnapshotBundleCodec.keyNode(entry.key))
            } }
            val expectedIndexBytes = SelectionJson.encode(expectedIndex)
            val expectedIndexHash = archiveHash(expectedIndexBytes)
            assertNotEquals(prior.version.hash, expectedIndexHash)
            val pinned = assertInstanceOf(CacheRead.Available::class.java,
                VerifiedArtifactCache(archivePath.resolve("indices"), LocalDraftStore.MAX_BYTES).pinned(expectedIndexHash))
            assertEquals(expectedIndexHash, pinned.hash)
            assertArrayEquals(expectedIndexBytes, pinned.bytes)
            // The existing historical reader validates this index's generation and both exact bundle
            // receipts, including their retained source bytes, without granting current-write authority.
            val inactive = SnapshotArchiveVersion(archivePath.toRealPath(), prior.version.namespace, 2, expectedIndexHash)
            assertSnapshot(priorReview.candidateBytes, priorReview.sourceBytes, archive().readAt(inactive, prior.entry.key))
            assertSnapshot(incoming.candidateBytes, incoming.sourceBytes, archive().readAt(inactive, incomingEntry.key))
            if (point == CacheWritePoint.POINTER_STAGED)
                assertArrayEquals(expectedIndexHash.hex.toByteArray(Charsets.US_ASCII),
                    Files.readAllBytes(archivePath.resolve("indices/stage-pointer")))
            assertEquals(prior.version.hash, state().version.hash)
            assertArrayEquals(indexPointerBefore, Files.readAllBytes(archivePath.resolve("indices/active")))
        }

        val retained = target != "bundles" || point != CacheWritePoint.STAGED
        if (retained) {
            val inspected = assertInstanceOf(SnapshotArchiveRead.Available::class.java, archive().inspectRetained(incomingEntry.bundleHash)).snapshot
            assertEquals(incomingEntry.key, inspected.entry.key)
            assertEquals(incomingEntry.bundleHash, inspected.entry.bundleHash)
            assertEquals(incomingBytes.size, inspected.entry.bundleBytes)
            assertArrayEquals(incoming.candidateBytes, inspected.bytes())
            assertArrayEquals(incoming.sourceBytes, inspected.sourceBytes())
            // Same mathematical identity with different valid bytes cannot take an orphan's key.
            val changedBytes = String(incoming.candidateBytes, Charsets.UTF_8)
                .replace("\"revision\":19,", "\"revision\":19.0,").toByteArray(Charsets.UTF_8)
            assertFalse(incoming.candidateBytes.contentEquals(changedBytes))
            val changed = DraftProjectionPreparation.Review(incoming.source, incoming.identity, incoming.sourceBytes,
                changedBytes, incoming.artifacts)
            assertEquals(DraftSnapshotArchival.IdentityConflict, append(changed, reopened.version))
        } else {
            assertEquals(SnapshotArchiveRead.Missing, archive().inspectRetained(incomingEntry.bundleHash))
        }
        // Read-only reopen/inspection and identity denial leave actual crash residue in place.
        val cachePath = archivePath.resolve(target)
        assertEquals(point == CacheWritePoint.STAGED, Files.exists(cachePath.resolve("stage-artifact")))
        assertEquals(point == CacheWritePoint.POINTER_STAGED, Files.exists(cachePath.resolve("stage-pointer")))
        if (target == "bundles" && point == CacheWritePoint.STAGED)
            assertArrayEquals(incomingBytes, Files.readAllBytes(cachePath.resolve("stage-artifact")))
        val recovered = assertInstanceOf(DraftSnapshotArchival.Archived::class.java, append(incoming, state().version))
        assertEquals(activated, recovered.alreadyPresent)
        assertEquals(incomingEntry.key, recovered.entry.key)
        assertEquals(incomingEntry.bundleHash, recovered.entry.bundleHash)
        assertEquals(2, state().entries.size)
        assertSnapshot(incoming.candidateBytes, incoming.sourceBytes, archive().read(incomingEntry.key))
        assertSnapshot(priorReview.candidateBytes, priorReview.sourceBytes, archive().readAt(prior.version, prior.entry.key))
        assertEquals(DraftSnapshotArchival.ArchiveConflict, append(incoming, prior.version))
        for (directory in listOf("bundles", "indices")) {
            assertFalse(Files.exists(archivePath.resolve("$directory/stage-artifact")))
            assertFalse(Files.exists(archivePath.resolve("$directory/stage-pointer")))
        }
        val recoveredFiles = fileHashes(archivePath)
        val duplicate = append(incoming, state().version) as DraftSnapshotArchival.Archived
        assertTrue(duplicate.alreadyPresent)
        assertEquals(recovered.version.hash, duplicate.version.hash)
        assertEquals(recoveredFiles, fileHashes(archivePath), "An acknowledged duplicate must allocate no new archive bytes")
        assertEquals(sourceBefore, fileHashes(sourcePath))
        assertArrayEquals(sealBefore, Files.readAllBytes(archivePath.resolve("namespace")))
    }

    private fun assertSnapshot(build: ByteArray, source: ByteArray, result: SnapshotArchiveRead) {
        val snapshot = assertInstanceOf(SnapshotArchiveRead.Available::class.java, result).snapshot
        assertArrayEquals(build, snapshot.bytes())
        assertArrayEquals(source, snapshot.sourceBytes())
    }

    private fun assertOsLock(path: Path, held: Boolean) = FileChannel.open(path, WRITE).use { channel ->
        val lock = channel.tryLock()
        try {
            if (held) assertNull(lock, "The live child must hold each transaction/cache OS lock")
            else assertNotNull(lock, "Abrupt exit must release each transaction/cache OS lock")
        } finally { lock?.release() }
    }

    private fun fileHashes(directory: Path): Map<String, ArtifactHash> = Files.walk(directory).use { paths ->
        paths.filter(Files::isRegularFile).sorted().toList().associate {
            directory.relativize(it).toString() to archiveHash(Files.readAllBytes(it))
        }
    }

    private fun childClasspath(): String {
        // Resolve only the dependencies already admitted in this test runtime. The archive
        // projection validates formats and bundled schemas in addition to parsing source JSON.
        val classes = listOf(SnapshotArchiveCrashSubprocess::class.java, LocalSnapshotArchive::class.java,
            kotlin.Unit::class.java, com.fasterxml.jackson.databind.ObjectMapper::class.java,
            com.fasterxml.jackson.core.JsonFactory::class.java, com.fasterxml.jackson.annotation.JsonCreator::class.java,
            com.fasterxml.jackson.dataformat.yaml.YAMLFactory::class.java, org.yaml.snakeyaml.Yaml::class.java,
            com.networknt.schema.JsonSchemaFactory::class.java, org.slf4j.LoggerFactory::class.java,
            com.ethlo.time.DateTime::class.java)
        val entries = classes.map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }.toMutableList()
        // Resource URLs locate the same processed fixture/schema directories that this test used.
        listOf("/contracts/v1/examples/build.json", "/contracts/v1/schemas/build.schema.json").forEach { name ->
            val resource = requireNotNull(javaClass.getResource(name))
            require(resource.protocol == "file")
            var root = Path.of(resource.toURI())
            repeat(name.removePrefix("/").split('/').size) { root = requireNotNull(root.parent) }
            entries += root.toString()
        }
        return entries.distinct().joinToString(File.pathSeparator)
    }
}

private const val ARCHIVE_CRASH_EXIT = 81
private const val ARCHIVE_CRASH_PRIOR_ID = "build.archive.crash.prior"
private const val ARCHIVE_CRASH_INCOMING_ID = "build.archive.crash.incoming"

private fun archiveCrashReview(store: LocalDraftStore, source: StoredDraft, id: String): DraftProjectionPreparation.Review =
    store.prepareSnapshotCandidate(source.version, ProjectionFixtures.inputs(ProjectionFixtures.identity(id))) as DraftProjectionPreparation.Review

/** Child executes the real source/archive transaction, then bypasses every finally/use block. */
internal object SnapshotArchiveCrashSubprocess {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 5)
        val sourcePath = Path.of(args[0]); val archivePath = Path.of(args[1]); val ready = Path.of(args[2])
        val target = args[3]; val requested = CacheWritePoint.valueOf(args[4])
        require(target in setOf("bundles", "indices"))
        require(requested in setOf(CacheWritePoint.STAGED, CacheWritePoint.ARTIFACT_PUBLISHED,
            CacheWritePoint.POINTER_STAGED, CacheWritePoint.POINTER_ACTIVATED))
        val store = LocalDraftStore(sourcePath)
        val source = (store.load() as DraftLoad.Available).draft
        val review = archiveCrashReview(store, source, ARCHIVE_CRASH_INCOMING_ID)
        var armed = false
        val archive = LocalSnapshotArchive(archivePath, SnapshotArchiveLimits(), { path, max, retention ->
            VerifiedArtifactCache(path, max, retention) { point ->
                if (armed && path.fileName.toString() == target && point == requested) {
                    val staged = ready.resolveSibling("ready-staged")
                    Files.writeString(staged, "$target:${point.name}", CREATE_NEW, WRITE)
                    Files.move(staged, ready, ATOMIC_MOVE)
                    check(System.`in`.read() == 'H'.code) { "Parent did not authorize the archive checkpoint halt" }
                    Runtime.getRuntime().halt(ARCHIVE_CRASH_EXIT)
                }
            }
        })
        val state = (archive.loadExisting() as SnapshotArchiveLoad.Available).state
        armed = true
        store.archiveSnapshotCandidate(review, review.acknowledgeRetainedOnly(review.retainedOnlyPaths.toSet()), archive, state.version)
        error("Archive append returned without the requested halt")
    }
}
