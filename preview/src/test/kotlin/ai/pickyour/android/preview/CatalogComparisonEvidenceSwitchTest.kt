package ai.pickyour.android.preview

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import ai.pickyour.core.preview.PreviewCatalogBrowser
import ai.pickyour.core.preview.PreviewCatalogComparison
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** Synthetic offline values; this does not validate external evidence or an installed device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogComparisonEvidenceSwitchTest {
    @Test fun switchingValuesKeepsEachVersionsEvidenceAndConditions() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val json = JSONObject(activity.assets.open("catalog.json").bufferedReader().use { it.readText() })
        val items = json.getJSONArray("items")
        val first = (0 until items.length()).map(items::getJSONObject).single { it.getString("kind") == "compute_profile" }
        val second = JSONObject(first.toString()).put("version", "successor")
        first.getJSONObject("spec").put("region", "fictional-region-one")
        second.getJSONObject("spec").put("region", "fictional-region-two")
        first.getJSONArray("provenance").getJSONObject(0).put("notes", "fictional evidence one")
        second.getJSONArray("provenance").getJSONObject(0).put("notes", "fictional evidence two")
        items.put(second)
        val catalog = requireNotNull(PreviewCatalogBrowser.read(json.toString().toByteArray()))
        val pair = catalog.items.filter { it.id == first.getString("id") }.map { requireNotNull(catalog.details(it, catalog.hash)) }
        assertEquals(2, pair.size)
        val viewer = CatalogComparisonBrowser(activity, PreviewCatalogComparison(pair[0], pair[1]), null, false, { true }, {})
        fun idle() = shadowOf(Looper.getMainLooper()).idle()
        fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup)
            (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()
        fun root() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog()).window!!.decorView
        fun text() = views(root()).filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }
        fun click(label: String) { views(root()).filterIsInstance<Button>().single { it.text.toString() == label }.performClick(); idle() }
        try {
            viewer.show(); idle()
            click(activity.getString(R.string.catalog_compare_inspect_value, 1, "cpu_cores"))
            assertTrue(text().contains("fictional evidence one")); assertTrue(text().contains("fictional-region-one"))
            assertFalse(text().contains("fictional evidence two")); assertFalse(text().contains("fictional-region-two"))
            click(activity.getString(R.string.catalog_compare_other_value, 2))
            assertTrue(text().contains("fictional evidence two")); assertTrue(text().contains("fictional-region-two"))
            assertFalse(text().contains("fictional evidence one")); assertFalse(text().contains("fictional-region-one"))
            click(activity.getString(R.string.catalog_compare_other_value, 1))
            assertTrue(text().contains("fictional evidence one")); assertTrue(text().contains("fictional-region-one"))
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { viewer.retire(); controller.pause().stop().destroy() }
    }
}
