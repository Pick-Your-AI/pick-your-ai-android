package ai.pickyour.android.preview

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import ai.pickyour.core.drafts.*
import ai.pickyour.core.preview.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * Android #104 (partial): the saved-component summary states whether each recorded exact item/version is held in
 * the on-device snapshot, names that snapshot, and keeps "not loaded" distinct from "not stored". Simulated
 * Robolectric results only, not device, network or reconnect evidence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-rUS")
@LooperMode(LooperMode.Mode.PAUSED)
class SavedComponentLocalStorageActivityTest {
    @get:Rule val temporary = TemporaryFolder()
    private var preview: ActivityController<PreviewActivity>? = null
    private var plain: ActivityController<Activity>? = null
    private var section: CurrentDraftSummarySection? = null

    @After fun close() {
        section?.close()
        preview?.pause()?.stop()?.destroy()
        plain?.pause()?.stop()?.destroy()
    }

    private fun views(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun lines(root: View) = views(root).filterIsInstance<TextView>()
        .filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
    private fun bundled() = RuntimeEnvironment.getApplication().assets.open("catalog.json").use { it.readBytes() }
    private fun buildSelections(): List<JSONObject> {
        val array = RuntimeEnvironment.getApplication().assets.open("build.json").bufferedReader()
            .use { JSONObject(it.readText()).getJSONArray("selections") }
        return (0 until array.length()).map { array.getJSONObject(it) }
            .filter { it.getString("kind") in setOf("model", "model_provider") }
    }
    private fun files(path: Path): Map<String, List<Byte>> = Files.walk(path).use { entries ->
        entries.filter { Files.isRegularFile(it) }.toList().associate {
            path.relativize(it).toString() to MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(it)).toList()
        }
    }
    private fun string(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)
    private fun plural(id: Int, count: Int, vararg args: Any) =
        RuntimeEnvironment.getApplication().resources.getQuantityString(id, count, *args)
    private fun checked(id: String, revision: String, captured: String) =
        string(R.string.draft_summary_local_checked, "\"$id\"", revision, "\"$captured\"")

    // ---- Standalone section with an exact acknowledged record ----

    private fun record(modelVersion: String? = null): Pair<PreviewStoredDraft, Path> {
        val path = temporary.newFolder().toPath()
        val store = LocalDraftStore(path)
        val selections = buildSelections().map { node ->
            if (modelVersion != null && node.getString("kind") == "model") node.put("catalog_item_version", modelVersion)
            LocalSelection.fromJson(node.toString().toByteArray(Charsets.UTF_8))
        }
        assertTrue(store.save(null, DraftContent(components = DraftSelections(selections)),
            mapOf("preview.format" to "1", "preview.title" to "Local storage fixture")) is DraftSave.Saved)
        return (PreviewDraftPersistence(store).load() as PreviewDraftLoad.Available).record to path
    }
    private fun summary(record: PreviewStoredDraft, catalog: PreviewCatalogBrowser?): CurrentDraftSummarySection {
        plain = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = requireNotNull(plain).get()
        return CurrentDraftSummarySection(activity) { true }.also {
            section = it
            activity.setContentView(it)
            it.update(record, PlanningDraftState.SAVED, PreviewWorkloadInputs(), false, false,
                { true }, {}, {}, {}, localCatalog = catalog)
        }
    }
    private fun expand(value: CurrentDraftSummarySection) = views(value).filterIsInstance<Button>()
        .single { it.text.toString() == string(R.string.draft_summary_show_components) }.performClick()
    /** The line is attached only while shown; null means no storage claim is displayed. */
    private fun collapsed(value: CurrentDraftSummarySection): TextView? =
        value.findViewById(R.id.draft_summary_local_storage)
    private fun collapsedText(value: CurrentDraftSummarySection) = requireNotNull(collapsed(value)).text.toString()

    @Test fun everyBundledReferenceIsStoredAndTheCheckedSnapshotIsNamed() {
        val (record, path) = record()
        val before = files(path)
        val value = summary(record, requireNotNull(PreviewCatalogBrowser.read(bundled())))
        assertEquals(plural(R.plurals.draft_summary_local_all_stored, 2, 2), collapsedText(value))
        expand(value)
        val shown = lines(value)
        assertTrue(checked("catalog.fixture.1", "1", "2026-10-16T09:00:00Z") in shown)
        assertEquals(2, shown.count { it == string(R.string.draft_summary_component_local_stored) })
        assertFalse(shown.any { it == string(R.string.draft_summary_component_local_not_stored) })
        assertEquals(before, files(path))
    }

    @Test fun aVersionMissingFromTheSnapshotIsNotStoredAndNothingIsSubstituted() {
        val (record, path) = record("2026.10-not-on-this-device")
        val before = files(path)
        val value = summary(record, requireNotNull(PreviewCatalogBrowser.read(bundled())))
        // Visible before any expansion.
        assertEquals(plural(R.plurals.draft_summary_local_some_missing, 1, 1, 2), collapsedText(value))
        expand(value)
        val shown = lines(value)
        val order = record.components.selections.map {
            if (it.kind == "model") R.string.draft_summary_component_local_not_stored
            else R.string.draft_summary_component_local_stored
        }.map { string(it) }
        assertEquals(order, shown.filter { it.startsWith("On this device:") })
        // The recorded version stays literal; the catalog's own version of that item is never shown in its place.
        assertTrue(shown.any { it.contains("Catalog version: \"2026.10-not-on-this-device\"") })
        assertFalse(shown.any { it.contains("Catalog item: \"cat.model.fixture\"") && it.contains("\"2026.10-demo\"") })
        assertEquals("2026.10-not-on-this-device",
            record.components.selections.single { it.kind == "model" }.catalogItemVersion)
        assertEquals(before, files(path))
    }

