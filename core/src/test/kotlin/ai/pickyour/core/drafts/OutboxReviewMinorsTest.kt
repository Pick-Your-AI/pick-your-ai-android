package ai.pickyour.core.drafts

import ai.pickyour.core.cache.CacheRetentionLimits
import ai.pickyour.core.cache.VerifiedArtifactCache
import ai.pickyour.core.drafts.OutboxFixtures.record
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Small review points on the file store, the envelope and the outbox constructors. */
class OutboxReviewMinorsTest {
    @TempDir lateinit var root: Path

    @Test fun `the store reports the room of the cache it was given`() {
        val limits = CacheRetentionLimits(maxArtifacts = 2, maxRetainedBytes = 1L shl 20)
        val given = FileOutboxStore(root, limits) { directory, retention -> VerifiedArtifactCache(directory, OutboxLimits.MAX_SNAPSHOT_BYTES, retention) }
        assertEquals(FileOutboxStore(root, limits).capacity(), given.capacity())
    }

    @Test fun `a cache that cannot be built is a corrupt store, not an exception`() {
        Files.createDirectories(root.resolve("outbox"))
        val store = FileOutboxStore(root, FileOutboxStore.RETENTION) { _, _ -> throw IllegalArgumentException("not a cache") }
        assertEquals(OutboxRead.Failed(OutboxStorageFailure.CORRUPT), store.read())
        assertEquals(OutboxWrite.Failed(OutboxStorageFailure.CORRUPT), store.write(null, OutboxSnapshot(listOf(record()), 1)))
    }

    private fun withPayloadText(text: String): ByteArray {
        val encoded = OutboxEnvelope.encode(OutboxSnapshot(listOf(record(payload = "{}".toByteArray())), 1))
        val json = String(encoded, Charsets.UTF_8)
        assertTrue(json.contains("\"payload\":\"e30=\""), json)
        return json.replace("\"payload\":\"e30=\"", "\"payload\":\"$text\"").toByteArray(Charsets.UTF_8)
    }

    @Test fun `only canonical base64 decodes`() {
        assertEquals(1, OutboxEnvelope.decode(withPayloadText("e30=")).records.size)
        listOf("e30" to "missing padding", "e31=" to "nonzero trailing bits").forEach { (text, label) ->
            val failure = assertThrows(OutboxEnvelopeFailure::class.java, { OutboxEnvelope.decode(withPayloadText(text)) }, label)
            assertEquals(OutboxStorageFailure.CORRUPT, failure.reason, label)
        }
    }

    @Test fun `the default key generator gives distinct op-prefixed uuid keys`() {
        val outbox = DurableOutbox(InMemoryOutboxStore(), RemoteWrites.ENABLED)
        val first = queued(outbox.enqueue(req(local = 1, expected = 1))).operationId
        val second = queued(outbox.enqueue(req(local = 2, expected = 2))).operationId
        val shape = Regex("op-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        assertTrue(shape.matches(first), first)
        assertTrue(shape.matches(second), second)
        assertNotEquals(first, second)
    }
}
