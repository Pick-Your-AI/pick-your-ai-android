package ai.pickyour.core.evaluation

import ai.pickyour.core.drafts.*
import ai.pickyour.core.invalidation.DeploymentMode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Partial #112: registry-derived T1/T2 guidance only, never compatibility or selection mutation. */
class DeploymentModeRequirementsTest {
    @TempDir lateinit var root: Path
    private val mapper = ObjectMapper()
    private val t1 = listOf("model_provider", "model", "context_policy")
    private val nonApi = listOf("hosting_platform")
    private val selfHosted = listOf("accelerator", "compute_profile", "inference_engine")
    private val infrastructure = nonApi + selfHosted
    private val allKinds = t1 + listOf("hosting_platform", "accelerator", "compute_profile", "inference_engine", "storage")

    private fun fixture(name: String) = mapper.readTree(javaClass.getResourceAsStream("/contracts/v1/examples/$name.json")) as ObjectNode
    private fun row(kind: String, id: String = "sel_$kind", role: String = "primary", enabled: Boolean = true): LocalSelection =
        LocalSelection.fromJson((fixture("build")["selections"].single { it["kind"].asText() == kind } as ObjectNode)
            .deepCopy().put("id", id).put("role", role).put("enabled", enabled))
    private fun components(vararg rows: LocalSelection) = DraftSelections(rows.toList())
    private fun guidance(mode: DeploymentMode?, vararg rows: LocalSelection) = DeploymentModeRequirementGuidance.of(components(*rows), mode)
    private fun requirement(result: DeploymentModeRequirements, kind: String) = requireNotNull(result.kind(kind)).requirement
    private fun status(result: DeploymentModeRequirements, kind: String) = requireNotNull(result.kind(kind)).status

    /** Frozen catalog plus one extra deployment_mode item per requested mode; the fixture item is self_hosted. */
    private fun catalogWithModes(): ObjectNode = fixture("catalog").also { document ->
        val prototype = document["items"].single { it["kind"].asText() == "deployment_mode" } as ObjectNode
        for (mode in listOf("api", "managed", "hybrid")) (document["items"] as ArrayNode).add(prototype.deepCopy()
            .put("id", "cat.deployment_mode.test_$mode").put("version", "test-$mode")
            .also { (it["spec"] as ObjectNode).put("mode", mode) })
    }
    private fun bytes(node: ObjectNode) = mapper.writeValueAsBytes(node)

    @Test fun `guidance covers frozen T1 then T2 kinds with registry cardinality`() {
        val result = guidance(DeploymentMode.API)
        assertEquals(allKinds, result.kinds.map { it.kind })
        assertEquals(listOf("T1", "T1", "T1", "T2", "T2", "T2", "T2", "T2"), result.kinds.map { it.tier })
        assertEquals(listOf("many", "many", "one", "many", "many", "many", "many", "many"), result.kinds.map { it.cardinality })
        assertThrows(UnsupportedOperationException::class.java) { (result.kinds as MutableList).clear() }
        assertNull(result.kind("deployment_mode"))
        assertNull(result.kind("rag_pipeline"))
    }

    @Test fun `each accepted mode derives needed not-needed and depends-on-mode from registry activation`() {
        val api = guidance(DeploymentMode.API)
        t1.forEach { assertEquals(ModeRequirement.NEEDED, requirement(api, it)) }
        infrastructure.forEach { assertEquals(ModeRequirement.NOT_NEEDED, requirement(api, it), it) }
        assertEquals(ModeRequirementReason.API_MODE, api.kind("hosting_platform")!!.reason)
        assertEquals(ModeRequirementReason.NOT_SELF_HOSTED_MODE, api.kind("accelerator")!!.reason)

        val managed = guidance(DeploymentMode.MANAGED)
        assertEquals(ModeRequirement.NEEDED, requirement(managed, "hosting_platform"))
        assertEquals(ModeRequirementReason.NON_API_MODE, managed.kind("hosting_platform")!!.reason)
        selfHosted.forEach { assertEquals(ModeRequirement.NOT_NEEDED, requirement(managed, it), it) }

        val self = guidance(DeploymentMode.SELF_HOSTED)
        infrastructure.forEach { assertEquals(ModeRequirement.NEEDED, requirement(self, it), it) }
        assertEquals(ModeRequirementReason.SELF_HOSTED_MODE, self.kind("inference_engine")!!.reason)

        // No accepted hybrid serving-path policy: local-serving kinds are never decided here.
        val hybrid = guidance(DeploymentMode.HYBRID)
        assertEquals(ModeRequirement.NEEDED, requirement(hybrid, "hosting_platform"))
        selfHosted.forEach {
            assertEquals(ModeRequirement.DEPENDS_ON_MODE, requirement(hybrid, it), it)
            assertEquals(ModeRequirementReason.HYBRID_SERVING_PATH_UNDECIDED, hybrid.kind(it)!!.reason)
            assertEquals(SlotStatus.AWAITING_MODE, status(hybrid, it))
        }

        for (result in listOf(api, managed, self, hybrid)) {
            assertEquals(ModeRequirement.OPTIONAL, requirement(result, "storage"))
            assertEquals(SlotStatus.NOT_SELECTED, status(result, "storage"))
            t1.forEach { assertEquals(ModeRequirementReason.ALWAYS, result.kind(it)!!.reason) }
        }
    }

