package ai.pickyour.core.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.NoSuchFileException

class FrozenDocumentSourcesTest {
    private val identity = AnalysisIdentity("draft", 1, "catalog", "graph", "rules", "prices")

    @Test
    fun catalogBuildAndReportAdaptersDelegateToTheStrictFrozenDecoders() {
        val catalog = FrozenDocumentSources.catalogSnapshot(fixture("catalog.json")).load(identity, AnalysisCancellation())
        val build = FrozenDocumentSources.buildSnapshot(fixture("build.json")).load(identity, AnalysisCancellation())
        val report = FrozenDocumentSources.evaluationReport(fixture("evaluation-report.json")).load(identity, AnalysisCancellation())
        assertEquals("1.0.0", catalog.schemaVersion)
        assertTrue(catalog.items.isNotEmpty())
        assertEquals("1.0.0", build.schemaVersion)
        assertEquals("1.0.0", report.schemaVersion)
    }

    @Test
    fun rejectedDocumentsCrossAsInvalidInputWithoutParserText() {
        val inputs = listOf(
            "{not json",
            """{"schema_version":"2.0.0"}""",
            """{"schema_version":"1.0.0"}""",
        )
        for (text in inputs) for (source in sources(text)) {
            val error = assertThrows(ClassifiedFailureException::class.java) { source.load(identity, AnalysisCancellation()) }
            assertEquals(AnalysisFailure.INVALID_INPUT, error.failure)
            assertEquals(null, error.message)
        }
    }

    @Test
    fun aDocumentOfTheWrongKindIsRejected() {
        val error = assertThrows(ClassifiedFailureException::class.java) {
            FrozenDocumentSources.buildSnapshot(fixture("catalog.json")).load(identity, AnalysisCancellation())
        }
        assertEquals(AnalysisFailure.INVALID_INPUT, error.failure)
    }

    @Test
    fun everyOutcomeClosesTheOpenedStream() {
        for (name in listOf("catalog.json", "evaluation-report.json")) {
            val tracked = TrackingOpener(resource(name))
            runCatching { FrozenDocumentSources.catalogSnapshot(tracked).load(identity, AnalysisCancellation()) }
            assertTrue(tracked.closed, name)
        }
    }

    @Test
    fun storageErrorsPropagateForTheBoundaryToClassify() {
        val missing = DocumentStreamOpener { _, _ -> throw NoSuchFileException("/data/private/catalog.json") }
        val error = assertThrows(NoSuchFileException::class.java) {
            FrozenDocumentSources.catalogSnapshot(missing).load(identity, AnalysisCancellation())
        }
        assertEquals(AnalysisFailure.NOT_FOUND, AnalysisFailureBoundary.classify(AdapterKind.STORAGE, error))
    }

    @Test
    fun aCancelledAttemptOpensNothingAndACancelDuringReadIsNotAResult() {
        val before = AnalysisCancellation().also { it.cancel() }
        var opened = false
        val opener = DocumentStreamOpener { _, _ -> opened = true; resource("catalog.json") }
        assertThrows(AnalysisCancelledException::class.java) {
            FrozenDocumentSources.catalogSnapshot(opener).load(identity, before)
        }
        assertFalse(opened)

        val during = AnalysisCancellation()
        val cancelling = DocumentStreamOpener { _, cancellation ->
            val bytes = resource("catalog.json").use { it.readBytes() }
            object : ByteArrayInputStream(bytes) {
                override fun close() {
                    during.cancel()
                    super.close()
                }
            }.also { assertFalse(cancellation.isCancelled) }
        }
        assertThrows(AnalysisCancelledException::class.java) {
            FrozenDocumentSources.catalogSnapshot(cancelling).load(identity, during)
        }
    }

    private fun sources(text: String) = listOf(
        FrozenDocumentSources.catalogSnapshot(bytes(text)),
        FrozenDocumentSources.buildSnapshot(bytes(text)),
        FrozenDocumentSources.evaluationReport(bytes(text)),
    )

    private fun bytes(text: String) = DocumentStreamOpener { _, _ -> ByteArrayInputStream(text.toByteArray()) }

    private fun fixture(name: String) = DocumentStreamOpener { _, _ -> resource(name) }

    private fun resource(name: String): InputStream =
        javaClass.getResourceAsStream("/contracts/v1/examples/$name") ?: throw IOException("missing fixture")

    private class TrackingOpener(private val input: InputStream) : DocumentStreamOpener {
        var closed = false
        override fun open(identity: AnalysisIdentity, cancellation: AnalysisCancellation): InputStream =
            object : InputStream() {
                override fun read(): Int = input.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len)
                override fun close() {
                    closed = true
                    input.close()
                }
            }
    }
}
