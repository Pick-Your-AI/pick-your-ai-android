package ai.pickyour.core.preview

import ai.pickyour.core.drafts.*
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.math.BigInteger
import java.security.MessageDigest

/** Fictional, local-only composition of the fork preparation and read-only resolution seams. */
class ForkContinuityRegressionTest {
    private val mapper = ObjectMapper()
    private fun fixture(name: String): ObjectNode = requireNotNull(
        javaClass.getResourceAsStream("/contracts/v1/examples/$name.json")
    ).use { mapper.readTree(it) as ObjectNode }
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun `independent edits retain the exact source revision and historical report`() {
        val revision = BigInteger("9007199254740993")
        val build = fixture("build").apply { put("revision", revision) }
        val report = fixture("evaluation-report").apply { put("build_revision", revision) }
        val source = mapper.writeValueAsBytes(build)
        val evidence = mapper.writeValueAsBytes(report)
        val sourceHash = hash(source)
        val evidenceHash = hash(evidence)
        val context = BuildForkContext(redactedPaths = setOf("objectives.region"), shareId = "share-fictional")
        val first = BuildFork().prepare(source, context) as BuildForkResult.Ready
        val second = BuildFork().prepare(source, context) as BuildForkResult.Ready
        assertNotEquals(first.newId, second.newId)
        for (fork in listOf(first, second)) {
            assertEquals(revision, fork.lineage.sourceRevision)
            assertEquals(sourceHash, fork.lineage.sourceContentSha256)
            assertNull(fork.content.workload.region)
            assertTrue(fork.notes.any { it.kind == BuildForkNoteKind.REDACTED && it.path == "objectives.region" })
        }
        val firstHistory = DraftHistory(first.content)
        val secondHistory = DraftHistory(second.content)
        fun changed(content: DraftContent, value: String) = DraftContent(
            objective = value, context = content.context, primaryModel = content.primaryModel,
            optional = content.optional, workload = content.workload, components = content.components,
        )
        assertTrue(firstHistory.edit(firstHistory.head(), changed(first.content, "first edit")) is DraftEditResult.Applied)
        assertTrue(secondHistory.edit(secondHistory.head(), changed(second.content, "second edit")) is DraftEditResult.Applied)
        assertEquals("first edit", firstHistory.head().content.objective)
        assertEquals("second edit", secondHistory.head().content.objective)
        assertNull(first.content.objective)
        val resolved = ShareResolutionView().resolveWithReport(source.inputStream(), evidence.inputStream())
            as ShareEvaluationResolution.Bound
        assertEquals(revision, resolved.evaluation.value.buildRevision)
        assertEquals(revision, resolved.evaluation.value.report.buildRevision)
        assertEquals(sourceHash, hash(source))
        assertEquals(evidenceHash, hash(evidence))
        report.put("build_revision", revision.add(BigInteger.ONE))
        val mismatch = ShareResolutionView().resolveWithReport(source.inputStream(), mapper.writeValueAsBytes(report).inputStream())
        assertEquals(ShareRefusal.BUILD_MISMATCH, (mismatch as ShareEvaluationResolution.Rejected).reason)
    }
}
