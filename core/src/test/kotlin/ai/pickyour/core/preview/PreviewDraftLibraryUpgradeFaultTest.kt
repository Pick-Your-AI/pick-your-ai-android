package ai.pickyour.core.preview

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class PreviewDraftLibraryUpgradeFaultTest {
    @TempDir lateinit var root: Path

    @Test fun `legacy bootstrap scan failure during upgrade creates no guest and keeps predecessor records`() {
        val created = PreviewDraftLibrary(root).create() as PreviewLibraryCreate.Saved
        val saved = PreviewDraftLibrary(root).open(created.id)
            .save(created.record, PreviewDraftFields("predecessor title")) as PreviewDraftSave.Saved
        val before = contents()
        val faulty = PreviewDraftLibrary(root, {}, {}, { throw IOException("injected directory scan failure") })
        assertEquals("Draft unavailable: IO_FAILURE", assertThrows(IllegalArgumentException::class.java) { faulty.openLegacy() }.message)
        assertFalse(Files.exists(root.resolve("guest-draft")))
        assertEquals(before, contents())
        assertEquals(PreviewDraftLoad.Missing, PreviewDraftLibrary(root).openLegacy().load())
        val predecessor = (PreviewDraftLibrary(root).open(created.id).load() as PreviewDraftLoad.Available).record
        assertEquals(saved.record.baselineIdentity, predecessor.baselineIdentity)
        assertEquals(PreviewDraftFields("predecessor title"), predecessor.fields)
    }

    private fun contents(): Map<String, String> = Files.walk(root).use { paths ->
        paths.filter(Files::isRegularFile).toList().associate { path ->
            root.relativize(path).toString() to MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(path)).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
