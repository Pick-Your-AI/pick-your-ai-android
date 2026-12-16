package ai.pickyour.android.preview

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import ai.pickyour.core.preview.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Android #104 (partial): simulated Activity checks that browsing discloses the exact on-device snapshot and its
 * local coverage, and keeps an unloaded catalog distinct from missing kinds. Not device or network evidence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-rUS")
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogLocalSnapshotActivityTest {
    private lateinit var controller: ActivityController<out Activity>
    private var section: CatalogBrowseSection? = null
    private val activity get() = controller.get()

    @After fun close() {
        section?.close()
        if (::controller.isInitialized) controller.pause().stop().destroy()
    }

    private fun bundled() = RuntimeEnvironment.getApplication().assets.open("catalog.json").use { it.readBytes() }
    private fun partial(): ByteArray {
        val root = JSONObject(String(bundled()))
        val items = root.getJSONArray("items")
        val kept = JSONArray()
        for (index in 0 until items.length()) items.getJSONObject(index).takeIf {
            it.getString("kind") !in setOf("model", "workload")
        }?.let(kept::put)
        return root.put("items", kept).put("id", "catalog.partial.1").put("revision", 7).toString().toByteArray()
    }
    private fun views(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun standalone(): CatalogBrowseSection {
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        return CatalogBrowseSection(activity, null) { _, _ -> fail("Disclosure must not select a row") }
            .also { section = it; activity.setContentView(it) }
    }
    /** The disclosure is appended after every pre-existing control so their positions are unchanged. */
    private fun disclosure(value: CatalogBrowseSection) = (value.getChildAt(7) as TextView).text.toString()
    private fun status(value: CatalogBrowseSection) = (value.getChildAt(3) as TextView).text.toString()
    private fun coverage(items: Int, kinds: Int) =
        activity.resources.getQuantityString(R.plurals.catalog_local_coverage, items, items, kinds, 29)
    private fun identity(id: String, revision: String, captured: String) =
        activity.getString(R.string.catalog_local_snapshot, id, revision, captured)
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit UI state")
    }

    @Test fun unloadedCatalogIsUnknownNotEmptyAndLoadedSnapshotDisclosesExactIdentity() {
        val browse = standalone()
        assertEquals(8, browse.childCount)
        assertEquals(activity.getString(R.string.catalog_local_unavailable), disclosure(browse))
        assertEquals(activity.getString(R.string.catalog_browse_waiting), status(browse))

        val catalog = requireNotNull(PreviewCatalogBrowser.read(bundled()))
        browse.show(catalog)
        assertEquals(listOf(identity("catalog.fixture.1", "1", "2026-10-16T09:00:00Z"), coverage(29, 29))
            .joinToString("\n"), disclosure(browse))

        // Losing the catalog returns to an unknown state; it never reports zero items.
        browse.unavailable()
        assertEquals(activity.getString(R.string.catalog_local_unavailable), disclosure(browse))
        assertFalse(disclosure(browse).contains("0 items"))
    }

    @Test fun partialSnapshotAnnouncesMissingKindCoverageWithTheEmptyResultStatus() {
        val browse = standalone()
        val catalog = requireNotNull(PreviewCatalogBrowser.read(partial()))
        browse.show(catalog)
        val missing = activity.resources.getQuantityString(R.plurals.catalog_local_missing_kinds, 2, 2)
        val snapshotLevel = listOf(identity("catalog.partial.1", "7", "2026-10-16T09:00:00Z"), coverage(27, 27), missing)
            .joinToString("\n")
        assertEquals(snapshotLevel, disclosure(browse))
        val kindNote = activity.getString(R.string.catalog_local_kind_missing, "model")

        // The per-kind note is part of the polite live-region status, directly after the result it qualifies.
        assertTrue(browse.browseKind("model"))
        val statusView = browse.getChildAt(3) as TextView
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, statusView.accessibilityLiveRegion)
        assertEquals(listOf(activity.getString(R.string.catalog_no_matches), kindNote).joinToString("\n"), status(browse))
        assertEquals(snapshotLevel, disclosure(browse))

        // A covered kind removes the note from the status while the snapshot-level disclosure stays.
        assertTrue(browse.browseKind("inference_engine"))
        assertFalse(status(browse).contains(kindNote))
        assertFalse(disclosure(browse).contains(kindNote))
        assertEquals(snapshotLevel, disclosure(browse))
    }

    @Test fun manuallyConstructedRowsSayTheirIdentityIsUnknown() {
        val browse = standalone()
        val item = PreviewCatalogItem("fictional-model", "FICTIONAL model", "model", "1.0", "T1")
        browse.show(PreviewCatalogBrowser("c".repeat(64), listOf(item)))
        val text = disclosure(browse)
        assertTrue(text.startsWith(activity.getString(R.string.catalog_local_unrecorded)))
        assertTrue(text.contains(coverage(1, 1)))
    }

    @Test fun previewActivityDisclosesTheBundledOnDeviceSnapshotAfterLoading() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        val expected = listOf(identity("catalog.fixture.1", "1", "2026-10-16T09:00:00Z"), coverage(29, 29))
            .joinToString("\n")
        await { views(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == expected } }
        val browse = views(activity.window.decorView).filterIsInstance<CatalogBrowseSection>().single()
        assertEquals(expected, disclosure(browse))
        assertTrue(views(browse).filterIsInstance<Button>().any { it.text.toString().startsWith("Open FICTIONAL") })
    }
}
