package ai.pickyour.core.evaluation

import ai.pickyour.core.cache.ArtifactHash
import ai.pickyour.core.drafts.*
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** A draft candidate verdict follows the failing outcome, not the severity of the failing rule. */
class DraftCompatibleOptionsVerdictSeverityTest {
    @TempDir lateinit var root: Path
    private val mapper = ObjectMapper()
    private var serial = 0
    private class Inputs(val build: ObjectNode, val catalog: ObjectNode, val rules: ObjectNode)
    private fun fixture(name: String) = mapper.readTree(javaClass.getResourceAsStream("/contracts/v1/examples/$name.json")) as ObjectNode
    private fun inputs(): Inputs {
        val b = fixture("build"); val c = fixture("catalog")
        val r = mapper.readTree(javaClass.getResourceAsStream("/contracts/v1/baseline/core-ruleset.json")) as ObjectNode
        val selectedRules = r["rules"].filter { it["id"].asText() in
            setOf("rule.required.foundation", "rule.model.provider.match", "rule.api.model.access") }
        r.putArray("rules").addAll(selectedRules)
        (b["locks"] as ObjectNode).put("ruleset_id", r["id"].asText()).put("ruleset_version", r["version"].asText())
        (item(c, "cat.deployment_mode.fixture")["spec"] as ObjectNode).put("mode", "api")
        (item(c, "cat.model.fixture")["spec"] as ObjectNode).putArray("access_modes").add("api")
        return Inputs(b, c, r)
    }
    private fun item(catalog: ObjectNode, id: String) = catalog["items"].single { it["id"].asText() == id } as ObjectNode
    private fun selection(i: Inputs, kind: String) = i.build["selections"].single { it["kind"].asText() == kind } as ObjectNode
    private fun bytes(value: ObjectNode) = value.toString().toByteArray()
    private fun hash(value: ByteArray) = ArtifactHash(MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun pin(value: ObjectNode, rules: Boolean = false): DraftProjectionArtifact {
        val b = bytes(value)
        return DraftProjectionArtifact(value["id"].asText(), value[if (rules) "version" else "revision"].asText(), hash(b), b)
    }
    private fun saved(content: DraftContent): Pair<LocalDraftStore, StoredDraft> {
        val directory = root.resolve("source-${serial++}").also(Files::createDirectories)
        val store = LocalDraftStore(directory)
        return store to (store.save(null, content, mapOf("retained.note" to "private fixture")) as DraftSave.Saved).draft
    }
    private fun content(i: Inputs): DraftContent {
        val kinds = setOf("workload", "deployment_mode", "model_provider", "model", "context_policy")
        val selections = i.build["selections"].filter { it["kind"].asText() in kinds }.map { LocalSelection.fromJson(it as ObjectNode) }
        val ids = selections.map { it.id }.toSet()
        val links = i.build["links"].filter { it["from_selection_id"].asText() in ids && it["to_selection_id"].asText() in ids }
            .map { LocalSelectionLink.fromJson(it as ObjectNode) }
        return DraftContent(components = DraftSelections(selections, links))
    }
    private fun conflictingModelVariant(i: Inputs, id: String): ObjectNode {
        val v = item(i.catalog, "cat.model.fixture").deepCopy().put("id", id)
        (v["spec"] as ObjectNode).put("provider_ref", "cat.provider.other")
        (v["spec"] as ObjectNode).putArray("access_modes").add("weights")
        (i.catalog["items"] as ArrayNode).add(v)
        return selection(i, "model").deepCopy().put("catalog_item_id", id)
    }
    private fun ready(i: Inputs, source: StoredDraft, slot: CompatibleOptionSlot, candidates: List<ObjectNode>): DraftCompatibleOptionsRequest {
        val result = DraftCompatibleOptionsRequest.prepare(source, pin(i.catalog), pin(i.rules, true), slot, candidates.map(::bytes))
        assertTrue(result is DraftCompatibleOptionsPreparation.Ready, result.toString())
        return (result as DraftCompatibleOptionsPreparation.Ready).request
    }
    private fun completed(request: DraftCompatibleOptionsRequest): DraftCompatibleOptionsOutcome.Completed {
        val result = DraftCompatibleOptionsEvaluator().evaluate(request)
        assertTrue(result is DraftCompatibleOptionsOutcome.Completed, (result as? DraftCompatibleOptionsOutcome.Unavailable)?.reason.toString())
        return result as DraftCompatibleOptionsOutcome.Completed
    }

    @Test fun draftProviderConflictStaysIncompatibleWhenItsFailingRulesAreWarningSeverity() {
        val i = inputs()
        for (id in listOf("rule.model.provider.match", "rule.api.model.access"))
            (i.rules["rules"].single { it["id"].asText() == id } as ObjectNode).put("severity", "warning")
        val (_, source) = saved(content(i))
        val conflict = conflictingModelVariant(i, "cat.model.conflict")
        val slot = CompatibleOptionSlot("model", "primary", "sel_model", true)
        val option = completed(ready(i, source, slot, listOf(conflict))).options.single()
        assertEquals(setOf("fail"), option.reasons.map { it.finding.outcome }.toSet())
        assertEquals(setOf("warning"), option.reasons.map { it.finding.severity }.toSet())
        // Exact attribution: one reason per flipped rule, in ruleset order. A dropped or extra reason fails here.
        assertEquals(listOf("rule.model.provider.match", "rule.api.model.access"), option.reasons.map { it.finding.ruleId })
        assertEquals(CompatibleOptionVerdict.INCOMPATIBLE, option.verdict)
    }
}