    @Test fun `unresolved mode keeps always-needed T1 guidance and awaits mode for every mode-dependent kind`() {
        val saved = arrayOf(row("model"), row("hosting_platform"), row("accelerator", enabled = false))
        val result = guidance(null, *saved)
        assertNull(result.mode)
        assertEquals(infrastructure, result.awaitingModeKinds)
        infrastructure.forEach { assertEquals(ModeRequirementReason.MODE_UNRESOLVED, result.kind(it)!!.reason) }
        assertEquals(listOf("sel_hosting_platform"), result.kind("hosting_platform")!!.enabledSelectionIds)
        assertEquals(listOf("sel_accelerator"), result.kind("accelerator")!!.disabledSelectionIds)
        assertEquals(listOf("model_provider", "context_policy"), result.unmetKinds)
        assertEquals(SlotStatus.SATISFIED, status(result, "model"))
    }

    @Test fun `presence status separates missing primary-missing disabled and retained selections`() {
        val result = guidance(DeploymentMode.SELF_HOSTED,
            row("model"), row("model", id = "sel_model_secondary", role = "secondary"),
            row("model_provider", role = "secondary"),
            row("context_policy", enabled = false),
            row("hosting_platform"), row("accelerator"),
            row("compute_profile", role = "fallback"), row("compute_profile", id = "sel_compute_off", enabled = false),
            row("storage", role = "cache"))
        assertEquals(SlotStatus.SATISFIED, status(result, "model"))
        assertEquals(listOf("sel_model", "sel_model_secondary"), result.kind("model")!!.enabledSelectionIds)
        assertEquals(SlotStatus.PRIMARY_MISSING, status(result, "model_provider"))
        assertEquals(SlotStatus.MISSING, status(result, "context_policy"))
        assertEquals(listOf("sel_context_policy"), result.kind("context_policy")!!.disabledSelectionIds)
        assertEquals(SlotStatus.PRIMARY_MISSING, status(result, "compute_profile"))
        assertEquals(listOf("sel_compute_off"), result.kind("compute_profile")!!.disabledSelectionIds)
        assertEquals(SlotStatus.MISSING, status(result, "inference_engine"))
        assertEquals(SlotStatus.SELECTED_WITHOUT_PRIMARY, status(result, "storage"))
        assertEquals(listOf("model_provider", "context_policy", "compute_profile", "inference_engine"), result.unmetKinds)
        assertTrue(result.kind("compute_profile")!!.unmet)
        assertFalse(result.kind("storage")!!.unmet)

        val api = guidance(DeploymentMode.API, row("hosting_platform", enabled = false), row("accelerator"))
        assertEquals(SlotStatus.RETAINED_NOT_NEEDED, status(api, "hosting_platform"))
        assertEquals(SlotStatus.RETAINED_NOT_NEEDED, status(api, "accelerator"))
        assertEquals(SlotStatus.NOT_SELECTED, status(api, "compute_profile"))
        assertEquals(listOf("hosting_platform", "accelerator"), api.retainedNotNeededKinds)
    }

