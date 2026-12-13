package ai.pickyour.android.preview

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Objective input wording on the form and the draft summary, built from the string resources. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class ObjectiveInputsMissingWordingActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()
    private var destroyed = false
    private val inputLabels = intArrayOf(R.string.workload_region, R.string.workload_currency,
        R.string.workload_classification)

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await {
            button(R.string.save_draft).isEnabled && button(R.string.retry_catalog).isEnabled
        }
        finishWork()
    }
    @After fun close() { if (!destroyed) controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun button(label: Int) = views().filterIsInstance<Button>().single {
        it.text.toString() == activity.getString(label)
    }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single {
            it.text.toString() == activity.getString(label)
        }
        return activity.findViewById(caption.labelFor)
    }
    private fun summary() = activity.findViewById<CurrentDraftSummarySection>(R.id.draft_summary)
    private fun output(id: Int) = summary().findViewById<TextView>(id).text.toString()
    private fun action(id: Int) = summary().findViewById<Button>(id)
    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the objective input UI")
    }
    private fun worker() = PreviewActivity::class.java.getDeclaredField("worker")
        .apply { isAccessible = true }.get(activity) as ExecutorService
    private fun finishWork() {
        repeat(2) { idle(); worker().submit {}.get(15, TimeUnit.SECONDS); idle() }
    }

    private fun formSection(): View = field(R.string.workload_region).parent as View
    private fun answeredText() = activity.getString(R.string.objective_inputs_answered)
    private fun invalidText() = activity.getString(R.string.objective_inputs_invalid)
    private fun missingText(vararg labels: Int): String {
        val names = labels.joinToString(", ") { activity.getString(it) }
        return activity.getString(R.string.objective_inputs_missing, names)
    }
    private fun objectiveStates(): List<String> = listOf(answeredText(), invalidText()) +
        (1..7).map { mask ->
            val subset = inputLabels.filterIndexed { index, _ -> ((mask shr index) and 1) == 1 }
            missingText(*subset.toIntArray())
        }
    private fun assertBothSurfaces(expected: String) {
        val summaryLine = output(R.id.draft_summary_objectives)
        assertEquals("Summary objective line", listOf(expected),
            objectiveStates().filter { it == summaryLine })
        val formLines = views(formSection()).filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals("Form objective guidance", listOf(expected),
            objectiveStates().filter { it in formLines })
    }

    @Test fun unansweredDraftNamesAllThreeMissingInputsOnBothSurfaces() {
        // Literal default-locale wording, independent of the resource; names "incomplete input, not a compatibility failure"
        val expected = "Unanswered required objective inputs: Region, Currency, Data classification. This is incomplete input, not a compatibility failure. Overall build readiness, compatibility and pricing have not been evaluated."
        assertBothSurfaces(expected)
    }

    @Test fun answeringInputsOneAtATimeShrinksTheNamedListOnBothSurfaces() {
        action(R.id.draft_summary_input_action).performClick()
        assertTrue(field(R.string.workload_region).hasFocus())
        field(R.string.workload_region).setText("user-entered region")
        val afterRegion = missingText(R.string.workload_currency, R.string.workload_classification)
        assertBothSurfaces(afterRegion)
        action(R.id.draft_summary_input_action).performClick()
        assertTrue(field(R.string.workload_currency).hasFocus())
        field(R.string.workload_currency).setText("USD")
        assertBothSurfaces(missingText(R.string.workload_classification))
        action(R.id.draft_summary_input_action).performClick()
        assertTrue(dialog().isShowing)
        assertEquals(activity.getString(R.string.workload_classification),
            shadowOf(dialog()).title.toString())
        shadowOf(dialog()).clickOnItem(1)
        assertBothSurfaces(answeredText())
    }

    @Test fun answeredDraftShowsTheAnsweredTextAndNoMissingTextOnBothSurfaces() {
        field(R.string.workload_region).setText("user-entered region")
        field(R.string.workload_currency).setText("USD")
        assertBothSurfaces(missingText(R.string.workload_classification))
        action(R.id.draft_summary_input_action).performClick()
        assertTrue(dialog().isShowing)
        shadowOf(dialog()).clickOnItem(1)
        assertBothSurfaces(answeredText())
    }

    @Test fun invalidInputTakesPrecedenceOverMissingInputsOnBothSurfaces() {
        field(R.string.workload_budget).setText("invalid")
        assertBothSurfaces(invalidText())
    }
}
