package ai.pickyour.core.drafts

import ai.pickyour.core.cache.ArtifactHash
import ai.pickyour.core.cache.CacheInstall
import ai.pickyour.core.cache.CacheRead
import ai.pickyour.core.cache.CacheWritePoint
import ai.pickyour.core.cache.VerifiedArtifactCache
import ai.pickyour.core.drafts.OutboxFixtures.record
import ai.pickyour.core.drafts.OutboxFixtures.snapshot
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

class FileOutboxStoreTest {
    @TempDir lateinit var root: Path
    private val one = snapshot(record(id = "op-1"))
    private val two = snapshot(record(id = "op-1"), record(id = "op-2", local = 2, expected = 2))
    private val three = snapshot(record(id = "op-1"), record(id = "op-2", local = 2, expected = 2), record(id = "op-3", local = 3, expected = 3))

    private fun cache() = VerifiedArtifactCache(root.resolve("outbox"), OutboxLimits.MAX_SNAPSHOT_BYTES)
    private fun seed(bytes: ByteArray) {
        Files.createDirectories(root.resolve("outbox"))
        assertTrue(cache().install(ArtifactHash(sha256Hex(bytes)), bytes.inputStream()) is CacheInstall.Activated)
    }
    private fun activeBytes() = (cache().active() as CacheRead.Available).bytes
    private fun loaded(store: OutboxStore) = store.read() as OutboxRead.Loaded

    private fun crashAt(point: CacheWritePoint, expectNew: Boolean) {
        var armed = false
        val faulty = FileOutboxStore(root, FileOutboxStore.RETENTION) { directory, _ ->
            VerifiedArtifactCache(directory, OutboxLimits.MAX_SNAPSHOT_BYTES) {
                if (armed && it == point) throw IOException("injected $it")
            }
        }
        val v1 = (faulty.write(null, one) as OutboxWrite.Written).version
        armed = true
        val result = faulty.write(v1, two)
        armed = false
        val reopened = loaded(FileOutboxStore(root))
        if (expectNew) {
            assertTrue(result is OutboxWrite.Uncertain, "$point gave $result")
            assertEquals(two, reopened.snapshot)
            assertEquals((result as OutboxWrite.Uncertain).version, reopened.version)
        } else {
            assertEquals(OutboxWrite.Failed(OutboxStorageFailure.IO_FAILURE), result, "$point")
            assertEquals(one, reopened.snapshot)
            assertEquals(v1, reopened.version)
        }
        // Whichever side survived, the store is whole and a later write on it succeeds.
        val fresh = FileOutboxStore(root)
        val current = loaded(fresh)
        assertTrue(fresh.write(current.version, three) is OutboxWrite.Written)
        assertEquals(three, loaded(FileOutboxStore(root)).snapshot)
    }

    @Test fun `a failure while staging leaves the old snapshot whole`() = crashAt(CacheWritePoint.STAGED, false)
    @Test fun `a failure after the artifact is published leaves the old snapshot whole`() = crashAt(CacheWritePoint.ARTIFACT_PUBLISHED, false)
    @Test fun `a failure after the pointer is staged leaves the old snapshot whole`() = crashAt(CacheWritePoint.POINTER_STAGED, false)
    @Test fun `a failure after the pointer is activated is uncertain and the new snapshot is whole`() = crashAt(CacheWritePoint.POINTER_ACTIVATED, true)

    @Test fun `a damaged current file blocks reads and writes and is preserved`() {
        val garbage = "not json".toByteArray()
        seed(garbage)
        val store = FileOutboxStore(root)
        assertEquals(OutboxRead.Failed(OutboxStorageFailure.CORRUPT), store.read())
        assertEquals(OutboxWrite.Failed(OutboxStorageFailure.CORRUPT), store.write(null, one))
        assertArrayEquals(garbage, activeBytes())
    }

    @Test fun `a newer format blocks reads and writes and is preserved`() {
        val newer = String(OutboxEnvelope.encode(one), Charsets.UTF_8)
            .replace("\"outbox_format_version\":1", "\"outbox_format_version\":2").toByteArray(Charsets.UTF_8)
        seed(newer)
        val store = FileOutboxStore(root)
        assertEquals(OutboxRead.Failed(OutboxStorageFailure.UNSUPPORTED_VERSION), store.read())
        assertEquals(OutboxWrite.Failed(OutboxStorageFailure.UNSUPPORTED_VERSION), store.write(null, one))
        assertArrayEquals(newer, activeBytes())
    }

    @Test fun `a second writer on the same directory is told busy`() {
        Files.createDirectories(root.resolve("outbox"))
        FileChannel.open(root.resolve("outbox.lock"), CREATE, WRITE).use { held ->
            val lock = held.tryLock()
            assertNotNull(lock)
            val store = FileOutboxStore(root)
            assertEquals(OutboxRead.Failed(OutboxStorageFailure.BUSY), store.read())
            assertEquals(OutboxWrite.Failed(OutboxStorageFailure.BUSY), store.write(null, one))
            lock.release()
        }
        val store = FileOutboxStore(root)
        assertEquals(OutboxSnapshot.EMPTY, loaded(store).snapshot)
        assertTrue(store.write(null, one) is OutboxWrite.Written)
    }

    private fun script(store: OutboxStore): List<String> {
        val out = mutableListOf<String>()
        fun show(result: OutboxWrite) = when (result) {
            is OutboxWrite.Written -> "written"
            OutboxWrite.Conflict -> "conflict"
            is OutboxWrite.Failed -> "failed:${result.reason}"
            is OutboxWrite.Uncertain -> "uncertain"
        }
        val start = loaded(store)
        out += "read:${start.snapshot.records.size}:${start.version == null}"
        val first = store.write(null, one)
        out += show(first)
        val v1 = (first as OutboxWrite.Written).version
        out += show(store.write(v1, two))
        out += show(store.write(v1, two))
        val now = loaded(store)
        out += "read:${now.snapshot.records.size}"
        out += show(store.write(null, one))
        val contradictory = snapshot(record(id = "x", kind = OutboxOperationKind.CREATE, expected = 1))
        out += show(store.write(now.version, contradictory))
        return out
    }

    @Test fun `the in-memory fake and the file store give the same results`() {
        val expected = listOf("read:0:true", "written", "written", "conflict", "read:2", "conflict", "failed:CORRUPT")
        assertEquals(expected, script(InMemoryOutboxStore()), "fake")
        assertEquals(expected, script(FileOutboxStore(root)), "file")
    }

    @Test fun `a write based on a stale snapshot is refused`() {
        val a = FileOutboxStore(root)
        val b = FileOutboxStore(root)
        val seen = loaded(a)
        assertTrue(b.write(null, one) is OutboxWrite.Written)
        assertEquals(OutboxWrite.Conflict, a.write(seen.version, two))
        assertEquals(one, loaded(a).snapshot)
    }

    @Test fun `a disabled outbox that is never written leaves the directory empty`() {
        val store = FileOutboxStore(root)
        assertEquals(OutboxSnapshot.EMPTY, loaded(store).snapshot)
        assertNull(loaded(store).version)
        Files.list(root).use { assertEquals(0L, it.count()) }
    }
}
