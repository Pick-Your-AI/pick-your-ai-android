package ai.pickyour.android.preview

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.preview.PreviewCatalogBrowser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** Synthetic snapshot replacement in the existing preview, not a remote cache or device test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogStaleSearchActivityTest {
    private val controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
    private val activity get() = controller.get()

    @After fun close() { controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) addAll(views(root.getChildAt(i)))
    }
    private fun button(id: Int) = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(id) }
    private fun rows() = views().filterIsInstance<Button>().filter { it.text.toString().startsWith("Open FICTIONAL") }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for catalog state")
    }

    @Test fun removedSnapshotItemDoesNotReturnThroughNavigationOrSearch() {
        await { button(R.string.catalog_next).isEnabled }
        val label = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(R.string.catalog_search) }
        val search = activity.findViewById<EditText>(label.labelFor)
        search.setText("cat.model.fixture")
        await { rows().size == 1 && rows().single().isEnabled &&
            views().filterIsInstance<TextView>().none { it.text.toString() == activity.getString(R.string.draft_loading) } }
        val oldRow = rows().single()
        val beforeControl = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(oldRow.performClick())
        val controlDialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertNotSame(beforeControl, controlDialog)
        assertTrue(controlDialog.isShowing)
        controlDialog.dismiss()
        val catalog = views().filterIsInstance<CatalogBrowseSection>().single()
        val document = activity.assets.open("catalog.json").bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        val items = document.getJSONArray("items")
        val index = (0 until items.length()).single { items.getJSONObject(it).getString("id") == "cat.model.fixture" }
        items.remove(index)
        document.put("revision", document.getInt("revision") + 1)
        val replacement = requireNotNull(PreviewCatalogBrowser.read(document.toString().toByteArray(Charsets.UTF_8)))
        catalog.show(replacement)
        await { rows().isEmpty() }
        assertTrue(views().filterIsInstance<TextView>().any { it.text.toString().contains(activity.getString(R.string.catalog_search_empty)) })
        val previousDialog = ShadowAlertDialog.getLatestAlertDialog()
        oldRow.performClick()
        assertSame(previousDialog, ShadowAlertDialog.getLatestAlertDialog())

        search.setText("")
        await { button(R.string.catalog_next).isEnabled }
        button(R.string.catalog_next).performClick()
        button(R.string.catalog_previous).performClick()
        search.setText("cat.model.fixture")
        await { rows().isEmpty() }
        assertTrue(views().filterIsInstance<TextView>().any { it.text.toString().contains(activity.getString(R.string.catalog_search_empty)) })
    }
}
