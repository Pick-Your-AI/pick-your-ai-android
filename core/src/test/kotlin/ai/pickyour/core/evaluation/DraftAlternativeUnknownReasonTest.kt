package ai.pickyour.core.evaluation

import ai.pickyour.core.cache.ArtifactHash
import ai.pickyour.core.drafts.*
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** Actual immutable private stores and the frozen rule loop; no price or operational evidence. */
class DraftAlternativeUnknownReasonTest {
    @TempDir lateinit var root: Path
    private val mapper = ObjectMapper()
    private var serial = 0
    private class Inputs(val build: ObjectNode, val catalog: ObjectNode, val rules: ObjectNode)
    private fun fixture(name: String) = mapper.readTree(javaClass.getResourceAsStream("/contracts/v1/examples/$name.json")) as ObjectNode
    private fun inputs(allRules: Boolean = false): Inputs {
        val b = fixture("build"); val c = fixture("catalog")
        val r = mapper.readTree(javaClass.getResourceAsStream("/contracts/v1/baseline/core-ruleset.json")) as ObjectNode
        if (!allRules) {
            val selected = r["rules"].filter { it["id"].asText() in
                setOf("rule.required.foundation", "rule.model.provider.match", "rule.api.model.access") }
            r.putArray("rules").addAll(selected)
        }
        (item(c, "cat.deployment_mode.fixture")["spec"] as ObjectNode).put("mode", "api")
        (item(c, "cat.model.fixture")["spec"] as ObjectNode).putArray("access_modes").add("api")
        return Inputs(b, c, r)
    }
    private fun item(catalog: ObjectNode, id: String) = catalog["items"].single { it["id"].asText() == id } as ObjectNode
    private fun selection(i: Inputs, kind: String = "workload") = i.build["selections"].single { it["kind"].asText() == kind } as ObjectNode
    private fun bytes(value: ObjectNode) = value.toString().toByteArray()
    private fun hash(value: ByteArray) = ArtifactHash(MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun pin(value: ObjectNode, rules: Boolean = false): DraftProjectionArtifact {
        val b = bytes(value)
        return DraftProjectionArtifact(value["id"].asText(), value[if (rules) "version" else "revision"].asText(), hash(b), b)
    }
    private fun saved(content: DraftContent = DraftContent()): Pair<LocalDraftStore, StoredDraft> {
        val store = LocalDraftStore(root.resolve("source-${serial++}").also(Files::createDirectories))
        return store to (store.save(null, content, mapOf("retained.note" to "private source")) as DraftSave.Saved).draft
    }
    private fun content(i: Inputs, kinds: Set<String> = setOf("workload", "deployment_mode", "model_provider", "model", "context_policy")): DraftContent {
        val selections = i.build["selections"].filter { it["kind"].asText() in kinds }.map { LocalSelection.fromJson(it as ObjectNode) }
        val ids = selections.map { it.id }.toSet()
        val links = i.build["links"].filter { it["from_selection_id"].asText() in ids && it["to_selection_id"].asText() in ids }
            .map { LocalSelectionLink.fromJson(it as ObjectNode) }
        return DraftContent(components = DraftSelections(selections, links))
    }
    private val workloadSlot = CompatibleOptionSlot("workload", "primary", "sel_workload", false)
    private val modelSlot = CompatibleOptionSlot("model", "primary", "sel_model", true)
    private fun parent(i: Inputs, source: StoredDraft, slot: CompatibleOptionSlot = workloadSlot,
        candidates: List<ObjectNode> = listOf(selection(i))): DraftCompatibleOptionsRequest =
        (DraftCompatibleOptionsRequest.prepare(source, pin(i.catalog), pin(i.rules, true), slot, candidates.map(::bytes))
            as DraftCompatibleOptionsPreparation.Ready).request
    private fun options(request: DraftCompatibleOptionsRequest) =
        DraftCompatibleOptionsEvaluator().evaluate(request) as DraftCompatibleOptionsOutcome.Completed
    private fun capture(parent: DraftCompatibleOptionsRequest, result: DraftCompatibleOptionsOutcome.Completed,
        option: DraftCompatibleOption = result.options.single()): DraftAlternativeInspectionRequest =
        (DraftAlternativeInspectionRequest.prepare(parent, result, option) as DraftAlternativePreparation.Ready).request
    private fun observations(request: DraftAlternativeInspectionRequest): DraftAlternativeOutcome.Completed =
        DraftAlternativeInspector().inspect(request) as DraftAlternativeOutcome.Completed
    private fun workloadRule(i: Inputs, assertion: String = """{"op":"eq","left":{"ref":{"scope":"catalog","kind":"workload","role":"primary","pointer":"/spec/concurrency"}},"right":{"literal":2}}""") {
        val rule = i.rules["rules"][0].deepCopy<ObjectNode>().put("id", "rule.fixture.workload")
        rule.putArray("affected_kinds").add("workload")
        rule.put("message", "Cannot compare: candidate concurrency is missing")
        rule.put("remediation", "Provide candidate concurrency before comparing")
        rule.set<JsonNode>("applies_when", mapper.readTree("""{"op":"exists","value":{"ref":{"scope":"selection","kind":"workload","role":"primary","pointer":"/id"}}}"""))
        rule.set<JsonNode>("assert", mapper.readTree(assertion))
        (i.rules["rules"] as ArrayNode).add(rule)
    }
    private fun workloadVariant(i: Inputs, id: String, concurrency: Int?): ObjectNode {
        val v = item(i.catalog, "cat.workload.fixture").deepCopy().put("id", id)
        if (concurrency == null) (v["spec"] as ObjectNode).remove("concurrency") else (v["spec"] as ObjectNode).put("concurrency", concurrency)
        (i.catalog["items"] as ArrayNode).add(v)
        return selection(i).deepCopy().put("catalog_item_id", id)
    }
    private fun files() = Files.walk(root).use { paths -> paths.filter(Files::isRegularFile).toList().associate {
        root.relativize(it).toString() to hash(Files.readAllBytes(it)).hex
    } }
    private fun values(f: DraftRuleFinding): List<Any> = listOf(f.ruleId, f.outcome, f.severity, f.code, f.message, f.remediation, f.selectionIds)
    @Test fun unknownCandidateRetainsItsExactReasonAcrossAlternativeInspection() {
        val i = inputs(); workloadRule(i)
        val candidate = workloadVariant(i, "cat.workload.synthetic.missing", null)
        val (_, source) = saved(); val before = files()
        val p = parent(i, source, candidates = listOf(candidate)); val result = options(p)
        val option = result.options.single()
        assertEquals(CompatibleOptionVerdict.UNKNOWN, option.verdict)
        val original = option.reasons.single { it.finding.ruleId == "rule.fixture.workload" }
        assertEquals("skipped", original.baselineOutcome)
        assertEquals("unknown", original.finding.outcome)
        val request = capture(p, result, option)
        val row = observations(request).observations.single { it.ruleId == "rule.fixture.workload" }
        val reason = requireNotNull(row.candidateReason)
        assertEquals(original.baselineOutcome, reason.baselineOutcome)
        assertEquals("Cannot compare: candidate concurrency is missing", reason.finding.message)
        assertEquals("Provide candidate concurrency before comparing", reason.finding.remediation)
        assertEquals(values(original.finding), values(reason.finding))
        assertEquals(values(original.finding), values(row.candidate))
        assertEquals("skipped", row.slotEmpty.outcome)
        assertEquals(CompatibleOptionVerdict.UNKNOWN, request.verdict)
        assertEquals(before, files())
    }
}
