package ai.pickyour.core.evaluation

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A candidate verdict follows the failing outcome, not the severity of the failing rule. */
class CompatibleOptionsVerdictSeverityTest {
    private val mapper = ObjectMapper()
    private fun fixture(name: String) = mapper.readTree(javaClass.getResourceAsStream("/contracts/v1/examples/$name.json")) as ObjectNode
    private val primary = CompatibleOptionSlot("model", "primary", "sel_model", true)
    private class Inputs(val build: ObjectNode, val catalog: ObjectNode, val rules: ObjectNode)
    private fun inputs(): Inputs {
        val b = fixture("build"); val c = fixture("catalog")
        val r = mapper.readTree(javaClass.getResourceAsStream("/contracts/v1/baseline/core-ruleset.json")) as ObjectNode
        val rules = r["rules"].filter { it["id"].asText() in setOf("rule.required.foundation", "rule.model.provider.match", "rule.api.model.access") }
        r.putArray("rules").addAll(rules)
        (b["locks"] as ObjectNode).put("ruleset_id", r["id"].asText()).put("ruleset_version", r["version"].asText())
        val selections = b["selections"].filter { it["kind"].asText() in setOf("workload", "deployment_mode", "model_provider", "model", "context_policy") }
        b.putArray("selections").addAll(selections)
        val ids = selections.map { it["id"].asText() }.toSet()
        val links = b["links"].filter { it["from_selection_id"].asText() in ids && it["to_selection_id"].asText() in ids }
        b.putArray("links").addAll(links)
        (item(c, "cat.deployment_mode.fixture")["spec"] as ObjectNode).put("mode", "api")
        (item(c, "cat.model.fixture")["spec"] as ObjectNode).putArray("access_modes").add("api")
        return Inputs(b, c, r)
    }
    private fun item(catalog: ObjectNode, id: String) = catalog["items"].single { it["id"].asText() == id } as ObjectNode
    private fun model(b: ObjectNode) = b["selections"].single { it["id"].asText() == "sel_model" } as ObjectNode
    private fun conflictingVariant(i: Inputs, id: String): ObjectNode {
        val v = item(i.catalog, "cat.model.fixture").deepCopy().put("id", id)
        (v["spec"] as ObjectNode).put("provider_ref", "cat.provider.other")
        (v["spec"] as ObjectNode).putArray("access_modes").add("weights")
        (i.catalog["items"] as com.fasterxml.jackson.databind.node.ArrayNode).add(v)
        return model(i.build).deepCopy().put("catalog_item_id", id)
    }
    private fun prepare(i: Inputs, slot: CompatibleOptionSlot = primary, candidates: List<ByteArray> = listOf(model(i.build).toString().toByteArray())) =
        CompatibleOptionsRequest.prepare(i.build.toString().toByteArray(), i.catalog.toString().toByteArray(), i.rules.toString().toByteArray(), slot, candidates)
    private fun ready(i: Inputs, slot: CompatibleOptionSlot = primary, candidates: List<ObjectNode> = listOf(model(i.build))): CompatibleOptionsRequest {
        val result = prepare(i, slot, candidates.map { it.toString().toByteArray() })
        assertTrue(result is CompatibleOptionsPreparation.Ready, result.toString())
        return (result as CompatibleOptionsPreparation.Ready).request
    }
    private fun completed(request: CompatibleOptionsRequest): CompatibleOptionsOutcome.Completed {
        val result = CompatibleOptionsEvaluator().evaluate(request)
        assertTrue(result is CompatibleOptionsOutcome.Completed, (result as? CompatibleOptionsOutcome.Unavailable)?.reason.toString())
        return result as CompatibleOptionsOutcome.Completed
    }

    @Test fun providerConflictStaysIncompatibleWhenItsFailingRulesAreWarningSeverity() {
        val i = inputs()
        for (id in listOf("rule.model.provider.match", "rule.api.model.access"))
            (i.rules["rules"].single { it["id"].asText() == id } as ObjectNode).put("severity", "warning")
        val conflict = conflictingVariant(i, "cat.model.conflict")
        val option = completed(ready(i, candidates = listOf(conflict))).options.single()
        assertEquals(setOf("fail"), option.reasons.map { it.finding.outcome }.toSet())
        assertEquals(setOf("warning"), option.reasons.map { it.finding.severity }.toSet())
        // Exact attribution: one reason per flipped rule, in ruleset order. A dropped or extra reason fails here.
        assertEquals(listOf("rule.model.provider.match", "rule.api.model.access"), option.reasons.map { it.finding.ruleId })
        assertEquals(CompatibleOptionVerdict.INCOMPATIBLE, option.verdict)
    }
}
