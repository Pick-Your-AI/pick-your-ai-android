package ai.pickyour.core.drafts

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.math.BigInteger

/**
 * Adversarial import cases for Android #31 (threat model B5/T05): a received frozen Build names an owner and an id,
 * and neither may act as authority on the receiving side. Uses the synthetic frozen Build example only; this is a
 * JVM check of the prepare-only fork layer, not a share service, an account or a device result.
 */
class BuildForkOwnerClaimTest {
    private val mapper = ObjectMapper()
    private val pins = setOf(
        HeldArtifact.catalogSnapshot("catalog.fixture.1"),
        HeldArtifact.ruleset("rules.fixture.1", "1.0.0"),
        HeldArtifact.dependencyGraph("dependencies.core.1", BigInteger.ONE),
        HeldArtifact.pricebook("prices.fixture.1"),
    )
    private val context = BuildForkContext(retainedArtifacts = pins)

    private fun example(): ObjectNode = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/build.json"))
        .use { mapper.readTree(it) as ObjectNode }

    private fun claiming(ownerRef: String, id: String = "build.fixture.1"): ByteArray =
        mapper.writeValueAsBytes(example().put("owner_ref", ownerRef).put("id", id))

    private fun ready(result: BuildForkResult): BuildForkResult.Ready =
        result as? BuildForkResult.Ready ?: fail("expected Ready but got $result")

    private fun fork(bytes: ByteArray, newId: String = "draft-minted-locally") =
        ready(BuildFork(newId = { newId }).prepare(bytes, context))

    @Test fun `the owner a received build names changes nothing the recipient gets`() {
        val original = fork(claiming("team.fixture"))
        val recipient = fork(claiming("recipient.fixture"))
        val nobody = fork(claiming("x"))
        for (claimed in listOf(recipient, nobody)) {
            assertEquals(original.newId, claimed.newId)
            assertEquals(original.content.objective, claimed.content.objective)
            assertEquals(original.content.context, claimed.content.context)
            assertEquals(original.content.primaryModel, claimed.content.primaryModel)
            assertEquals(original.content.optional, claimed.content.optional)
            assertEquals(original.content.workload, claimed.content.workload)
            assertEquals(original.content.components, claimed.content.components)
            assertEquals(original.retainedLocks, claimed.retainedLocks)
            assertEquals(original.notes, claimed.notes)
            assertEquals(original.suggestedTitle, claimed.suggestedTitle)
            assertEquals(original.lineage.sourceBuildId, claimed.lineage.sourceBuildId)
            assertEquals(original.lineage.sourceRevision, claimed.lineage.sourceRevision)
            // Only the hash of the exact received bytes differs, because the bytes differ.
            assertNotEquals(original.lineage.sourceContentSha256, claimed.lineage.sourceContentSha256)
        }
        assertEquals(1, recipient.notes.count { it.kind == BuildForkNoteKind.NOT_CARRIED && it.path == "owner_ref" })
    }

    @Test fun `a received build reusing an id the recipient already holds cannot take that identity`() {
        val held = "draft-held-by-recipient"
        val result = fork(claiming("recipient.fixture", id = held), newId = "draft-minted-locally")
        assertEquals("draft-minted-locally", result.newId)
        assertEquals(held, result.lineage.sourceBuildId)
        assertNotEquals(held, result.newId)
    }

    @Test fun `the claimed owner never travels into the prepared draft`() {
        val claimed = "recipient.claimed.owner"
        val result = fork(claiming(claimed))
        val carried = listOf(
            result.newId, result.suggestedTitle, result.lineage.sourceBuildId, result.lineage.shareId.orEmpty(),
            result.retainedLocks.values.joinToString(" "), result.notes.joinToString(" ") { it.path },
            result.content.objective.orEmpty(), result.content.context.orEmpty(), result.content.primaryModel.orEmpty(),
            // toString() is masked for privacy, so read the carried values themselves.
            result.content.workload.region.orEmpty(), result.content.workload.currency.orEmpty(),
            result.content.components.selections.joinToString(" ") { it.toJson().toString() },
            result.content.components.links.joinToString(" ") { it.toJson().toString() },
        ).joinToString(" ")
        assertFalse(carried.contains(claimed), "the claimed owner reference was carried into the fork")
    }
}
