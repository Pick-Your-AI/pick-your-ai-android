package ai.pickyour.android.preview

import android.os.Bundle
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Simulated Activity at each baseline window width on the JVM; no live-resize or installed-device claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class PreviewWindowWidthInputTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled }
    }
    @After fun close() { controller.pause().stop().destroy() }

    @Test @Config(qualifiers = "w320dp-h480dp") fun pendingInputSurvivesRecreationAtWidth320Dp() = assertPendingInputSurvivesRecreation(320)
    @Test @Config(qualifiers = "w599dp-h480dp") fun pendingInputSurvivesRecreationAtWidth599Dp() = assertPendingInputSurvivesRecreation(599)
    @Test @Config(qualifiers = "w600dp-h480dp") fun pendingInputSurvivesRecreationAtWidth600Dp() = assertPendingInputSurvivesRecreation(600)
    @Test @Config(qualifiers = "w839dp-h480dp") fun pendingInputSurvivesRecreationAtWidth839Dp() = assertPendingInputSurvivesRecreation(839)
    @Test @Config(qualifiers = "w840dp-h480dp") fun pendingInputSurvivesRecreationAtWidth840Dp() = assertPendingInputSurvivesRecreation(840)
    @Test @Config(qualifiers = "w1199dp-h480dp") fun pendingInputSurvivesRecreationAtWidth1199Dp() = assertPendingInputSurvivesRecreation(1199)
    @Test @Config(qualifiers = "w1200dp-h480dp") fun pendingInputSurvivesRecreationAtWidth1200Dp() = assertPendingInputSurvivesRecreation(1200)
    @Test @Config(qualifiers = "w1599dp-h480dp") fun pendingInputSurvivesRecreationAtWidth1599Dp() = assertPendingInputSurvivesRecreation(1599)
    @Test @Config(qualifiers = "w1600dp-h480dp") fun pendingInputSurvivesRecreationAtWidth1600Dp() = assertPendingInputSurvivesRecreation(1600)

    private fun assertPendingInputSurvivesRecreation(width: Int) {
        assertEquals("The qualifier did not apply the width typed beside it", width,
            activity.resources.configuration.screenWidthDp)
        field(R.string.draft_title).setText("baseline")
        save()
        val baseline = loaded().baselineIdentity
        val savedContext = loaded().contextInput
        AutosaveUiClock.pause()
        field(R.string.draft_title).setText("pending title")
        field(R.string.context_objective).setText("pending objective")
        recreate()
        assertEquals("pending title", field(R.string.draft_title).text.toString())
        assertEquals("pending objective", field(R.string.context_objective).text.toString())
        assertEquals(baseline, loaded().baselineIdentity)
        assertEquals("baseline", loaded().fields.title)
        assertNull("no selection is made, so the stored fields carry none (selectedVersion and catalogHash are then null by the invariant of PreviewDraftFields)", loaded().fields.selectedId)
        assertEquals(savedContext, loaded().contextInput)
    }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }
    private fun button(label: Int): Button = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(label) }
        assertNotEquals(View.NO_ID, caption.labelFor)
        return activity.findViewById(caption.labelFor)
    }
    private fun hasText(resource: Int) = views().filterIsInstance<TextView>().any { it.text.toString() == activity.getString(resource) }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            AutosaveUiClock.idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit UI state")
    }
    private fun save() {
        assertTrue(button(R.string.save_draft).isEnabled)
        button(R.string.save_draft).performClick()
        await { hasText(R.string.draft_saved) && !button(R.string.save_draft).isEnabled }
    }
    private fun recreate() {
        val state = Bundle()
        controller.pause().saveInstanceState(state).stop().destroy()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
    }
    private fun adapter() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    private fun loaded() = (readDraftAfterOwnedWork(activity, ::adapter) as PreviewDraftLoad.Available).record
}
