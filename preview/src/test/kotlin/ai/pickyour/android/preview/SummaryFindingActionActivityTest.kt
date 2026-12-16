package ai.pickyour.android.preview

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.drafts.*
import ai.pickyour.core.evaluation.DraftCurrentInputs
import ai.pickyour.core.evaluation.DraftRuleFinding
import ai.pickyour.core.preview.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * Actual saved inputs and rule execution feed the summary; no Current state or outcome is fabricated.
 * These SDK28 simulations are not installed-device, TalkBack or keyboard evidence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en +ldltr")
@LooperMode(LooperMode.Mode.PAUSED)
class SummaryFindingActionActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()
    private var destroyed = false

    @Before fun launch() {
        AutosaveUiClock.pause()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled && button(R.string.retry_catalog).isEnabled }
        button(R.string.save_draft).performClick()
        await { state() is PreviewCurrentDraftState.Current }
        finishWork()
    }
    @After fun close() { if (!destroyed) controller.pause().stop().destroy() }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(name: String): T = PreviewActivity::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(activity) as T
    private fun setField(name: String, value: Any) { PreviewActivity::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.set(activity, value) }
    private fun worker() = field<ExecutorService>("worker")
    private fun state(): PreviewCurrentDraftState {
        val section = field<CurrentDraftCheckSection>("currentChecks")
        return (CurrentDraftCheckSection::class.java.getDeclaredField("analysis").apply { isAccessible = true }
            .get(section) as PreviewCurrentDraftAnalysis).state
    }
    private fun current() = state() as PreviewCurrentDraftState.Current
    private fun saved() = field<PreviewStoredDraft>("savedRecord")
    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root); if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun button(label: Int) = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
    private fun summary() = activity.findViewById<CurrentDraftSummarySection>(R.id.draft_summary)
    private fun findings() = summary().findViewById<TextView>(R.id.draft_summary_findings)
    private fun findingAction(): Button? = summary().findViewById(R.id.draft_summary_finding_action)
    private fun idle() = AutosaveUiClock.idle()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (System.nanoTime() < deadline) { idle(); if (condition()) return; Thread.sleep(10) }
        fail("Timed out waiting for the actual current check")
    }
    private fun finishWork() { repeat(5) { idle(); worker().submit {}.get(25, TimeUnit.SECONDS); idle() } }
    private fun document(name: String) = activity.assets.open("$name.json").bufferedReader().use { JSONObject(it.readText()) }
    private fun store() = LocalDraftStore(activity.noBackupFilesDir.toPath().resolve("guest-draft"))
    private fun disk() = Files.walk(activity.noBackupFilesDir.toPath()).use { paths ->
        paths.filter(Files::isRegularFile).toList().associate {
            activity.noBackupFilesDir.toPath().relativize(it).toString() to
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(it)).toList()
        }
    }
    private fun latestDialog(): AlertDialog? = ShadowAlertDialog.getLatestAlertDialog()
    private fun reopen() {
        button(R.string.reopen_draft).performClick(); idle()
        requireNotNull(latestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle()
        await { !field<Boolean>("storageBusy") && field<Boolean>("storageReady") }
        finishWork(); await { state() is PreviewCurrentDraftState.Current }
        finishWork()
    }

    /** Validated catalog bytes feed every actual Activity authority, as in the current finding context tests. */
    private fun installInputs(catalog: JSONObject): DraftCurrentInputs {
        val bytes = catalog.toString().toByteArray(Charsets.UTF_8)
        val fixture = CatalogFixtureData.read({ bytes }) { activity.assets.open("pricebook.json") }
        val browser = requireNotNull(fixture.catalog)
        val inputs = requireNotNull(DraftCurrentInputs.read(bytes,
            document("dependency-graph").toString().toByteArray(Charsets.UTF_8), document("ruleset").toString().toByteArray(Charsets.UTF_8)))
        val catalogSnapshot = SelectionCatalogSnapshot.fromJson(bytes)
        assertEquals(inputs.catalogHash, catalogSnapshot.hash)
        setField("catalogFixture", fixture); setField("componentCatalog", catalogSnapshot); setField("currentCheckInputs", inputs)
        field<SelectionEditSection>("componentSection").catalog(browser.items, browser.hash)
        field<CatalogBrowseSection>("catalog").show(browser)
        finishWork()
        return inputs
    }

    /**
     * Two model selections whose stored order differs from the evaluator's sorted affected-ID order.
     * The secondary uses its own catalog ID with an exact matching version.
     */
    private fun installModels(): PreviewCurrentDraftState.Current {
        val selections = document("build").getJSONArray("selections")
        val template = (0 until selections.length()).map(selections::getJSONObject).single { it.getString("kind") == "model" }
        val catalog = document("catalog")
        val items = catalog.getJSONArray("items")
        val model = (0 until items.length()).map(items::getJSONObject).single { it.getString("id") == "cat.model.fixture" }
        items.put(JSONObject(model.toString()).put("id", "cat.model.context_1").put("version", "context-1-v1"))
        val rows = listOf(
            LocalSelection.fromJson(JSONObject(template.toString()).put("id", "sel_model_z_primary").toString().toByteArray(Charsets.UTF_8)),
            LocalSelection.fromJson(JSONObject(template.toString()).put("id", "sel_model_a_01").put("role", "secondary_1")
                .put("catalog_item_id", "cat.model.context_1").put("catalog_item_version", "context-1-v1")
                .toString().toByteArray(Charsets.UTF_8)),
        )
        installInputs(catalog)
        val durable = (store().load() as DraftLoad.Available).draft
        assertTrue(store().save(durable.version, durable.content.withComponents(DraftSelections(rows)), durable.metadata) is DraftSave.Saved)
        reopen()
        val result = current()
        assertEquals(rows, saved().components.selections)
        assertEquals(saved().revision, result.request.binding.sourceRevision)
        assertTrue("The fixture needs an actual failed observation with recorded affected selections",
            result.outcome.findings.any { finding -> finding.outcome == "fail" && finding.selectionIds.any { it in rows.map(LocalSelection::id) } })
        return result
    }

    private fun rank(severity: String) = listOf("error", "warning", "info").indexOf(severity).let { if (it < 0) 3 else it }

    /** Independent statement of the documented order: severity, earliest recorded selection, then rule ID. */
    private fun expectedTarget(record: PreviewStoredDraft, findings: List<DraftRuleFinding>): Pair<DraftRuleFinding, String>? {
        val ids = record.components.selections.map { it.id }
        return findings.filter { it.outcome == "fail" }.flatMap { finding ->
            finding.selectionIds.filter { it in ids }.map { finding to it }
        }.sortedWith(compareBy({ rank(it.first.severity) }, { ids.indexOf(it.second) }, { it.first.ruleId })).firstOrNull()
    }

    private fun assertCounts(revision: Long, findingsList: List<DraftRuleFinding>) {
        val failed = findingsList.filter { it.outcome == "fail" }
        assertEquals(View.VISIBLE, findings().visibility)
        assertEquals(activity.getString(R.string.draft_summary_findings, revision.toString(), failed.size,
            failed.count { it.severity == "error" }, failed.count { it.severity == "warning" }, failed.count { it.severity == "info" },
            findingsList.count { it.outcome == "unknown" }, findingsList.count { it.outcome == "skipped" },
            findingsList.count { it.outcome == "pass" }), findings().text.toString())
    }

    @Test fun completedCheckCountsStaySeparateAndNoDestinationIsInventedWithoutARecordedSelection() {
        val result = current()
        val record = saved()
        assertCounts(record.revision, result.outcome.findings)
        assertTrue(findings().text.contains("not a readiness or compatibility verdict"))
        if (expectedTarget(record, result.outcome.findings) == null) {
            assertNull("No failed observation names a recorded selection, so no destination is offered", findingAction())
        }
        assertNotNull(summary().findViewById<Button>(R.id.draft_summary_component_action))
        assertNotNull(summary().findViewById<Button>(R.id.draft_summary_planning_action))
    }

    @Test fun failedObservationOpensItsAffectedRecordedComponentWithoutWriting() {
        val result = installModels()
        val record = saved()
        assertCounts(record.revision, result.outcome.findings)
        val (finding, selectionId) = requireNotNull(expectedTarget(record, result.outcome.findings))
        val action = requireNotNull(findingAction())
        assertTrue(action.isEnabled); assertTrue(action.isShown)
        val label = action.text.toString()
        assertTrue(label, label.contains(selectionId)); assertTrue(label, label.contains(finding.ruleId))
        assertTrue(label, label.contains(finding.severity))
        val parent = action.parent as ViewGroup
        val component = summary().findViewById<Button>(R.id.draft_summary_component_action)
        assertSame(parent, component.parent)
        assertEquals("Ranked directly before the generic component chooser", parent.indexOfChild(component) - 1, parent.indexOfChild(action))
        val input: View? = summary().findViewById(R.id.draft_summary_input_action)
        if (input != null) assertTrue("Required inputs stay first", parent.indexOfChild(input) < parent.indexOfChild(action))

        val before = disk(); val baseline = record.baselineIdentity
        action.performClick(); idle()
        val picker = requireNotNull(latestDialog())
        assertTrue(picker.isShowing)
        val selection = record.components.selections.single { it.id == selectionId }
        assertEquals("The existing action list opens for the affected selection",
            ComponentSelectionText.selection(activity, selection), shadowOf(picker).title.toString())
        assertEquals(activity.getString(R.string.component_configure), picker.listView.adapter.getItem(0).toString())
        picker.getButton(AlertDialog.BUTTON_NEGATIVE).performClick(); idle()
        assertEquals("Navigation writes nothing", before, disk())
        assertSame(record, saved()); assertEquals(baseline, saved().baselineIdentity)
        // The open action list may pause the check; once closed it settles on the same unchanged revision.
        await { state() is PreviewCurrentDraftState.Current }
        val settled = current()
        assertEquals(record.revision, settled.request.binding.sourceRevision)
        assertEquals(result.request.binding.sourceHash.hex, settled.request.binding.sourceHash.hex)
        fun key(target: Pair<DraftRuleFinding, String>?) = target?.let { Triple(it.first.ruleId, it.first.severity, it.second) }
        assertEquals(key(expectedTarget(record, result.outcome.findings)), key(expectedTarget(record, settled.outcome.findings)))
        assertEquals("Navigation writes nothing", before, disk())
    }

    @Test fun pendingEditsRetireTheFindingActionAndItsCounts() {
        installModels()
        val old = requireNotNull(findingAction())
        val before = disk()
        val opened = latestDialog()
        field<EditText>("title").setText("pending summary finding edit"); idle()
        assertFalse("A pending edit is not the checked revision", state() is PreviewCurrentDraftState.Current)
        assertNull(findingAction())
        assertEquals(View.GONE, findings().visibility)
        assertFalse(old.isEnabled)
        old.performClick(); idle()
        assertSame("A retired control cannot open an editor", opened, latestDialog())
        assertEquals(before, disk())
    }

    @Test fun pauseRetiresTheActionAndResumeOffersOnlyAFreshCurrentDestination() {
        installModels()
        val old = requireNotNull(findingAction())
        val opened = latestDialog()
        controller.pause(); idle()
        assertFalse(old.isEnabled)
        old.performClick(); idle()
        assertSame(opened, latestDialog())
        controller.resume(); finishWork()
        await { state() is PreviewCurrentDraftState.Current && findingAction() != null }
        val fresh = requireNotNull(findingAction())
        assertNotSame(old, fresh)
        assertTrue(fresh.isEnabled)
        assertFalse(old.isEnabled)
    }

    @Test fun replacingTheDraftCannotReplayAnOldFindingAction() {
        installModels()
        val old = requireNotNull(findingAction())
        val oldRecord = saved()
        val durable = (store().load() as DraftLoad.Available).draft
        assertTrue(store().save(durable.version, durable.content.withComponents(DraftSelections(emptyList())), durable.metadata) is DraftSave.Saved)
        reopen()
        assertNotSame(oldRecord, saved())
        assertTrue(saved().components.selections.isEmpty())
        assertFalse(old.isEnabled)
        val opened = latestDialog()
        old.performClick(); idle()
        assertSame(opened, latestDialog())
        assertNull(findingAction())
        assertCounts(saved().revision, current().outcome.findings)
    }
}