    @Test fun `cardinality-one kind cannot hold two active selections while many kinds stay independent`() {
        assertThrows(IllegalArgumentException::class.java) {
            components(row("context_policy"), row("context_policy", id = "sel_context_two", role = "secondary"))
        }
        val result = guidance(DeploymentMode.SELF_HOSTED,
            row("context_policy"), row("context_policy", id = "sel_context_off", role = "secondary", enabled = false),
            row("accelerator"), row("accelerator", id = "sel_accelerator_two", role = "secondary"))
        assertEquals(listOf("sel_context_policy"), result.kind("context_policy")!!.enabledSelectionIds)
        assertEquals(listOf("sel_context_off"), result.kind("context_policy")!!.disabledSelectionIds)
        assertEquals(listOf("sel_accelerator", "sel_accelerator_two"), result.kind("accelerator")!!.enabledSelectionIds)
    }

    @Test fun `mode switches through managed commands recompute guidance while retaining every selection and setting`() {
        val catalog = catalogWithModes()
        val snapshot = SelectionCatalogSnapshot.fromJson(bytes(catalog))
        val pins = requireNotNull(DraftCurrentInputs.read(bytes(catalog), bytes(fixture("dependency-graph")), bytes(fixture("ruleset"))))
        fun choice(id: String, version: String) = CatalogSelectionChoice(snapshot.hash, "deployment_mode", id, version)
        fun replaced(content: DraftContent, mode: String) = (DraftSelectionCommands.apply(content,
            SelectionCommand.Replace("sel_deployment_mode", choice("cat.deployment_mode.test_$mode", "test-$mode")), snapshot)
            as SelectionEdit.Ready).content

        // API draft with retained self-hosting work: hosting and a disabled accelerator already entered.
        val apiRows = listOf(row("workload"), row("deployment_mode"), row("model_provider"), row("model"),
            row("context_policy"), row("hosting_platform"), row("accelerator", enabled = false))
        val store = LocalDraftStore(root)
        val start = replaced(DraftContent(components = DraftSelections(apiRows)), "api")
        val apiDraft = (store.save(null, start, mapOf("note" to "synthetic")) as DraftSave.Saved).draft
        val api = pins.deploymentModeRequirements(apiDraft)
        assertEquals(DeploymentMode.API, api.mode)
        assertEquals(emptyList<String>(), api.unmetKinds)
        assertEquals(listOf("hosting_platform", "accelerator"), api.retainedNotNeededKinds)

        // One command and one saved revision for the switch to self-hosted.
        val selfContent = (DraftSelectionCommands.apply(apiDraft.content, SelectionCommand.Replace("sel_deployment_mode",
            choice("cat.deployment_mode.fixture", "2026.10-demo")), snapshot) as SelectionEdit.Ready).content
        val selfDraft = (store.save(apiDraft.version, selfContent, apiDraft.metadata) as DraftSave.Saved).draft
        assertEquals(apiDraft.history.size + 1, selfDraft.history.size)
        val self = pins.deploymentModeRequirements(selfDraft)
        assertEquals(DeploymentMode.SELF_HOSTED, self.mode)
        val toSelf = DeploymentModeRequirementGuidance.transition(api, self)
        assertEquals(listOf("accelerator", "compute_profile", "inference_engine"), toSelf.newlyUnmet)
        assertEquals(listOf("hosting_platform", "accelerator", "compute_profile", "inference_engine"), toSelf.requirementChanged)
        assertEquals(emptyList<String>(), toSelf.resolved)
        assertEquals(listOf("sel_accelerator"), self.kind("accelerator")!!.disabledSelectionIds)
        assertEquals(SlotStatus.SATISFIED, status(self, "hosting_platform"))

        // Every saved selection, including disabled work and its settings, is retained byte-for-byte except the mode pin.
        fun others(content: DraftContent) = content.components.selections.filter { it.kind != "deployment_mode" }.map { it.toJson() }
        assertEquals(others(apiDraft.content), others(selfDraft.content))
        assertEquals(apiDraft.content.components.links, selfDraft.content.components.links)

        // Back to API: self-hosting kinds become retained-not-needed instead of being removed.
        val back = (store.save(selfDraft.version, replaced(selfDraft.content, "api"), selfDraft.metadata) as DraftSave.Saved).draft
        val backGuidance = pins.deploymentModeRequirements(back)
        val toApi = DeploymentModeRequirementGuidance.transition(self, backGuidance)
        assertEquals(listOf("accelerator", "compute_profile", "inference_engine"), toApi.resolved)
        assertEquals(emptyList<String>(), toApi.newlyUnmet)
        assertEquals(listOf("hosting_platform", "accelerator"), toApi.newlyRetainedNotNeeded)
        assertEquals(others(apiDraft.content), others(back.content))
        assertEquals(api, backGuidance)
        assertTrue(DeploymentModeRequirementGuidance.transition(api, backGuidance).unchanged)
    }

