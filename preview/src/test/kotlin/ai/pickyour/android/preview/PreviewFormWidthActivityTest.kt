package ai.pickyour.android.preview

import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import ai.pickyour.core.preview.PreviewDraftLibrary
import ai.pickyour.core.preview.PreviewDraftLoad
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
import org.robolectric.annotation.LooperMode

/**
 * The preview form's width at the accepted baseline's width-class boundaries, simulated on the JVM.
 * Compact and medium windows fill the protected viewport; expanded and wider windows stop the form
 * at 840 dp and centre it. No live-resize, emulator or installed-device claim.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class PreviewFormWidthActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled }
    }

    @After fun close() { controller.pause().stop().destroy() }

    @Test @Config(qualifiers = "w320dp-h480dp")
    fun compactWindowAt320DpFillsTheViewport() = assertFormRow(320, 480, Rect(), 320, 0)

    @Test @Config(qualifiers = "w600dp-h900dp")
    fun mediumWindowAt600DpFillsTheViewport() = assertFormRow(600, 900, Rect(), 600, 0)

    @Test @Config(qualifiers = "w839dp-h900dp")
    fun mediumWindowAt839DpFillsTheViewport() = assertFormRow(839, 900, Rect(), 839, 0)

    @Test @Config(qualifiers = "w840dp-h900dp")
    fun expandedWindowAt840DpReachesTheWidestForm() = assertFormRow(840, 900, Rect(), 840, 0)

    @Test @Config(qualifiers = "w1200dp-h900dp")
    fun expandedWindowAt1200DpCentresTheWidestForm() = assertFormRow(1200, 900, Rect(), 840, 180)

    @Test @Config(qualifiers = "w1600dp-h900dp")
    fun extraLargeWindowAt1600DpCentresTheWidestForm() = assertFormRow(1600, 900, Rect(), 840, 380)

    @Test @Config(qualifiers = "w900dp-h480dp")
    fun sideInsetNarrowerThanTheWidestFormFillsTheProtectedViewport() =
        // A landscape navigation bar leaves 820 dp, so the form fills that and starts at the inset.
        assertFormRow(900, 480, Rect(0, 24, 80, 0), 820, 0)

    @Test @Config(qualifiers = "w1600dp-h900dp")
    fun sideInsetAtExtraLargeWidthCentresInsideTheProtectedViewport() =
        // 1600 - 48 = 1552 dp remain; (1552 - 840) / 2 = 356 dp sit on each side of the form.
        assertFormRow(1600, 900, Rect(48, 24, 0, 0), 840, 48 + 356)

    @Test @Config(qualifiers = "w1200dp-h900dp")
    fun rightToLeftLayoutCentresTheWidestFormSymmetrically() =
        assertFormRow(1200, 900, Rect(), 840, 180, View.LAYOUT_DIRECTION_RTL)

    @Test @Config(qualifiers = "w1200dp-h900dp-xhdpi")
    fun doubleDensityStopsTheFormAt840DpNot840Px() = assertFormRow(1200, 900, Rect(), 840, 180)

    @Test @Config(qualifiers = "w600dp-h900dp")
    fun resizingBetweenMediumAndExpandedKeepsPendingInputAndAdaptsTheForm() {
        field(R.string.draft_title).setText("baseline")
        save()
        val baseline = loaded().baselineIdentity
        AutosaveUiClock.pause()
        field(R.string.draft_title).setText("pending title")
        field(R.string.context_objective).setText("pending objective")

        RuntimeEnvironment.setQualifiers("w1200dp-h900dp")
        recreate()
        assertEquals(1200, activity.resources.configuration.screenWidthDp)
        assertPendingInputAndBaseline(baseline)
        assertLaidOutForm(1200, 900, Rect(), 840, 180)

        RuntimeEnvironment.setQualifiers("w600dp-h900dp")
        recreate()
        assertEquals(600, activity.resources.configuration.screenWidthDp)
        assertPendingInputAndBaseline(baseline)
        assertLaidOutForm(600, 900, Rect(), 600, 0)
    }

    @Test fun widthSpecClampsOnlyOffersWiderThanTheWidestForm() {
        val exactly = View.MeasureSpec.EXACTLY
        val atMost = View.MeasureSpec.AT_MOST
        fun spec(size: Int, mode: Int) = View.MeasureSpec.makeMeasureSpec(size, mode)
        assertEquals(840, previewFormMaxWidthPx(1f))
        assertEquals(1680, previewFormMaxWidthPx(2f))
        assertEquals("840 x 2.625 = 2205 px", 2205, previewFormMaxWidthPx(2.625f))
        assertEquals(spec(840, exactly), previewFormWidthSpec(spec(2000, exactly), 1f))
        assertEquals(spec(840, atMost), previewFormWidthSpec(spec(2000, atMost), 1f))
        assertEquals(spec(840, exactly), previewFormWidthSpec(spec(840, exactly), 1f))
        assertEquals(spec(839, exactly), previewFormWidthSpec(spec(839, exactly), 1f))
        assertEquals(spec(500, atMost), previewFormWidthSpec(spec(500, atMost), 1f))
        assertEquals(spec(840, atMost), previewFormWidthSpec(spec(0, View.MeasureSpec.UNSPECIFIED), 1f))
        assertEquals(spec(1680, exactly), previewFormWidthSpec(spec(2400, exactly), 2f))
    }

    private fun assertFormRow(widthDp: Int, heightDp: Int, insetsDp: Rect, formDp: Int, leftDp: Int,
                              direction: Int = View.LAYOUT_DIRECTION_LTR) {
        assertEquals("The qualifier did not apply the width typed beside it", widthDp,
            activity.resources.configuration.screenWidthDp)
        val title = field(R.string.draft_title)
        title.setText("Pending width title")
        assertTrue(title.requestFocus())
        title.setSelection(2, 9)
        assertLaidOutForm(widthDp, heightDp, insetsDp, formDp, leftDp, direction)
        // Width is layout only: the pending text and its selection are untouched.
        assertEquals("Pending width title", field(R.string.draft_title).text.toString())
        assertEquals(2, title.selectionStart)
        assertEquals(9, title.selectionEnd)
        assertTrue(button(R.string.save_draft).isEnabled)
    }

    private fun assertLaidOutForm(widthDp: Int, heightDp: Int, insetsDp: Rect, formDp: Int, leftDp: Int,
                                  direction: Int = View.LAYOUT_DIRECTION_LTR) {
        val density = activity.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density + 0.5f).toInt()
        val viewport = viewport()
        val content = viewport.getChildAt(0)
        val controls = listOf<View>(button(R.string.save_draft), field(R.string.draft_title))
        // Isolate the Activity's scroll tree from the simulated DecorView's fixed display,
        // as the other window-size tests do. Its own inset listener and child layout still run.
        val host = viewport.parent as ViewGroup
        val hostIndex = host.indexOfChild(viewport)
        val hostParams = viewport.layoutParams
        host.removeView(viewport)
        viewport.layoutDirection = direction
        val insets = Rect(px(insetsDp.left), px(insetsDp.top), px(insetsDp.right), px(insetsDp.bottom))
        viewport.dispatchApplyWindowInsets(windowInsets(insets))
        val width = px(widthDp)
        val height = px(heightDp)
        viewport.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        viewport.layout(0, 0, width, height)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Window insets stay on the viewport", insets,
            Rect(viewport.paddingLeft, viewport.paddingTop, viewport.paddingRight, viewport.paddingBottom))
        val design = (24 * density).toInt()
        assertEquals("The form keeps its 24 dp design spacing", Rect(design, design, design, design),
            Rect(content.paddingLeft, content.paddingTop, content.paddingRight, content.paddingBottom))
        assertEquals("Form width at a " + widthDp + " dp window", px(formDp), content.width)
        assertTrue("The form never exceeds 840 dp", content.width <= px(PREVIEW_FORM_MAX_WIDTH_DP))
        assertEquals("Form start at a " + widthDp + " dp window", px(leftDp), content.left)
        val start = content.left - insets.left
        val end = width - insets.right - content.right
        assertTrue("The form is centred in the protected viewport: start " + start + ", end " + end,
            Math.abs(start - end) <= 1)
        for (view in controls) {
            val left = offsetInForm(view, content)
            assertTrue("A primary control starts inside the form's spacing", left >= content.paddingLeft)
            assertTrue("A primary control ends inside the form's spacing",
                left + view.width <= content.width - content.paddingRight)
            assertTrue("A primary control has a usable width", view.width > 0)
        }
        // Return the tree to the window so a later recreation saves the real hierarchy.
        viewport.layoutDirection = View.LAYOUT_DIRECTION_INHERIT
        host.addView(viewport, hostIndex, hostParams)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun offsetInForm(view: View, form: View): Int {
        var left = view.left
        var parent = view.parent as View
        while (parent !== form) {
            left += parent.left
            parent = parent.parent as? View ?: throw AssertionError("The control is not inside the preview form")
        }
        return left
    }

    private fun assertPendingInputAndBaseline(baseline: Any?) {
        await { field(R.string.draft_title).text.toString() == "pending title" }
        assertEquals("pending objective", field(R.string.context_objective).text.toString())
        assertEquals(baseline, loaded().baselineIdentity)
        assertEquals("baseline", loaded().fields.title)
    }

    // The pinned API28 runtime has this constructor; compileSdk35 hides it from app source.
    private fun windowInsets(insets: Rect): WindowInsets =
        WindowInsets::class.java.getConstructor(Rect::class.java).newInstance(insets)

    private fun viewport() = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ScrollView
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
