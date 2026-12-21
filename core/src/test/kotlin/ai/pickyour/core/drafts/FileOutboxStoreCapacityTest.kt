package ai.pickyour.core.drafts

import ai.pickyour.core.cache.ArtifactHash
import ai.pickyour.core.cache.CacheFailure
import ai.pickyour.core.cache.CacheInstall
import ai.pickyour.core.cache.CacheRetentionLimits
import ai.pickyour.core.cache.VerifiedArtifactCache
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The file store counts retained snapshots the way the cache does (a copy of its rule). These tests install real
 * artifacts through the cache and compare: the store reports no room exactly when the cache refuses the next
 * install, and room for one more exactly one step before.
 */
class FileOutboxStoreCapacityTest {
    @TempDir lateinit var root: Path

    private val dir get() = root.resolve("outbox")
    private fun blob(seed: Int, size: Int = 100) = ByteArray(size) { (seed * 31 + it).toByte() }
    private fun hash(bytes: ByteArray) = ArtifactHash(sha256Hex(bytes))
    private fun cache(limits: CacheRetentionLimits) = VerifiedArtifactCache(dir, OutboxLimits.MAX_SNAPSHOT_BYTES, limits)
    private fun install(cache: VerifiedArtifactCache, bytes: ByteArray) = cache.install(hash(bytes), bytes.inputStream())
    private fun free(store: FileOutboxStore) = store.capacity() as OutboxCapacity.Free
    private fun refused(result: CacheInstall) = result == CacheInstall.Failed(CacheFailure.RETENTION_LIMIT)

    @Test fun `capacity reaches no writes exactly when the cache refuses on the file count`() {
        val limits = CacheRetentionLimits(maxArtifacts = 3, maxRetainedBytes = 1L shl 20)
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("notes.txt"), "foreign")
        Files.writeString(dir.resolve("short.bin"), "foreign")
        val store = FileOutboxStore(root, limits)
        val cache = cache(limits)
        val seen = ArrayList<Long>()
        for (seed in 1..3) {
            seen += free(store).writes
            assertEquals(CacheInstall.Activated(hash(blob(seed))), install(cache, blob(seed)))
        }
        assertEquals(listOf(3L, 2L, 1L), seen)
        assertEquals(0L, free(store).writes)
        assertTrue(refused(install(cache, blob(4))))
    }

    @Test fun `capacity reaches no bytes exactly when the cache refuses on the byte budget`() {
        val limits = CacheRetentionLimits(maxArtifacts = 100, maxRetainedBytes = 350)
        Files.createDirectories(dir)
        val store = FileOutboxStore(root, limits)
        val cache = cache(limits)
        for (seed in 1..3) assertEquals(CacheInstall.Activated(hash(blob(seed))), install(cache, blob(seed)))
        assertEquals(50L, free(store).bytes)
        assertTrue(refused(install(cache, blob(4, 51))))
        assertEquals(50L, free(store).bytes)
        assertEquals(CacheInstall.Activated(hash(blob(5, 50))), install(cache, blob(5, 50)))
        assertEquals(0L, free(store).bytes)
        assertTrue(refused(install(cache, blob(6, 1))))
    }

    @Test fun `a store that was never written has its full budget`() {
        val limits = CacheRetentionLimits(maxArtifacts = 3, maxRetainedBytes = 1L shl 20)
        assertEquals(OutboxCapacity.Free(3L, 1L shl 20), FileOutboxStore(root, limits).capacity())
    }

    @Test fun `a retained artifact that is not a regular file makes the capacity unreadable`() {
        val limits = CacheRetentionLimits(maxArtifacts = 3, maxRetainedBytes = 1L shl 20)
        Files.createDirectories(dir.resolve(hash(blob(1)).hex + ".bin"))
        assertEquals(OutboxCapacity.Failed(OutboxStorageFailure.CORRUPT), FileOutboxStore(root, limits).capacity())
    }

    @Test fun `a full file store refuses new work, finishes every queued record and discards nothing`() {
        val limits = CacheRetentionLimits(maxArtifacts = 21, maxRetainedBytes = 64L * 1_048_576)
        val outbox = enabled(FileOutboxStore(root, limits))
        val stored = ArrayList<String>()
        var refusal: Enqueue? = null
        for (n in 1..40) {
            val result = outbox.enqueue(req(local = n.toLong(), expected = n.toLong()))
            if (result !is Enqueue.Queued) { refusal = result; break }
            stored += result.record.operationId
        }
        assertEquals(7, stored.size)
        assertEquals(Enqueue.Invalid(EnqueueRefusal.STORE_FULL), refusal)
        stored.forEachIndexed { index, key ->
            assertTrue(outbox.markAttempt(key) is Attempt.Marked, "attempt $index")
            val done = outbox.apply(OutboxResponse(key, ResponseOutcome.Acknowledged(index + 2L)))
            assertTrue(done is Reconciled.Synchronized, "acknowledgement $index")
        }
        assertEquals(0L, free(FileOutboxStore(root, limits)).writes)
        assertEquals(Enqueue.Invalid(EnqueueRefusal.STORE_FULL), outbox.enqueue(req(local = 8, expected = 8)))
        val reopened = (FileOutboxStore(root).read() as OutboxRead.Loaded).snapshot
        assertEquals(stored, reopened.records.map { it.operationId })
        assertTrue(reopened.records.all { it.state == OutboxState.SYNCHRONIZED })
        assertEquals(7, reopened.records.mapNotNull { it.receiptSeq }.toSet().size)
    }
}
