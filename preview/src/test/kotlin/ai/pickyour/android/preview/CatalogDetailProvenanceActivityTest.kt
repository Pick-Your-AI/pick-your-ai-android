package ai.pickyour.android.preview

import android.app.AlertDialog
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.preview.PreviewCatalogBrowser
import ai.pickyour.core.preview.PreviewCatalogPinResolver
import ai.pickyour.core.preview.PreviewDraftLibrary
import ai.pickyour.core.preview.PreviewDraftLoad
import ai.pickyour.core.cache.ArtifactHash
import ai.pickyour.core.cache.CacheInstall
import ai.pickyour.core.cache.CacheRead
import ai.pickyour.core.cache.CacheRetentionLimits
import ai.pickyour.core.cache.VerifiedArtifactCache
import ai.pickyour.core.navigation.ExternalLinkPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Actual recorded-detail controls in a simulated Activity, with no source or installed-device claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogDetailProvenanceActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled && button(R.string.catalog_next).isEnabled }
        assertTrue(adapter().load() is PreviewDraftLoad.Missing)
    }

    @After fun close() { controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun button(label: Int, root: View = activity.window.decorView) =
        views(root).filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(label) }
        return activity.findViewById(caption.labelFor)
    }
    private fun samples() = views().filterIsInstance<CatalogBrowseSection>().single().let(::views)
        .filterIsInstance<Button>().filter { it.text.toString().contains("FICTIONAL") }
    private fun adapter() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    private fun loaded() = (readDraftAfterOwnedWork(activity, ::adapter) as PreviewDraftLoad.Available).record
    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    private fun rows(window: AlertDialog = dialog()) =
        (0 until window.listView.adapter.count).map { window.listView.adapter.getItem(it).toString() }
    private fun click(which: Int, window: AlertDialog = dialog()) { window.getButton(which).performClick(); idle() }
    private fun choose(index: Int, window: AlertDialog = dialog()) { shadowOf(window).clickOnItem(index); idle() }
    private fun message(window: AlertDialog = dialog()) = shadowOf(window).message.toString()
    private fun idle() = AutosaveUiClock.idle()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit UI state")
    }
    private fun document() = activity.assets.open("catalog.json").bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
    private fun item(root: JSONObject, kind: String = "model"): JSONObject {
        val items = root.getJSONArray("items")
        return (0 until items.length()).map { items.getJSONObject(it) }.single { it.getString("kind") == kind }
    }
    private fun showCatalog(root: JSONObject): PreviewCatalogBrowser {
        val browser = requireNotNull(PreviewCatalogBrowser.read(root.toString().toByteArray(Charsets.UTF_8)))
        views().filterIsInstance<CatalogBrowseSection>().single().show(browser)
        views().filterIsInstance<CatalogComparisonSection>().single().show(browser)
        return browser
    }
    private fun openActualDetail(kind: String = "model"): AlertDialog {
        field(R.string.catalog_search).setText("cat.$kind.fixture")
        await { samples().size == 1 }
        samples().single().performClick()
        return dialog()
    }
    private fun openActualBrowser(kind: String = "model"): AlertDialog {
        val parent = openActualDetail(kind)
        button(R.string.catalog_detail_browser_open, parent.window!!.decorView).performClick(); idle()
        assertFalse(parent.isShowing)
        return dialog()
    }
    private fun state() = Bundle().also { controller.saveInstanceState(it) }
    private fun assertDraftState(before: Bundle, includeTray: Boolean = true) {
        val after = state()
        val keys = listOf("title", "objective", "contextInput", "selectedId", "selectedVersion", "selectedCatalogHash",
            "draftId", "draftBaseline", "pendingDeleteId", "selectionResolved", "contextInputsPresent", "workloadInputsPresent",
            "workload.rejectedEdit", "workload.classification", "catalogQuery", "catalogTier", "catalogKind",
            "catalogSort", "catalogPage", "catalogSnapshot") + (0..7).map { "workload.$it" } +
            if (includeTray) listOf("comparisonIds", "comparisonVersions", "comparisonHashes", "comparisonDifferencesOnly") else emptyList()
        @Suppress("DEPRECATION")
        keys.forEach { assertEquals(it, before.get(it), after.get(it)) }
    }
    private fun save() {
        button(R.string.save_draft).performClick()
        await { !button(R.string.save_draft).isEnabled && views().filterIsInstance<TextView>()
            .any { it.text.toString() == activity.getString(R.string.draft_saved) } }
    }
    private fun recreate(saved: Bundle = state()) {
        controller.pause().stop().destroy()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(saved).start().resume().visible()
        await { button(R.string.retry_catalog).isEnabled && samples().isNotEmpty() && button(R.string.reopen_draft).isEnabled }
    }
    private fun inspectField(name: String) {
        while (dialog().getButton(AlertDialog.BUTTON_NEUTRAL).visibility == View.VISIBLE) click(AlertDialog.BUTTON_NEUTRAL)
        repeat(100) {
            val index = rows().indexOfFirst { it.startsWith("$name\n") }
            if (index >= 0) {
                choose(index)
                assertEquals(name, shadowOf(dialog()).title.toString())
                return
            }
            assertEquals("Requested field must be reachable", View.VISIBLE, dialog().getButton(AlertDialog.BUTTON_POSITIVE).visibility)
            click(AlertDialog.BUTTON_POSITIVE)
        }
        fail("Field was not reachable through the actual page controls: $name")
    }
    private fun literal() = message().split("\n\n")[1]
    private fun completeValue(): String {
        val value = StringBuilder()
        var parts = 0
        while (true) {
            val part = literal()
            assertFalse(part.contains("[truncated]"))
            value.append(JSONObject("{\"value\":$part}").getString("value"))
            parts++
            assertTrue("Bounded fixture value must finish", parts < 100)
            if (dialog().getButton(AlertDialog.BUTTON_POSITIVE).visibility != View.VISIBLE) break
            click(AlertDialog.BUTTON_POSITIVE)
        }
        return value.toString()
    }
    private fun exactDetail(browser: PreviewCatalogBrowser, kind: String = "model") =
        requireNotNull(browser.details(browser.items.single { it.kind == kind }, browser.hash))
    private fun addPin(kind: String = "model") {
        val parent = openActualDetail(kind)
        button(R.string.catalog_compare_add, parent.window!!.decorView).performClick()
        await { !parent.isShowing }
    }
    private fun openPin(index: Int = 1, expected: Int = R.string.catalog_pin_captured): AlertDialog {
        views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(R.string.catalog_pin_inspect, index) }.performClick()
        await { dialog().isShowing && message().contains(activity.getString(expected)) }
        return dialog()
    }
    private fun bytes(root: JSONObject) = root.toString().toByteArray(Charsets.UTF_8)
    private fun hash(bytes: ByteArray) = ArtifactHash(MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun cacheRoot() = activity.noBackupFilesDir.toPath().resolve(CatalogRetainedSnapshots.DIRECTORY)
    private fun cache(): VerifiedArtifactCache {
        Files.createDirectories(cacheRoot())
        return VerifiedArtifactCache(cacheRoot(), PreviewCatalogPinResolver.MAX_BYTES, CacheRetentionLimits(16, 16_777_216))
    }
    private fun install(cache: VerifiedArtifactCache, payload: ByteArray) =
        assertEquals(CacheInstall.Activated(hash(payload)), cache.install(hash(payload), payload.inputStream()))
    @Test fun retainedAndCurrentDetailsKeepTheirOwnRecordedProvenance() {
        val older = document().put("revision", 3)
        item(older).getJSONArray("provenance").getJSONObject(0)
            .put("notes", "earlier saved catalogue evidence")
            .put("checked_at", "2024-01-02T00:00:00Z")
        showCatalog(older)
        addPin()
        val newer = document().put("revision", 4)
        item(newer).getJSONArray("provenance").getJSONObject(0)
            .put("notes", "current displayed evidence")
            .put("checked_at", "2025-02-03T00:00:00Z")
        showCatalog(newer)
        val cache = cache()
        install(cache, bytes(older)); install(cache, bytes(newer))

        openActualBrowser()
        inspectField("catalog_item.provenance[0].notes")
        assertEquals("current displayed evidence", completeValue())
        click(AlertDialog.BUTTON_NEGATIVE)
        inspectField("catalog_item.provenance[0].checked_at")
        assertEquals("2025-02-03T00:00:00Z", completeValue())
        click(AlertDialog.BUTTON_NEGATIVE)
        val currentFields = dialog()
        click(AlertDialog.BUTTON_NEGATIVE, currentFields)
        assertFalse(currentFields.isShowing)

        val retained = openPin(expected = R.string.catalog_pin_retained)
        button(R.string.catalog_detail_browser_open, retained.window!!.decorView).performClick(); idle()
        inspectField("catalog_item.provenance[0].notes")
        assertEquals("earlier saved catalogue evidence", completeValue())
        click(AlertDialog.BUTTON_NEGATIVE)
        inspectField("catalog_item.provenance[0].checked_at")
        assertEquals("2024-01-02T00:00:00Z", completeValue())
        assertEquals(hash(bytes(newer)), (cache.active() as CacheRead.Available).hash)
        assertNull(shadowOf(activity).nextStartedActivity)
    }
}
