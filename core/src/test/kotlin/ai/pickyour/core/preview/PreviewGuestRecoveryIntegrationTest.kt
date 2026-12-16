package ai.pickyour.core.preview

import ai.pickyour.core.cache.CacheWritePoint
import ai.pickyour.core.cache.VerifiedArtifactCache
import ai.pickyour.core.contracts.ContractDecimal
import ai.pickyour.core.drafts.Activation
import ai.pickyour.core.drafts.DraftStorageFailure
import ai.pickyour.core.drafts.DraftWorkload
import ai.pickyour.core.drafts.LocalDraftStore
import ai.pickyour.core.drafts.OptionalTier
import ai.pickyour.core.drafts.SelectionCatalogSnapshot
import ai.pickyour.core.drafts.SelectionCommand
import ai.pickyour.core.drafts.SelectionFixtures
import ai.pickyour.core.evaluation.DraftCurrentInputs
import ai.pickyour.core.evaluation.DraftCurrentUnavailable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path

class PreviewGuestRecoveryIntegrationTest {
    @TempDir lateinit var root: Path

    @Test fun `guest recovery keeps configured work and findings tied to acknowledged revisions`() {
        val guestId = PreviewDraftId("guest-draft")
        val library = PreviewDraftLibrary(root)
        val adapter = library.openLegacy()
        fun reopen(id: PreviewDraftId = guestId): PreviewStoredDraft =
            (PreviewDraftLibrary(root).open(id).load() as PreviewDraftLoad.Available).record
        fun fixture(name: String) = SelectionFixtures.resource("/contracts/v1/examples/$name.json")

        val catalogBytes = fixture("catalog")
        val browser = requireNotNull(PreviewCatalogBrowser.read(catalogBytes))
        val catalog = SelectionCatalogSnapshot.fromJson(catalogBytes)
        val inputs = requireNotNull(DraftCurrentInputs.read(catalogBytes, fixture("dependency-graph"), fixture("ruleset")))
        val workload = DraftWorkload(currency = "USD", monthlyBudgetAmount = ContractDecimal.parse("1000.00"))
        val initial = (adapter.save(null, PreviewDraftFields("Synthetic guest recovery"), workloadInput = workload)
            as PreviewDraftSave.Saved).record
        assertTrue(initial.components.selections.isEmpty())
        assertNull(initial.workloadInput.region)

        val model = SelectionFixtures.selection()
        val item = browser.items.single { it.id == model.catalogItemId && it.version == model.catalogItemVersion }
        val route = requireNotNull(PreviewComponentRoute.restore(item.kind, item.id, item.version, browser.hash))
        assertTrue(route.matches(item, browser.hash))
        val addModel = PreviewSelectionForms.add(model.id, item, route.snapshotHash,
            PreviewSelectionForm(model.role, model.enabled, PreviewSelectionForms.settingsText(model)))
            as PreviewSelectionPreparation.Ready
        val selected = (adapter.applySelection(initial, addModel.command, catalog) as PreviewSelectionSave.Saved).record
        val selectedModel = selected.components.selections.single()
        val invalid = PreviewModelSettings.configure(selectedModel,
            PreviewModelSettings.initial(selectedModel).copy(temperature = "3"))
        assertEquals(PreviewSelectionPreparation.Invalid, invalid.preparation)
        assertEquals(selected.baselineIdentity, reopen().baselineIdentity)

        val roleEdit = PreviewSelectionForms.configureRole(selectedModel, "alternate") as PreviewSelectionPreparation.Ready
        var configured = (adapter.applySelection(selected, roleEdit.command) as PreviewSelectionSave.Saved).record
        assertEquals("alternate", configured.components.selections.single().role)
        assertEquals(selectedModel.settings, configured.components.selections.single().settings)
        val retainedSelections = listOf(SelectionFixtures.selection("knowledge_base", "sel_knowledge_base"),
            SelectionFixtures.selection("cost_policy", "sel_cost_policy"))
        for (selection in retainedSelections) {
            val add = SelectionCommand.Add(selection, SelectionFixtures.choice(catalog, selection))
            configured = (adapter.applySelection(configured, add, catalog) as PreviewSelectionSave.Saved).record
        }
        val enabled = (adapter.setActivation(configured, OptionalTier.T3, Activation.ENABLED) as PreviewDraftSave.Saved).record
        val analysis = PreviewCurrentDraftAnalysis()
        val authority = Any()
        val stale = requireNotNull(analysis.update(enabled, inputs, true, authority))

        val beforeCommitFailure = PreviewDraftPersistence(LocalDraftStore(root.resolve(guestId.value)) { path ->
            VerifiedArtifactCache(path, LocalDraftStore.MAX_BYTES) { point ->
                if (point == CacheWritePoint.POINTER_STAGED) throw IOException("synthetic pre-commit failure")
            }
        })
        assertEquals(PreviewDraftSave.Failed(DraftStorageFailure.IO_FAILURE),
            beforeCommitFailure.setActivation(enabled, OptionalTier.T3, Activation.DISABLED))
        assertEquals(enabled.baselineIdentity, reopen().baselineIdentity)

        val disabled = (adapter.setActivation(enabled, OptionalTier.T3, Activation.DISABLED) as PreviewDraftSave.Saved).record
        val reopened = reopen()
        assertEquals(disabled.baselineIdentity, reopened.baselineIdentity)
        assertEquals(enabled.components, reopened.components)
        assertEquals(workload, reopened.workloadInput)
        val retainedTier = enabled.optionalTiers.getValue(OptionalTier.T3).withActivation(Activation.DISABLED)
        assertEquals(enabled.optionalTiers + (OptionalTier.T3 to retainedTier), reopened.optionalTiers)
        assertEquals(PreviewDraftSave.Conflict, adapter.setActivation(enabled, OptionalTier.T3, Activation.ENABLED))

        analysis.execute(stale, adapter::load)
        assertEquals(PreviewCurrentUnavailable.SOURCE_CHANGED, (analysis.state as PreviewCurrentDraftState.Unavailable).reason)
        val unresolved = requireNotNull(analysis.update(reopened, inputs, true, authority))
        analysis.execute(unresolved, adapter::load)
        val withheld = (analysis.state as PreviewCurrentDraftState.Withheld).outcome
        assertEquals(reopened.revision, withheld.binding.sourceRevision)
        assertEquals(DraftCurrentUnavailable.OPTIONAL_INTENT_UNRESOLVED, withheld.reason)

        val duplicate = library.duplicate(reopened) as PreviewLibraryCreate.Saved
        assertNotEquals(guestId, duplicate.id)
        assertEquals(reopened.components, reopen(duplicate.id).components)
        assertEquals(reopened.baselineIdentity, reopen().baselineIdentity)

        val reenabled = (adapter.setActivation(reopened, OptionalTier.T3, Activation.ENABLED) as PreviewDraftSave.Saved).record
        assertEquals(enabled.components, reenabled.components)
        assertEquals(enabled.optionalTiers, reenabled.optionalTiers)
        val current = requireNotNull(analysis.update(reenabled, inputs, true, authority))
        analysis.execute(current, adapter::load)
        val result = (analysis.state as PreviewCurrentDraftState.Current).outcome
        assertEquals(reenabled.revision, result.binding.sourceRevision)
        assertEquals(reenabled.draft.version.hash, result.binding.sourceHash)
        assertEquals("unknown", result.findings.single { it.ruleId == "rule.budget.monthly.cap" }.outcome)

        val restored = (adapter.restore(reenabled, reopened.revision) as PreviewDraftSave.Saved).record
        assertEquals(reenabled.revision + 1, restored.revision)
        assertEquals(reopened.revision, restored.history.last().restoredFrom)
        val afterRestore = reopen()
        assertEquals(restored.baselineIdentity, afterRestore.baselineIdentity)
        assertEquals(reopened.draft.content, afterRestore.draft.content)
    }
}
