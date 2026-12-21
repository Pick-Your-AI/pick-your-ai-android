package ai.pickyour.core.cache

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.MessageDigest

/**
 * Reopen keeps history. Issue #55 catalog maintenance: after a newer bundle is
 * activated, an earlier pinned hash must stay readable, so a withdrawn or superseded catalog entry
 * can still be reopened from its recorded bytes. Through VerifiedArtifactCache.install / .active /
 * .pinned (VerifiedArtifactCache.kt:62, :103), ordinary installs never reclaim a pinned hash.
 * No production code is changed.
 */
class CatalogMaintenanceReopenPinnedFixtureTest {
    @TempDir lateinit var root: Path
    private val older = "recorded catalog bundle v09".toByteArray()
    private val newer = "recorded catalog bundle v10".toByteArray()
    private fun hash(bytes: ByteArray) = ArtifactHash(MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun store() = VerifiedArtifactCache(root, 128)
    private fun bytes(result: CacheRead) = assertInstanceOf(CacheRead.Available::class.java, result).bytes

    @Test
    fun `pinned hashes stay readable after newer bytes are activated`() {
        val cache = store()
        assertEquals(CacheInstall.Activated(hash(older)), cache.install(hash(older), older.inputStream()))
        assertEquals(CacheInstall.Activated(hash(newer)), cache.install(hash(newer), newer.inputStream()))
        // A new cache over the same directory is a real reopen: nothing is carried in memory.
        val reopened = store()
        // The newer bundle is now the active pointer.
        assertArrayEquals(newer, bytes(reopened.active()))
        // The older pinned hash is still readable: reopening keeps history (VerifiedArtifactCache.kt:103).
        assertArrayEquals(older, bytes(reopened.pinned(hash(older))))
    }
}