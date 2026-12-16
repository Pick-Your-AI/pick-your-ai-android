package ai.pickyour.core.preview

import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.math.BigInteger

class ShareEvaluationBindingTest {
    private val binding = ShareEvaluationBinding()
    private val resolver = ShareBuildResolver()

    /** Records whether anything closed the stream, so stream ownership is asserted rather than assumed. */
    private class CloseRecordingStream(bytes: ByteArray) : InputStream() {
        private val delegate = bytes.inputStream()
        var closed = false
            private set

        override fun read(): Int = delegate.read()
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = delegate.read(bytes, offset, length)
        override fun close() {
            closed = true
            delegate.close()
        }
    }

    private fun resource(path: String): ByteArray = requireNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() }
    private fun report(): ByteArray = resource("/contracts/v1/examples/evaluation-report.json")
    private fun identities(): ResolvedBuildIdentities =
        (resolver.resolve(resource("/contracts/v1/examples/build.json").inputStream()) as ShareBuildResolution.Resolved).identities
    private fun parse(bytes: ByteArray): ObjectNode = (BoundedJsonReader().read(bytes.inputStream()) as JsonInputResult.Parsed).value

    private fun bindMutatedReport(edit: (ObjectNode) -> Unit): ShareEvaluationResolution {
        val node = parse(report())
        edit(node)
        return binding.bind(identities(), node.toString().toByteArray().inputStream())
    }

    private fun rejection(resolution: ShareEvaluationResolution): ShareRefusal = (resolution as ShareEvaluationResolution.Rejected).reason

    @Test fun `a historical report whose seven values match binds to the build`() {
        val evaluation = (binding.bind(identities(), report().inputStream()) as ShareEvaluationResolution.Bound).evaluation
        val historical = evaluation.value
        assertEquals("build.fixture.1", historical.buildId)
        assertEquals(BigInteger.ONE, historical.buildRevision)
        assertEquals("build.fixture.1", historical.report.buildId)
        assertEquals(BigInteger.ONE, historical.report.buildRevision)
        assertEquals("catalog.fixture.1", historical.report.catalogSnapshotId)
        assertEquals("rules.fixture.1", historical.report.rulesetId)
        assertEquals("1.0.0", historical.report.rulesetVersion)
        assertEquals("dependencies.core.1", historical.report.dependencyGraphId)
        assertEquals(BigInteger.ONE, historical.report.dependencyGraphRevision)
    }

    @Test fun `a differing build id is rejected as build mismatch`() {
        assertEquals(ShareRefusal.BUILD_MISMATCH, rejection(bindMutatedReport { it.put("build_id", "build.fixture.2") }))
    }

    @Test fun `a differing build revision is rejected as build mismatch`() {
        assertEquals(ShareRefusal.BUILD_MISMATCH, rejection(bindMutatedReport { it.put("build_revision", 2) }))
    }

    @Test fun `a differing catalog snapshot id is rejected as lock mismatch`() {
        assertEquals(ShareRefusal.LOCK_MISMATCH, rejection(bindMutatedReport { it.put("catalog_snapshot_id", "catalog.fixture.2") }))
    }

    @Test fun `a differing ruleset id is rejected as lock mismatch`() {
        assertEquals(ShareRefusal.LOCK_MISMATCH, rejection(bindMutatedReport { it.put("ruleset_id", "rules.fixture.2") }))
    }

    @Test fun `a differing ruleset version is rejected as lock mismatch`() {
        assertEquals(ShareRefusal.LOCK_MISMATCH, rejection(bindMutatedReport { it.put("ruleset_version", "2.0.0") }))
    }

    @Test fun `a differing dependency graph id is rejected as lock mismatch`() {
        assertEquals(ShareRefusal.LOCK_MISMATCH, rejection(bindMutatedReport { it.put("dependency_graph_id", "dependencies.core.2") }))
    }

    @Test fun `a differing dependency graph revision is rejected as lock mismatch`() {
        assertEquals(ShareRefusal.LOCK_MISMATCH, rejection(bindMutatedReport { it.put("dependency_graph_revision", 2) }))
    }

    @Test fun `a null report is reported missing and never synthesized from current data`() {
        assertEquals(ShareRefusal.REPORT_MISSING, rejection(binding.bind(identities(), null)))
    }

    @Test fun `a malformed report is rejected as invalid input`() {
        val truncated = report().toString(Charsets.UTF_8).trimEnd().dropLast(1).toByteArray()
        assertEquals(ShareRefusal.INVALID_INPUT, rejection(binding.bind(identities(), truncated.inputStream())))
    }

    @Test fun `an empty report stream is reported missing and never decoded as invalid input`() {
        assertEquals(ShareRefusal.REPORT_MISSING, rejection(binding.bind(identities(), ByteArray(0).inputStream())))
    }

    @Test fun `a first read that throws IOException is rejected as invalid input`() {
        val throwing = object : InputStream() {
            override fun read(): Int = throw java.io.IOException("first read fails")
        }
        assertEquals(ShareRefusal.INVALID_INPUT, rejection(binding.bind(identities(), throwing)))
    }

    @Test fun `non-empty bytes that are not a report are invalid input and never reported missing`() {
        assertEquals(ShareRefusal.INVALID_INPUT, rejection(binding.bind(identities(), "not a report".toByteArray().inputStream())))
    }

    @Test fun `binding never closes the report stream the caller owns`() {
        val stream = CloseRecordingStream(report())
        assertTrue(binding.bind(identities(), stream) is ShareEvaluationResolution.Bound)
        assertFalse(stream.closed)
    }

    @Test fun `a report with an unsupported schema version is rejected as unsupported`() {
        assertEquals(ShareRefusal.UNSUPPORTED_VERSION, rejection(bindMutatedReport { it.put("schema_version", "2.0.0") }))
    }

    @Test fun `a report missing a required member is rejected as a schema mismatch`() {
        assertEquals(ShareRefusal.SCHEMA_MISMATCH, rejection(bindMutatedReport { it.remove("build_id") }))
    }

    @Test fun `a requested reevaluation is a distinct type and never holds a historical report`() {
        val evaluation: ShareEvaluation = binding.requested(identities(), "2026-10-16T10:00:00Z")
        assertTrue(evaluation is ShareEvaluation.Requested)
        val requested = (evaluation as ShareEvaluation.Requested).value
        assertEquals("build.fixture.1", requested.buildId)
        assertEquals(BigInteger.ONE, requested.buildRevision)
        assertEquals("2026-10-16T10:00:00Z", requested.requestedAt)
        val bound: ShareEvaluation = (binding.bind(identities(), report().inputStream()) as ShareEvaluationResolution.Bound).evaluation
        assertTrue(bound is ShareEvaluation.Historical)
        assertFalse(bound is ShareEvaluation.Requested)
    }
}
