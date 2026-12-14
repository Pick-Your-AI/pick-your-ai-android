package ai.pickyour.android.preview

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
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
import java.util.concurrent.TimeUnit

/** English Builder copy for synthetic inputs; this does not establish product readiness. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en +ldltr")
@LooperMode(LooperMode.Mode.PAUSED)
class BuilderObjectiveGuidanceCopyTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (System.nanoTime() < deadline && !button(R.string.save_draft).isEnabled) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(button(R.string.save_draft).isEnabled)
    }

    @After fun close() { controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun button(label: Int) = views().filterIsInstance<Button>()
        .single { it.text.toString() == activity.getString(label) }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(label) }
        return activity.findViewById(caption.labelFor)
    }
    private fun summary() = activity.findViewById<TextView>(R.id.draft_summary_objectives).text.toString()

    @Test fun missingObjectiveCopyNamesRemainingInputsWithoutClaimingCompatibility() {
        val suffix = ". This is incomplete input, not a compatibility failure. " +
            "Overall build readiness, compatibility and pricing have not been evaluated."
        assertEquals("Unanswered required objective inputs: Region, Currency, Data classification$suffix", summary())
        val next = activity.findViewById<Button>(R.id.draft_summary_input_action)
        assertTrue(next.isEnabled)
        next.performClick()
        assertTrue(field(R.string.workload_region).hasFocus())
        field(R.string.workload_region).setText("synthetic region")
        assertEquals("Unanswered required objective inputs: Currency, Data classification$suffix", summary())
        activity.findViewById<Button>(R.id.draft_summary_input_action).performClick()
        assertTrue(field(R.string.workload_currency).hasFocus())
    }
}
