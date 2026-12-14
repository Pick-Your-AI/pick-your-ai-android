package ai.pickyour.core.preview

import ai.pickyour.core.drafts.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Saved planning inputs retain omission separately from an explicitly disabled gate. */
class GuardrailPresenceRegressionTest {
    @TempDir lateinit var root: Path

    @Test fun `typed gate presence survives save reopen and removal`() {
        val catalog = SelectionFixtures.catalog()
        val source = SelectionFixtures.selection("evaluation_suite", "evaluation")
        val item = PreviewCatalogItem(source.catalogItemId, "synthetic", source.kind, source.catalogItemVersion, "T6")
        val add = (PreviewSelectionForms.add(source.id, item, catalog.hash.hex,
            PreviewSelectionForm(source.role, false, "{}")) as PreviewSelectionPreparation.Ready).command
        val store = LocalDraftStore(root)
        val initial = (store.save(null, DraftContent()) as DraftSave.Saved).draft
        var current = (store.applySelection(DraftSelectionIntent(initial.version, add), catalog) as DraftSelectionSave.Saved).draft
        fun selection() = current.content.components.selections.single()
        fun reopen() { current = (LocalDraftStore(root).load() as DraftLoad.Available).draft }
        fun setGate(value: Boolean?) {
            val command = (PreviewEvaluationSuiteSettings.configure(selection(),
                PreviewEvaluationSuiteInput(gateRequired = value)).preparation as PreviewSelectionPreparation.Ready).command
            current = (store.applySelection(DraftSelectionIntent(current.version, command)) as DraftSelectionSave.Saved).draft
            reopen()
        }
        reopen()
        assertNull(PreviewEvaluationSuiteSettings.initial(selection()).gateRequired)
        assertFalse(selection().settings.has("gate_required"))
        setGate(false)
        assertEquals(false, PreviewEvaluationSuiteSettings.initial(selection()).gateRequired)
        assertTrue(selection().settings.has("gate_required"))
        assertFalse(selection().enabled)
        setGate(null)
        assertNull(PreviewEvaluationSuiteSettings.initial(selection()).gateRequired)
        assertFalse(selection().settings.has("gate_required"))
        assertFalse(selection().enabled)
    }
}