    @Test fun `managed and hybrid catalog modes resolve through pinned inputs and disabling the mode awaits a decision`() {
        val catalog = catalogWithModes()
        val snapshot = SelectionCatalogSnapshot.fromJson(bytes(catalog))
        val pins = requireNotNull(DraftCurrentInputs.read(bytes(catalog), bytes(fixture("dependency-graph")), bytes(fixture("ruleset"))))
        val base = DraftContent(components = DraftSelections(listOf(row("deployment_mode"), row("model"), row("hosting_platform"))))
        val store = LocalDraftStore(root)
        var draft = (store.save(null, base, emptyMap()) as DraftSave.Saved).draft
        // The fixture mode is self_hosted, so the three self-hosted kinds start unmet, beside the
        // always-needed T1 kinds that base leaves empty.
        val selfHostedStart = pins.deploymentModeRequirements(draft)
        assertEquals(DeploymentMode.SELF_HOSTED, selfHostedStart.mode)
        assertEquals(listOf("model_provider", "context_policy") + selfHosted, selfHostedStart.unmetKinds)
        val seen = mutableMapOf<String, DeploymentModeRequirements>()
        for (mode in listOf("managed", "hybrid")) {
            val content = (DraftSelectionCommands.apply(draft.content, SelectionCommand.Replace("sel_deployment_mode",
                CatalogSelectionChoice(snapshot.hash, "deployment_mode", "cat.deployment_mode.test_$mode", "test-$mode")),
                snapshot) as SelectionEdit.Ready).content
            draft = (store.save(draft.version, content, draft.metadata) as DraftSave.Saved).draft
            seen[mode] = pins.deploymentModeRequirements(draft)
        }
        assertEquals(DeploymentMode.MANAGED, seen.getValue("managed").mode)
        assertEquals(DeploymentMode.HYBRID, seen.getValue("hybrid").mode)
        val managedToHybrid = DeploymentModeRequirementGuidance.transition(seen.getValue("managed"), seen.getValue("hybrid"))
        assertEquals(selfHosted, managedToHybrid.requirementChanged)
        assertEquals(selfHosted, managedToHybrid.newlyAwaitingMode)
        assertEquals(emptyList<String>(), managedToHybrid.resolved)

        // self_hosted to hybrid leaves the self-hosted gaps undecided; it never reports them as resolved.
        val selfToHybrid = DeploymentModeRequirementGuidance.transition(selfHostedStart, seen.getValue("hybrid"))
        assertEquals(emptyList<String>(), selfToHybrid.resolved)
        assertEquals(selfHosted, selfToHybrid.newlyAwaitingMode)
        assertEquals(emptyList<String>(), selfToHybrid.newlyUnmet)
        selfHosted.forEach {
            assertEquals(ModeRequirementReason.HYBRID_SERVING_PATH_UNDECIDED, seen.getValue("hybrid").kind(it)!!.reason)
        }

        val disabled = (DraftSelectionCommands.apply(draft.content, SelectionCommand.SetEnabled("sel_deployment_mode", false), snapshot)
            as SelectionEdit.Ready).content
        draft = (store.save(draft.version, disabled, draft.metadata) as DraftSave.Saved).draft
        val unresolved = pins.deploymentModeRequirements(draft)
        assertNull(unresolved.mode)
        assertEquals(infrastructure, unresolved.awaitingModeKinds)
        infrastructure.forEach { assertEquals(ModeRequirementReason.MODE_UNRESOLVED, unresolved.kind(it)!!.reason) }
        assertEquals(listOf("sel_hosting_platform"), unresolved.kind("hosting_platform")!!.enabledSelectionIds)

        // Disabling the mode awaits a decision for every mode-dependent kind; none of them is resolved.
        val selfToUnresolved = DeploymentModeRequirementGuidance.transition(selfHostedStart, unresolved)
        assertEquals(emptyList<String>(), selfToUnresolved.resolved)
        assertEquals(infrastructure, selfToUnresolved.newlyAwaitingMode)
        val hybridToUnresolved = DeploymentModeRequirementGuidance.transition(seen.getValue("hybrid"), unresolved)
        assertEquals(emptyList<String>(), hybridToUnresolved.resolved)
        assertEquals(listOf("hosting_platform"), hybridToUnresolved.newlyAwaitingMode)
        assertEquals(3, draft.content.components.selections.size)
    }

