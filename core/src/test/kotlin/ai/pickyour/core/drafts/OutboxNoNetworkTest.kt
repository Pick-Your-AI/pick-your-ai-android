package ai.pickyour.core.drafts

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The outbox layer is local only: its sources import nothing that can open a connection. */
class OutboxNoNetworkTest {
    private val forbidden = Regex("""^\s*import\s+(java\.net|javax\.net|okhttp3|android\.net)\b[^\n]*""", RegexOption.MULTILINE)
    private val directory = Path.of("src/main/kotlin/ai/pickyour/core/drafts")

    private fun hits(text: String) = forbidden.findAll(text).map { it.value.trim() }.toList()

    @Test fun `new outbox sources import nothing networked`() {
        // The scanner must see a violation before an empty result means anything.
        assertEquals(listOf("import java.net.URI"), hits("package p\n\nimport java.net.URI\nimport java.io.File\n"))
        assertEquals(emptyList<String>(), hits("package p\n\nimport java.io.File\n// import java.net.URI is only prose here\n"))
        assertTrue(Files.isDirectory(directory), "tests must run in the core module directory: ${directory.toAbsolutePath()}")
        val files = Files.list(directory).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".kt") }
                .filter { it.fileName.toString().let { name -> name.startsWith("Outbox") || name == "FileOutboxStore.kt" || name == "DurableOutbox.kt" } }
                .toList()
        }
        val names = files.map { it.fileName.toString() }.toSet()
        assertTrue(names.containsAll(setOf("OutboxTypes.kt", "OutboxEnvelope.kt", "OutboxStore.kt", "FileOutboxStore.kt")), "scanned: $names")
        files.forEach { assertEquals(emptyList<String>(), hits(Files.readString(it)), it.fileName.toString()) }
    }
}
