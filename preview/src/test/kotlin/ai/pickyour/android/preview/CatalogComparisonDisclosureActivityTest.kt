package ai.pickyour.android.preview

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.preview.PreviewCatalogBrowser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** The disclosure shown above a comparison; no installed-device or source verification claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogComparisonDisclosureActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled && button(R.string.catalog_next).isEnabled }
        field(R.string.draft_title).setText("comparison disclosure")
        button(R.string.save_draft).performClick()
        await { !button(R.string.save_draft).isEnabled && views().filterIsInstance<TextView>()
            .any { it.text.toString() == activity.getString(R.string.draft_saved) } }
        AutosaveUiClock.pause()
    }

    @After fun close() { controller.pause().stop().destroy() }

    @Test fun comparisonDisclosesRecordedConditionsOnASameKindPair() {
        pinSameKindPair()
        openComparison()
        assertTrue("Every comparison must carry the recorded conditions disclosure",
            conditionsText() in texts())
        assertFalse("A same-kind comparison must not claim that the kinds differ",
            differentKindsText() in texts())
    }

    @Test fun comparisonDisclosesTheDifferentKindsNoteAcrossKinds() {
        pinCrossKindPair()
        openComparison()
        assertTrue("A cross-kind comparison must state that matching names stay unequivalent",
            differentKindsText() in texts())
    }

    private fun pinSameKindPair() {
        val root = document()
        val items = root.getJSONArray("items")
        val model = (0 until items.length()).map { items.getJSONObject(it) }
            .single { it.getString("kind") == "model" }
        val successor = JSONObject(model.toString()).put("version", "successor")
        items.put(successor)
        showCatalog(root)
        field(R.string.catalog_search).setText(model.getString("id"))
        await { samples().size == 2 }
        samples().toList().forEach { sample ->
            sample.performClick(); idle()
            val parent = dialog()
            button(R.string.catalog_compare_add, parent.window!!.decorView).performClick(); idle()
            assertFalse(parent.isShowing)
        }
    }

    private fun pinCrossKindPair() {
        pinKind("model")
        pinKind("model_provider")
    }

    private fun pinKind(kind: String) {
        field(R.string.catalog_search).setText("cat.$kind.fixture")
        await { samples().size == 1 }
        samples().single().performClick(); idle()
        val parent = dialog()
        button(R.string.catalog_compare_add, parent.window!!.decorView).performClick(); idle()
        assertFalse(parent.isShowing)
    }

    private fun document() = activity.assets.open("catalog.json")
        .bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
    private fun showCatalog(root: JSONObject) = showCatalog(requireNotNull(
        PreviewCatalogBrowser.read(root.toString().toByteArray(Charsets.UTF_8))))
    private fun showCatalog(browser: PreviewCatalogBrowser): PreviewCatalogBrowser {
        views().filterIsInstance<CatalogBrowseSection>().single().show(browser)
        views().filterIsInstance<CatalogComparisonSection>().single().show(browser)
        return browser
    }
    private fun openComparison(): AlertDialog {
        assertTrue("Two pinned components must open the comparison",
            button(R.string.catalog_compare_open).isEnabled)
        button(R.string.catalog_compare_open).performClick(); idle()
        return dialog().also { assertTrue(it.isShowing) }
    }
    private fun conditionsText() = activity.getString(R.string.catalog_compare_conditions)
    private fun differentKindsText() = activity.getString(R.string.catalog_compare_different_kinds)
    private fun texts() = views(dialog().window!!.decorView)
        .filterIsInstance<TextView>().map { it.text.toString() }
    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    private fun samples() = views().filterIsInstance<CatalogBrowseSection>().single().let(::views)
        .filterIsInstance<Button>().filter { it.text.toString().contains("FICTIONAL") }
    private fun button(label: Int, root: View = activity.window.decorView) =
        buttonText(activity.getString(label), root)
    private fun buttonText(label: String, root: View = activity.window.decorView) =
        views(root).filterIsInstance<Button>().single { it.text.toString() == label }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>()
            .single { it.text.toString() == activity.getString(label) }
        return activity.findViewById(caption.labelFor)
    }
    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun idle() = AutosaveUiClock.idle()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the actual preview controls")
    }
}
