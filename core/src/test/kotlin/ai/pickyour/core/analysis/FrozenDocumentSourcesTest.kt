package ai.pickyour.core.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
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
        val failingMidRead = TrackingOpener(FailingAfter(resource("catalog.json"), 16, SocketTimeoutException()))
        assertThrows(IOException::class.java) {
            FrozenDocumentSources.catalogSnapshot(failingMidRead).load(identity, AnalysisCancellation())
        }
        assertTrue(failingMidRead.closed, "mid-read failure")

        val cancelledDuringRead = TrackingOpener(resource("catalog.json")) { it.cancel() }
        assertThrows(AnalysisCancelledException::class.java) {
            FrozenDocumentSources.catalogSnapshot(cancelledDuringRead).load(identity, AnalysisCancellation())
        }
        assertTrue(cancelledDuringRead.closed, "cancelled during read")
    }

    @Test
    fun creatingAnAdapterDoesNoSchemaWorkUntilTheFirstLoad() {
        val opened = mutableListOf<String>()
        val opener = DocumentStreamOpener { _, _ ->
            opened += "open"
            resource("catalog.json")
        }
        val adapter = FrozenDocumentSources.catalogSnapshot(opener)
        assertTrue(opened.isEmpty())
        assertEquals("1.0.0", adapter.load(identity, AnalysisCancellation()).schemaVersion)
        assertEquals("1.0.0", adapter.load(identity, AnalysisCancellation()).schemaVersion)
        assertEquals(2, opened.size)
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
    fun aStreamThatFailsMidReadIsUnavailableNotInvalidInput() {
        for (name in listOf("catalog.json", "build.json", "evaluation-report.json")) {
            val failing = DocumentStreamOpener { _, _ -> FailingAfter(resource(name), 16, SocketTimeoutException("edge.internal reset")) }
            val adapters = listOf(
                FrozenDocumentSources.catalogSnapshot(failing),
                FrozenDocumentSources.buildSnapshot(failing),
                FrozenDocumentSources.evaluationReport(failing),
            )
            for (adapter in adapters) {
                val error = assertThrows(IOException::class.java) { adapter.load(identity, AnalysisCancellation()) }
                assertEquals(null, error.message, "no stream text crosses")
                assertEquals(AnalysisFailure.STORAGE_UNAVAILABLE, AnalysisFailureBoundary.classify(AdapterKind.STORAGE, error))
                assertEquals(AnalysisFailure.SERVICE_UNAVAILABLE, AnalysisFailureBoundary.classify(AdapterKind.TRANSPORT, error))
            }
        }
    }

    @Test
    fun aCancelHookThatBreaksTheStreamIsCancellationNotAnOutage() {
        val cancellation = AnalysisCancellation()
        val opener = DocumentStreamOpener { _, c ->
            val stream = FailingAfter(resource("catalog.json"), 16, IOException("closed"))
            c.onCancel { stream.broken = true }
            stream.also { cancellation.cancel() }
        }
        assertThrows(AnalysisCancelledException::class.java) {
            FrozenDocumentSources.catalogSnapshot(opener).load(identity, cancellation)
        }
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

    private class FailingAfter(
        private val input: InputStream, private var remaining: Int, private val failure: IOException,
    ) : InputStream() {
        @Volatile
        var broken = false

        override fun read(): Int {
            if (broken || remaining-- <= 0) throw failure
            return input.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val next = read()
            if (next < 0) return -1
            b[off] = next.toByte()
            return 1
        }

        override fun close() = input.close()
    }

    private class TrackingOpener(
        private val input: InputStream,
        private val onOpen: (AnalysisCancellation) -> Unit = {},
    ) : DocumentStreamOpener {
        var closed = false
        override fun open(identity: AnalysisIdentity, cancellation: AnalysisCancellation): InputStream =
            object : InputStream() {
                init {
                    onOpen(cancellation)
                }

                override fun read(): Int = input.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len)
                override fun close() {
                    closed = true
                    input.close()
                }
            }
    }
}