    @Test fun aPartialSnapshotNamesItselfAndReportsTheMissingKindsReference() {
        val root = JSONObject(String(bundled()))
        val items = root.getJSONArray("items")
        val kept = JSONArray()
        for (index in 0 until items.length()) items.getJSONObject(index).takeIf { it.getString("kind") != "model" }
            ?.let(kept::put)
        val partial = root.put("items", kept).put("id", "catalog.partial.1").put("revision", 7).toString().toByteArray()
        val (record, _) = record()
        val value = summary(record, requireNotNull(PreviewCatalogBrowser.read(partial)))
        assertEquals(plural(R.plurals.draft_summary_local_some_missing, 1, 1, 2), collapsedText(value))
        expand(value)
        assertTrue(checked("catalog.partial.1", "7", "2026-10-16T09:00:00Z") in lines(value))
        assertEquals(1, lines(value).count { it == string(R.string.draft_summary_component_local_not_stored) })
    }

    @Test fun withoutALoadedSnapshotStorageIsUnknownNeverNotStored() {
        val (record, _) = record()
        val value = summary(record, null)
        assertEquals(string(R.string.draft_summary_local_unknown), collapsedText(value))
        expand(value)
        val shown = lines(value)
        assertEquals(2, shown.count { it == string(R.string.draft_summary_component_local_unknown) })
        assertFalse(shown.any { it == string(R.string.draft_summary_component_local_not_stored) })
        assertFalse(shown.any { it == string(R.string.draft_summary_component_local_stored) })
        assertFalse(shown.any { it.startsWith("Checked against") })
    }

    @Test fun rowsWithoutRecordedIdentitySayTheirSnapshotIsUnknown() {
        val (record, _) = record()
        val rows = PreviewCatalogBrowser("c".repeat(64),
            listOf(PreviewCatalogItem("cat.model.fixture", "FICTIONAL model", "model", "2026.10-demo", "T1")))
        val value = summary(record, rows)
        expand(value)
        assertTrue(string(R.string.draft_summary_local_checked_unrecorded) in lines(value))
    }

    @Test fun unsavedEmptyAndClosedSummariesShowNoLocalStorageClaim() {
        val (record, _) = record()
        val value = summary(record, requireNotNull(PreviewCatalogBrowser.read(bundled())))
        value.update(null, PlanningDraftState.UNSAVED, PreviewWorkloadInputs(), false, false, { true }, {}, {}, {},
            localCatalog = PreviewCatalogBrowser.read(bundled()))
        assertNull(collapsed(value))
        value.update(record, PlanningDraftState.LOADING, PreviewWorkloadInputs(), false, false, { true }, {}, {}, {},
            localCatalog = PreviewCatalogBrowser.read(bundled()))
        assertNull(collapsed(value))
        value.update(record, PlanningDraftState.SAVED, PreviewWorkloadInputs(), false, false, { true }, {}, {}, {},
            localCatalog = PreviewCatalogBrowser.read(bundled()))
        val shown = requireNotNull(collapsed(value))
        // Directly after the saved counts, before the expandable list.
        assertEquals(value.indexOfChild(value.findViewById(R.id.draft_summary_components)) + 1, value.indexOfChild(shown))
        value.close()
        assertNull(collapsed(value))
        assertEquals("", shown.text.toString())
    }

    // ---- The real Activity after the bundled catalog loads ----

    @Test fun previewActivityReportsSavedReferencesAgainstTheBundledSnapshot() {
        AutosaveUiClock.pause()
        preview = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        val activity = requireNotNull(preview).get()
        fun all() = views(activity.window.decorView)
        fun button(label: Int) = all().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
        val worker = PreviewActivity::class.java.getDeclaredField("worker").apply { isAccessible = true }
            .get(activity) as ExecutorService
        fun finishWork() { repeat(2) { AutosaveUiClock.idle(); worker.submit {}.get(15, TimeUnit.SECONDS); AutosaveUiClock.idle() } }
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (System.nanoTime() < deadline) { AutosaveUiClock.idle(); if (condition()) return; Thread.sleep(10) }
            fail("Timed out waiting for the actual draft state")
        }
        await { button(R.string.save_draft).isEnabled && button(R.string.retry_catalog).isEnabled }
        finishWork()
        val summary = activity.findViewById<CurrentDraftSummarySection>(R.id.draft_summary)
        assertNull(summary.findViewById<TextView>(R.id.draft_summary_local_storage))

        button(R.string.save_draft).performClick()
        await { !button(R.string.save_draft).isEnabled && all().filterIsInstance<TextView>()
            .any { it.text.toString() == activity.getString(R.string.draft_saved) } }
        finishWork()
        val store = LocalDraftStore(activity.noBackupFilesDir.toPath().resolve("guest-draft"))
        val old = (store.load() as DraftLoad.Available).draft
        val selections = buildSelections().map { node ->
            if (node.getString("kind") == "model") node.put("catalog_item_version", "2026.10-not-on-this-device")
            LocalSelection.fromJson(node.toString().toByteArray(Charsets.UTF_8))
        }
        val next = store.save(old.version, old.content.withComponents(DraftSelections(selections))) as DraftSave.Saved
        button(R.string.reopen_draft).performClick()
        requireNotNull(ShadowAlertDialog.getLatestAlertDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        await { summary.findViewById<TextView>(R.id.draft_summary_source).text.toString() ==
            activity.getString(R.string.draft_summary_saved, next.draft.version.number.toString()) }
        finishWork()
        val local = requireNotNull(summary.findViewById<TextView>(R.id.draft_summary_local_storage))
        assertEquals(plural(R.plurals.draft_summary_local_some_missing, 1, 1, 2), local.text.toString())
    }
}
