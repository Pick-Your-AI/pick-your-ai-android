package ai.pickyour.core.drafts

import ai.pickyour.core.cache.ArtifactHash
import ai.pickyour.core.cache.CacheRead
import ai.pickyour.core.cache.CacheRetentionLimits
import ai.pickyour.core.cache.VerifiedArtifactCache
import ai.pickyour.core.drafts.OutboxFixtures.record
import ai.pickyour.core.drafts.OutboxFixtures.snapshot
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** A full store refuses the write and discards nothing: a queued mutation is never silently dropped. */
class FileOutboxStoreRetentionTest {
    @TempDir lateinit var root: Path

    private fun cache() = VerifiedArtifactCache(root.resolve("outbox"), OutboxLimits.MAX_SNAPSHOT_BYTES)

    @Test fun `a write past the retention limit is refused and every earlier snapshot is intact`() {
        val one = snapshot(record(id = "op-1"))
        val two = snapshot(record(id = "op-1"), record(id = "op-2", local = 2, expected = 2))
        val three = snapshot(record(id = "op-1"), record(id = "op-2", local = 2, expected = 2), record(id = "op-3", local = 3, expected = 3))
        val store = FileOutboxStore(root, CacheRetentionLimits(maxArtifacts = 2, maxRetainedBytes = 1L shl 20)) { directory, retention ->
            VerifiedArtifactCache(directory, OutboxLimits.MAX_SNAPSHOT_BYTES, retention)
        }
        val v1 = (store.write(null, one) as OutboxWrite.Written).version
        val v2 = (store.write(v1, two) as OutboxWrite.Written).version
        val activeBefore = (cache().active() as CacheRead.Available).bytes
        assertEquals(OutboxWrite.Failed(OutboxStorageFailure.LIMIT_EXCEEDED), store.write(v2, three))
        val reopened = FileOutboxStore(root).read() as OutboxRead.Loaded
        assertEquals(two, reopened.snapshot)
        assertEquals(v2, reopened.version)
        assertArrayEquals(activeBefore, (cache().active() as CacheRead.Available).bytes)
        val firstBytes = OutboxEnvelope.encode(one)
        val retained = cache().pinned(ArtifactHash(sha256Hex(firstBytes))) as CacheRead.Available
        assertArrayEquals(firstBytes, retained.bytes)
    }
}
