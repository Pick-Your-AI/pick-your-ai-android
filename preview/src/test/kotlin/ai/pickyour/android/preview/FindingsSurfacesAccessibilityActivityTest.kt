package ai.pickyour.android.preview

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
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
import java.util.concurrent.TimeUnit

/** Accessibility attributes of the two findings surfaces.
 *  Simulated Android, not installed-device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class FindingsSurfacesAccessibilityActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.retry_catalog).isEnabled }
    }

    @After fun close() { controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root); if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun button(label: Int) = views().filterIsInstance<Button>()
        .single { it.text.toString() == activity.getString(label) }
    private fun textViewWithText(text: String) = views().filterIsInstance<TextView>()
        .single { it.text.toString() == text }
    private fun idle() = AutosaveUiClock.idle()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the findings surfaces to be visible")
    }

    @Test fun currentCheckStatusIsAPoliteLiveRegion() {
        val status = activity.findViewById<TextView>(R.id.current_draft_check_status)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status.accessibilityLiveRegion)
    }

    @Test fun findingsNoticeIsAPoliteLiveRegion() {
        val notice = textViewWithText(activity.getString(R.string.findings_notice))
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, notice.accessibilityLiveRegion)
    }

    @Test fun currentCheckHeadingIsAnAccessibilityHeading() {
        val heading = textViewWithText(activity.getString(R.string.current_check_heading))
        assertTrue(heading.isAccessibilityHeading)
    }
}
