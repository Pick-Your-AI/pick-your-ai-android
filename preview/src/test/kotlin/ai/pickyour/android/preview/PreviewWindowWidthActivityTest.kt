package ai.pickyour.android.preview

import android.app.AlertDialog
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/**
 * The width of the separate inspection and comparison windows at the accepted baseline's width
 * classes, simulated on the JVM. A window laid out wider than 840 dp is held at 840 dp; narrower
 * windows keep the width the platform gives them. No live-resize, emulator or installed-device claim.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class PreviewWindowWidthActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()
    private val longValue = "recorded synthetic value ".repeat(120).trim()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled && button(R.string.catalog_next).isEnabled }
    }

    @After fun close() {
        ShadowAlertDialog.getLatestAlertDialog()?.dismiss()
        controller.pause().stop().destroy()
    }

    @Test fun windowWidthLimitStopsOnlyWindowsWiderThanTheForm() {
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        assertEquals(840, previewWindowWidthLimit(1200, wrap, 1f))
        assertEquals(840, previewWindowWidthLimit(841, wrap, 1f))
        assertNull(previewWindowWidthLimit(840, wrap, 1f))
        assertNull(previewWindowWidthLimit(600, wrap, 1f))
        assertNull(previewWindowWidthLimit(0, wrap, 1f))
        // A window already held at the limit is never asked again, so a draw is skipped at most once.
        assertNull(previewWindowWidthLimit(1200, 840, 1f))
        assertEquals(840, previewWindowWidthLimit(1200, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        assertEquals("840 dp at 2x is 1680 px", 1680, previewWindowWidthLimit(2400, wrap, 2f))
        assertNull(previewWindowWidthLimit(1680, wrap, 2f))
        assertEquals("840 x 2.625 = 2205 px", 2205, previewWindowWidthLimit(3000, wrap, 2.625f))
    }

    @Test @Config(qualifiers = "w600dp-h900dp")
    fun mediumWindowKeepsThePlatformWidth() {
        val window = showValueWindow(longValue)
        assertKeepsPlatformWidth(window, 600, 900)
    }

    @Test @Config(qualifiers = "w839dp-h900dp")
    fun mediumWindowAt839DpKeepsThePlatformWidth() {
        val window = showValueWindow(longValue)
        assertKeepsPlatformWidth(window, 839, 900)
    }

    @Test @Config(qualifiers = "w1200dp-h900dp")
    fun longValueAtExpandedWidthStopsTheWindowAt840Dp() {
        val window = showValueWindow(longValue)
        assertHeldAtFormWidth(window, 1200, 900)
        assertEquals(longValue, message(window))
    }

    @Test @Config(qualifiers = "w1600dp-h900dp")
    fun shortValueAtExtraLargeWidthIsNeverDrawnWiderThan840Dp() {
        // A short value may stay narrow or take the theme's minimum share of the display; either way
        // no frame wider than 840 dp is drawn, and a narrow window keeps the platform's width.
        val window = showValueWindow("Short value")
        val decor = window.window!!.decorView
        val requested = window.window!!.attributes.width
        layOut(decor, 1600, 900, View.MeasureSpec.AT_MOST)
        if (decor.width > px(840)) {
            assertHeldAtFormWidth(window, 1600, 900)
        } else {
            assertTrue(decor.width > 0)
            assertFalse(decor.viewTreeObserver.dispatchOnPreDraw())
            assertEquals(requested, window.window!!.attributes.width)
        }
        assertTrue(decor.width <= px(840))
        assertEquals("Short value", message(window))
    }

    @Test @Config(qualifiers = "w1200dp-h900dp-xhdpi")
    fun doubleDensityStopsTheWindowAt840DpNot840Px() {
        assertEquals(2f, activity.resources.displayMetrics.density)
        val window = showValueWindow(longValue)
        assertHeldAtFormWidth(window, 1200, 900)
    }

    @Test @Config(qualifiers = "w1600dp-h900dp")
    fun actualCatalogDetailBrowserStopsAt840Dp() {
        val parent = openActualDetail()
        button(R.string.catalog_detail_browser_open, parent.window!!.decorView).performClick(); idle()
        assertFalse(parent.isShowing)
        val browser = dialog()
        assertNotSame(parent, browser)
        assertTrue(browser.isShowing)
        assertHeldAtFormWidth(browser, 1600, 900)
        // Width is layout only: the window keeps its controls and the editor is untouched.
        assertTrue(views(browser.window!!.decorView).filterIsInstance<Button>().isNotEmpty())
        assertTrue(button(R.string.save_draft).isEnabled)
    }

    @Test @Config(qualifiers = "w1600dp-h900dp")
    fun dismissedWindowIsNotResized() {
        val window = showValueWindow(longValue)
        window.dismiss(); idle()
        val before = window.window!!.attributes.width
        val decor = window.window!!.decorView
        layOut(decor, 1600, 900, View.MeasureSpec.AT_MOST)
        decor.viewTreeObserver.takeIf { it.isAlive }?.dispatchOnPreDraw()
        assertEquals(before, window.window!!.attributes.width)
    }

    private fun showValueWindow(value: String): AlertDialog {
        val window = AlertDialog.Builder(activity).setTitle(R.string.app_name).setMessage(value)
            .setPositiveButton(R.string.close, null).create()
        window.show()
        limitPreviewWindowWidth(window)
        idle()
        assertTrue(window.isShowing)
        return window
    }

    /** Lays the window out as the platform would at each step and runs its draw checks. */
    private fun assertHeldAtFormWidth(window: AlertDialog, widthDp: Int, heightDp: Int) {
        assertEquals("The qualifier did not apply the width typed beside it", widthDp,
            activity.resources.configuration.screenWidthDp)
        val decor = window.window!!.decorView
        val cap = px(840)
        // First pass: the platform offers the whole display and the window grows past 840 dp.
        layOut(decor, widthDp, heightDp, View.MeasureSpec.AT_MOST)
        if (window.window!!.attributes.width != cap) {
            assertTrue("The window did not grow past 840 dp at $widthDp dp", decor.width > cap)
            assertTrue("The wide frame must not be drawn", decor.viewTreeObserver.dispatchOnPreDraw())
        }
        assertEquals(cap, window.window!!.attributes.width)
        // Second pass: the window now has exactly 840 dp, and that frame is drawn.
        layOut(decor, 840, heightDp, View.MeasureSpec.EXACTLY)
        assertEquals(cap, decor.width)
        assertFalse(decor.viewTreeObserver.dispatchOnPreDraw())
        assertEquals(cap, window.window!!.attributes.width)
        assertTrue(window.isShowing)
        assertEquals(View.VISIBLE, window.getButton(AlertDialog.BUTTON_POSITIVE)?.visibility ?: View.VISIBLE)
    }

    private fun assertKeepsPlatformWidth(window: AlertDialog, widthDp: Int, heightDp: Int) {
        assertEquals("The qualifier did not apply the width typed beside it", widthDp,
            activity.resources.configuration.screenWidthDp)
        val decor = window.window!!.decorView
        val requested = window.window!!.attributes.width
        layOut(decor, widthDp, heightDp, View.MeasureSpec.AT_MOST)
        assertTrue(decor.width in 1..px(840))
        assertFalse(decor.viewTreeObserver.dispatchOnPreDraw())
        assertEquals(requested, window.window!!.attributes.width)
        assertNotEquals(px(840), window.window!!.attributes.width)
        assertEquals(longValue, message(window))
    }

    private fun layOut(decor: View, widthDp: Int, heightDp: Int, mode: Int) {
        decor.measure(View.MeasureSpec.makeMeasureSpec(px(widthDp), mode),
            View.MeasureSpec.makeMeasureSpec(px(heightDp), View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
    }

    private fun px(dp: Int) = (dp * activity.resources.displayMetrics.density + 0.5f).toInt()
    private fun message(window: AlertDialog) =
        window.findViewById<TextView>(android.R.id.message).text.toString()
    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun button(label: Int, root: View = activity.window.decorView) =
        views(root).filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(label) }
        return activity.findViewById(caption.labelFor)
    }
    private fun samples() = views().filterIsInstance<CatalogBrowseSection>().single().let(::views)
        .filterIsInstance<Button>().filter { it.text.toString().contains("FICTIONAL") }
    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    private fun openActualDetail(): AlertDialog {
        field(R.string.catalog_search).setText("cat.model.fixture")
        await { samples().size == 1 }
        samples().single().performClick()
        idle()
        return dialog()
    }
    private fun idle() = AutosaveUiClock.idle()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit UI state")
    }
}
