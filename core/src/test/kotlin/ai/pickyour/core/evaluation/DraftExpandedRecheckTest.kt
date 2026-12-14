package ai.pickyour.core.evaluation

import ai.pickyour.core.drafts.*
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Real private stores and explicit synthetic frozen inputs; no fabricated Build/report authority. */
class DraftExpandedRecheckTest {
    @TempDir lateinit var root: Path
    private val mapper = ObjectMapper()
    private var serial = 0
    private fun fixture(name: String) = mapper.readTree(javaClass.getResourceAsStream("/contracts/v1/examples/$name.json")) as ObjectNode
    private fun bytes(node: ObjectNode) = node.toString().toByteArray()
    private fun inputs(catalog: ObjectNode = fixture("catalog"), graph: ObjectNode = fixture("dependency-graph"), rules: ObjectNode = fixture("ruleset")) =
        requireNotNull(DraftCurrentInputs.read(bytes(catalog), bytes(graph), bytes(rules)))
    private fun rows(vararg kinds: String): List<LocalSelection> = fixture("build")["selections"].filter { it["kind"].asText() in kinds }
        .map { LocalSelection.fromJson(it as ObjectNode) }
    private fun content(rows: List<LocalSelection>, enabledTiers: Set<OptionalTier> = emptySet()) = DraftContent(
        optional = enabledTiers.associateWith { TierDraft(Activation.ENABLED) }, components = DraftSelections(rows))
    private fun saved(content: DraftContent): Pair<LocalDraftStore, StoredDraft> {
        val store = LocalDraftStore(Files.createDirectory(root.resolve("draft-${serial++}")))
        return store to (store.save(null, content, mapOf("note" to "private synthetic history")) as DraftSave.Saved).draft
    }
    private fun request(source: StoredDraft, inputs: DraftCurrentInputs, old: StoredDraft? = null, oldInputs: DraftCurrentInputs? = inputs) =
        DraftCurrentEvaluation(source, inputs, DraftCurrentEvaluation.plan(old, oldInputs, source, inputs))
    private fun completed(request: DraftCurrentEvaluation): DraftCurrentOutcome.Completed {
        val result = DraftCurrentEvaluator().evaluate(request)
        assertTrue(result is DraftCurrentOutcome.Completed, (result as? DraftCurrentOutcome.Unavailable)?.reason.toString())
        return result as DraftCurrentOutcome.Completed
    }
    private fun files() = Files.walk(root).use { paths -> paths.filter(Files::isRegularFile).toList().associate {
        root.relativize(it).toString() to Files.readAllBytes(it).toList()
    } }
    private fun graphOnly(vararg ids: String) = fixture("dependency-graph").also { graph ->
        val selected = graph["edges"].filter { it["id"].asText() in ids }
        graph.putArray("edges").addAll(selected)
    }

    @Test fun disablingAndRestoringRagRechecksItsSelectedAgentDependency() {
        val pins = inputs(graph = graphOnly("dep.agent_framework.rag_pipeline"))
        val (store, original) = saved(content(rows("rag_pipeline", "agent_framework"), setOf(OptionalTier.T3, OptionalTier.T4)))
        val disabled = (store.applySelection(DraftSelectionIntent(original.version,
            SelectionCommand.SetEnabled("sel_rag_pipeline", false))) as DraftSelectionSave.Saved).draft
        val restored = (store.applySelection(DraftSelectionIntent(disabled.version,
            SelectionCommand.SetEnabled("sel_rag_pipeline", true))) as DraftSelectionSave.Saved).draft

        for ((before, after) in listOf(original to disabled, disabled to restored)) {
            val captured = request(after, pins, before)
            assertEquals(DraftRecheckScope.DIRECT_DEPENDENCIES, captured.recheck.scope)
            assertEquals(listOf("rag_pipeline"), captured.recheck.changedKinds)
            assertEquals(listOf("agent_framework"), captured.recheck.affectedKinds)
            assertEquals(listOf("sel_agent_framework", "sel_rag_pipeline"), captured.recheck.selectionIds)
            assertEquals(listOf("dep.agent_framework.rag_pipeline"), captured.recheck.edgeIds)
            val disk = files()
            completed(captured)
            assertEquals(disk, files())
        }
        assertTrue(original.content.components.selections.single { it.id == "sel_rag_pipeline" }.enabled)
        assertFalse(disabled.content.components.selections.single { it.id == "sel_rag_pipeline" }.enabled)
        assertTrue(restored.content.components.selections.single { it.id == "sel_rag_pipeline" }.enabled)
    }
}
