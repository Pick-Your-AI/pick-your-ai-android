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

    @Test fun `fork preparation and report resolution agree on exact source and local edits remain independent`() {
        val revision = BigInteger("9007199254740993")
        val build = fixture("build").apply { put("revision", revision) }
        val report = fixture("evaluation-report").apply { put("build_revision", revision) }
        val source = mapper.writeValueAsBytes(build)
        val evidence = mapper.writeValueAsBytes(report)
        val sourceHash = hash(source)
        val context = BuildForkContext(redactedPaths = setOf("objectives.region"), shareId = "share-fictional")
        val first = BuildFork().prepare(source, context) as BuildForkResult.Ready
        val second = BuildFork().prepare(source, context) as BuildForkResult.Ready
        assertNotEquals(first.newId, second.newId)
        for (fork in listOf(first, second)) {
            assertEquals("build.fixture.1", fork.lineage.sourceBuildId)
            assertEquals("share-fictional", fork.lineage.shareId)
            assertEquals(revision, fork.lineage.sourceRevision)
            assertEquals(sourceHash, fork.lineage.sourceContentSha256)
            assertEquals(BuildForkLock.entries.toSet(), fork.retainedLocks.keys)
            assertEquals("catalog.fixture.1", fork.retainedLocks[BuildForkLock.CATALOG_SNAPSHOT_ID])
            assertEquals(setOf("locks.catalog_snapshot_id", "locks.ruleset_id", "locks.dependency_graph_id", "locks.pricebook_id"),
                fork.notes.filter { it.kind == BuildForkNoteKind.UNAVAILABLE }.map { it.path }.toSet())
            assertNull(fork.content.workload.region)
            assertTrue(fork.notes.any { it.kind == BuildForkNoteKind.REDACTED && it.path == "objectives.region" })
        }
        val beforeEdit = ShareResolutionView().resolveWithReport(source.inputStream(), evidence.inputStream())
            as ShareEvaluationResolution.Bound
        assertEquals(revision, beforeEdit.evaluation.value.report.buildRevision)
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
        report.put("build_revision", revision.subtract(BigInteger.ONE))
        val mismatch = ShareResolutionView().resolveWithReport(source.inputStream(), mapper.writeValueAsBytes(report).inputStream())
        assertEquals(ShareRefusal.BUILD_MISMATCH, (mismatch as ShareEvaluationResolution.Rejected).reason)
    }
}
