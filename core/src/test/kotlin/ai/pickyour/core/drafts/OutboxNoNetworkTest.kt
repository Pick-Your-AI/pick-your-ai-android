package ai.pickyour.core.drafts

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The outbox layer is local only: its sources import nothing that can open a connection. */
class OutboxNoNetworkTest {
    private val forbidden = Regex("""\b(java\.net|javax\.net|okhttp3|android\.net)\.[A-Za-z_*]\w*""")
    private val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
    private val directory = Path.of("src/main/kotlin/ai/pickyour/core/drafts")

    /** Network names in code, imported or written out in full; comments are prose and are skipped. */
    private fun hits(text: String) = forbidden.findAll(comments.replace(text, "")).map { it.value }.toList()

    @Test fun `new outbox sources import nothing networked`() {
        // The scanner must see a violation before an empty result means anything.
        assertEquals(listOf("java.net.URI"), hits("package p\n\nimport java.net.URI\nimport java.io.File\n"))
        assertEquals(listOf("java.net.Socket"), hits("package p\n\nval s = java.net.Socket(\"h\", 1)\n"))
        assertEquals(listOf("okhttp3.OkHttpClient"), hits("val c = okhttp3.OkHttpClient()\n"))
        assertEquals(emptyList<String>(), hits("package p\n\nimport java.io.File\n// import java.net.URI is only prose here\n/* java.net.Socket too */\n"))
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
