package ai.pickyour.android.preview

import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.preview.*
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

/** Simulated Activity recreation with an unsupported saved browse state, not device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogBrowseStateResetActivityTest {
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
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }
    private fun button(label: Int) = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(label) }
        assertNotEquals(View.NO_ID, caption.labelFor)
        return activity.findViewById(caption.labelFor)
    }
    private fun adapter() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit UI state")
    }
    private fun resetMessageShown(): Boolean = views().filterIsInstance<TextView>().any {
        it.text.toString().contains(activity.getString(R.string.catalog_state_reset))
    }
    private fun browseBundle(): Bundle {
        val catalog = views().filterIsInstance<CatalogBrowseSection>().single()
        return Bundle().also(catalog::saveState)
    }

    @Test fun unsupportedSavedBrowseStateShowsResetMessageDefaultsAndKeepsPendingInput() {
        val invalidKeys = listOf<Pair<String, Any>>(
            "catalogSort" to "NOT_A_SORT",
            "catalogTier" to "T99",
            "catalogKind" to "NOT_A_KIND",
            "catalogPage" to 99,
        )
        for ((key, value) in invalidKeys) {
            field(R.string.draft_title).setText("pending title")
            val state = Bundle()
            controller.pause().saveInstanceState(state).stop().destroy()
            state.putString("catalogSort", "NAME")
            state.putString("catalogTier", "T1")
            state.putString("catalogKind", "model")
            state.putInt("catalogPage", 2)
            when (value) {
                is String -> state.putString(key, value)
                is Int -> state.putInt(key, value)
                else -> fail("unexpected value type for $key")
            }
            controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
            await { button(R.string.save_draft).isEnabled }
            assertTrue("reset message for $key", resetMessageShown())
            val browse = browseBundle()
            assertEquals("catalogSort for $key", "FIXTURE", browse.getString("catalogSort"))
            assertEquals("catalogPage for $key", 0, browse.getInt("catalogPage"))
            assertNull("catalogTier for $key", browse.getString("catalogTier"))
            assertNull("catalogKind for $key", browse.getString("catalogKind"))
            assertEquals("catalogQuery for $key", "", browse.getString("catalogQuery"))
            assertEquals("pending title", field(R.string.draft_title).text.toString())
            assertTrue(adapter().load() is PreviewDraftLoad.Missing)
        }
    }

    // The search field reapplies the saved query after the sections reset,
    // so the query is kept even on an unsupported state.
    @Test fun unsupportedSavedBrowseStateWithASavedQueryShowsResetMessageDefaultsButTheSearchFieldKeepsTheQuery() {
        val invalidKeys = listOf<Pair<String, Any>>(
            "catalogSort" to "NOT_A_SORT",
            "catalogTier" to "T99",
            "catalogKind" to "NOT_A_KIND",
            "catalogPage" to 99,
        )
        for ((key, value) in invalidKeys) {
            field(R.string.draft_title).setText("pending title")
            val state = Bundle()
            controller.pause().saveInstanceState(state).stop().destroy()
            state.putString("catalogSort", "NAME")
            state.putString("catalogTier", "T1")
            state.putString("catalogKind", "model")
            state.putInt("catalogPage", 2)
            when (value) {
                is String -> state.putString(key, value)
                is Int -> state.putInt(key, value)
                else -> fail("unexpected value type for $key")
            }
            state.putString("catalogQuery", "saved search")
            controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
            await { button(R.string.save_draft).isEnabled }
            assertTrue("reset message for $key", resetMessageShown())
            val browse = browseBundle()
            assertEquals("catalogSort for $key", "FIXTURE", browse.getString("catalogSort"))
            assertEquals("catalogPage for $key", 0, browse.getInt("catalogPage"))
            assertNull("catalogTier for $key", browse.getString("catalogTier"))
            assertNull("catalogKind for $key", browse.getString("catalogKind"))
            assertEquals("catalogQuery for $key", "saved search", browse.getString("catalogQuery"))
            assertEquals("catalogQuery field for $key", "saved search", field(R.string.catalog_search).text.toString())
            assertEquals("pending title", field(R.string.draft_title).text.toString())
            assertTrue(adapter().load() is PreviewDraftLoad.Missing)
        }
    }

    @Test fun overlongSavedQueryResetsBrowseChoicesAndRestoresTruncatedSearch() {
        val state = Bundle()
        controller.pause().saveInstanceState(state).stop().destroy()
        state.putString("catalogSort", "NAME")
        state.putString("catalogTier", "T1")
        state.putString("catalogKind", "model")
        state.putInt("catalogPage", 2)
        val query = "x".repeat(PreviewCatalogQuery.MAX_LENGTH + 1)
        state.putString("catalogQuery", query)
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
        await { button(R.string.save_draft).isEnabled }
        assertTrue(resetMessageShown())
        val browse = browseBundle()
        assertEquals("FIXTURE", browse.getString("catalogSort"))
        assertEquals(0, browse.getInt("catalogPage"))
        assertNull(browse.getString("catalogTier"))
        assertNull(browse.getString("catalogKind"))
        assertEquals(query.take(PreviewCatalogQuery.MAX_LENGTH), browse.getString("catalogQuery"))
        assertEquals(query.take(PreviewCatalogQuery.MAX_LENGTH), field(R.string.catalog_search).text.toString())
    }

    @Test fun supportedSavedBrowseStateShowsNoResetMessageAndRestoresChoices() {
        val state = Bundle()
        controller.pause().saveInstanceState(state).stop().destroy()
        state.putString("catalogSort", "NAME")
        state.putString("catalogTier", "T1")
        state.putString("catalogKind", "model")
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
        await { button(R.string.save_draft).isEnabled }
        assertFalse(resetMessageShown())
        val browse = browseBundle()
        assertEquals("NAME", browse.getString("catalogSort"))
        assertEquals("T1", browse.getString("catalogTier"))
        assertEquals("model", browse.getString("catalogKind"))
    }
}