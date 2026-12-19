package ai.pickyour.core.authority

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The authority package stays unwired until #36 and #51 settle: nothing in main sources outside it refers to it, and no main source enables a policy. */
class AuthorityUnwiredTest {
    // Gradle runs :core tests with the :core project directory as the working directory.
    private val mainRoot = File("src/main/kotlin")
    private val authorityDir = File(mainRoot, "ai/pickyour/core/authority")

    private fun mainSources(): List<File> {
        assertTrue(authorityDir.isDirectory, "authority sources not found under ${mainRoot.absolutePath}")
        return mainRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    @Test
    fun `no main source outside the authority package refers to it`() {
        val outside = mainSources().filterNot { it.canonicalPath.startsWith(authorityDir.canonicalPath + File.separator) }
        assertTrue(outside.isNotEmpty())
        val referrers = outside.filter { it.readText().contains("ai.pickyour.core.authority") }.map { it.path }
        assertEquals(emptyList<String>(), referrers)
    }

    @Test
    fun `no main source enables a policy`() {
        val callers = mainSources().filter { file ->
            file.readLines().any { line -> line.contains("enabledForTests(") && !line.trimStart().startsWith("internal fun enabledForTests(") }
        }.map { it.path }
        assertEquals(emptyList<String>(), callers)
    }
}