    @Test fun `remove and disable sequences recompute presence without touching other selections or links`() {
        val accelerator = row("accelerator"); val engine = row("inference_engine"); val second = row("accelerator", id = "sel_accelerator_two", role = "secondary")
        val links = listOf(LocalSelectionLink.fromJson(mapper.createObjectNode().put("id", "link_engine_accelerator")
            .put("from_selection_id", engine.id).put("to_selection_id", accelerator.id).put("relation", "runs_on")),
            LocalSelectionLink.fromJson(mapper.createObjectNode().put("id", "link_engine_second")
            .put("from_selection_id", engine.id).put("to_selection_id", second.id).put("relation", "runs_on")))
        val start = DraftContent(components = DraftSelections(listOf(accelerator, second, engine), links))
        val removed = DraftSelectionCommands.apply(start, SelectionCommand.Remove(accelerator.id)) as SelectionEdit.Ready
        assertEquals(listOf("link_engine_accelerator"), removed.change.removedLinkIds)
        assertEquals(listOf("link_engine_second"), removed.content.components.links.map { it.id })
        val afterRemove = DeploymentModeRequirementGuidance.of(removed.content.components, DeploymentMode.SELF_HOSTED)
        // Primary removed, secondary retained: flagged, never promoted.
        assertEquals(SlotStatus.PRIMARY_MISSING, afterRemove.kind("accelerator")!!.status)
        assertEquals(listOf("sel_accelerator_two"), afterRemove.kind("accelerator")!!.enabledSelectionIds)
        assertEquals("secondary", removed.content.components.selections.single { it.id == second.id }.role)
        val disabled = DraftSelectionCommands.apply(removed.content, SelectionCommand.SetEnabled(second.id, false)) as SelectionEdit.Ready
        val afterDisable = DeploymentModeRequirementGuidance.of(disabled.content.components, DeploymentMode.SELF_HOSTED)
        assertEquals(SlotStatus.MISSING, afterDisable.kind("accelerator")!!.status)
        assertEquals(listOf("sel_accelerator_two"), afterDisable.kind("accelerator")!!.disabledSelectionIds)
        val disableTransition = DeploymentModeRequirementGuidance.transition(afterRemove, afterDisable)
        assertEquals(emptyList<String>(), disableTransition.requirementChanged)
        assertEquals(emptyList<String>(), disableTransition.newlyUnmet)
        assertFalse(disableTransition.unchanged)
        assertEquals(SlotStatus.SATISFIED, afterDisable.kind("inference_engine")!!.status)
        assertEquals(engine.toJson(), disabled.content.components.selections.single { it.id == engine.id }.toJson())
        // Every retained link still points at an existing selection.
        val ids = disabled.content.components.selections.map { it.id }.toSet()
        assertTrue(disabled.content.components.links.all { it.fromSelectionId in ids && it.toSelectionId in ids })
    }

    @Test fun `guidance computation never mutates its input`() {
        val content = DraftSelections(listOf(row("model"), row("accelerator", enabled = false)))
        val before = content.selections.map { it.toJson() }
        DeploymentModeRequirementGuidance.of(content, DeploymentMode.API)
        DeploymentModeRequirementGuidance.of(content, null)
        assertEquals(before, content.selections.map { it.toJson() })
        val result = DeploymentModeRequirementGuidance.of(content, DeploymentMode.SELF_HOSTED)
        assertThrows(UnsupportedOperationException::class.java) { (result.kind("accelerator")!!.disabledSelectionIds as MutableList).clear() }
    }
}
