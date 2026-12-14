package ai.pickyour.android.preview

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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

/**
 * Primary-screen sweep at the default font scale. The ten named editors and their
 * linked captions must be shown. The sweep measures shown EditText and CompoundButton
 * controls. PreviewActivityTest checks plain Buttons at large text scale.
 * Simulation on the JVM (Robolectric): it makes no claim about any installed device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AccessibilitySweepActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    private data class Swept(val control: View, val entry: String, val caption: String?)

    @After fun close() {
        if (::controller.isInitialized) controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun everyEditTextAndCompoundButtonHasAnAccessibleNameAtDefaultScale() {
        val screen = openPrimaryScreenAtDefaultScale()
        val violations = screen.filter { it.caption == null }
            .map { "${it.control.javaClass.simpleName} ${it.entry} ${it.caption ?: "-"}" }
        assertTrue("Controls without an accessible name (class entry-name caption-or-dash): " +
            violations.joinToString("; "), violations.isEmpty())
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun everyEditTextAndCompoundButtonKeepsA48dpHeightAtDefaultScale() {
        val screen = openPrimaryScreenAtDefaultScale()
        val threshold = kotlin.math.ceil(48f * activity.resources.displayMetrics.density).toInt()
        val violations = screen.filter { it.control.height < threshold }
            .map { "${it.control.javaClass.simpleName} ${it.entry} ${it.caption ?: "-"} " +
                "${it.control.height}px<${threshold}px" }
        assertTrue("Controls below 48 dp (class entry-or-index caption-or-dash heightPx<thresholdPx): " +
            violations.joinToString("; "), violations.isEmpty())
    }

    /** Builds the primary screen at the default font scale and returns every shown EditText and CompoundButton. */
    private fun openPrimaryScreenAtDefaultScale(): List<Swept> {
        RuntimeEnvironment.setFontScale(1f)
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        awaitPrimaryScreen()
        val root = activity.window.decorView
        measureAndLayout(root)
        val all = views(root)
        val captions = all.filterIsInstance<TextView>().filter { it.isShown }
        val controls = all.filter { (it is EditText || it is CompoundButton) && it.isShown }
        val screen = controls.map { control ->
            val caption = if (control is EditText) captionOf(control, captions) else compoundName(control)
            Swept(control, entryOf(control, controls), caption)
        }
        assertNamedEditorsAreShown(screen)
        return screen
    }

    private fun assertNamedEditorsAreShown(screen: List<Swept>) {
        val expected = listOf(
            R.string.draft_title,
            R.string.workload_region,
            R.string.workload_currency,
            R.string.workload_budget,
            R.string.workload_requests,
            R.string.workload_input_tokens,
            R.string.workload_output_tokens,
            R.string.workload_concurrency,
            R.string.workload_latency,
            R.string.catalog_search,
        ).groupingBy { activity.getString(it) }.eachCount()
        val shown = screen.filter { it.control is EditText }.mapNotNull { it.caption }
            .groupingBy { it }.eachCount()
        val missing = expected.filter { (caption, count) -> (shown[caption] ?: 0) < count }.keys
        assertTrue("Missing shown EditText controls with shown captions: ${missing.joinToString()}", missing.isEmpty())
    }

    private fun views(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }

    private fun awaitPrimaryScreen() {
        val save = activity.getString(R.string.save_draft)
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (views(activity.window.decorView).any { it is Button && it.text.toString() == save && it.isEnabled }) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the primary screen")
    }

    private fun measureAndLayout(root: View) {
        val density = activity.resources.displayMetrics.density
        val width = (320 * density).toInt()
        val height = (640 * density).toInt()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    /** The caption is the non-blank TextView whose labelFor is this EditText's id; typed text is not a name. */
    private fun captionOf(control: View, captions: List<TextView>): String? {
        if (control.id == View.NO_ID) return null
        return captions.firstOrNull { it.labelFor == control.id }?.text?.toString()?.takeIf { it.isNotBlank() }
    }

    /** A CompoundButton is named by its non-blank text, or else its non-blank contentDescription. */
    private fun compoundName(control: View): String? {
        val text = (control as? TextView)?.text?.toString()?.takeIf { it.isNotBlank() }
        return text ?: control.contentDescription?.toString()?.takeIf { it.isNotBlank() }
    }

    /** The resource entry name when the id resolves; otherwise the position among the same class and the hint. */
    private fun entryOf(control: View, peers: List<View>): String {
        if (control.id != View.NO_ID) {
            try {
                return activity.resources.getResourceEntryName(control.id)
            } catch (missing: android.content.res.Resources.NotFoundException) {
                // A generated id has no resource entry; use the position form below.
            }
        }
        val index = peers.filter { it.javaClass == control.javaClass }.indexOf(control)
        val hint = (control as? TextView)?.hint?.toString()?.take(30)?.takeIf { it.isNotBlank() } ?: "-"
        return "#$index:$hint"
    }
}
