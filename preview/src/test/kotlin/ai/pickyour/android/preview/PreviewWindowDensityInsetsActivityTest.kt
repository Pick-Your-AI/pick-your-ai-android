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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** The compact 360 x 800 dp window and the taller 900 dp height with an occluding inset. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PreviewWindowDensityInsetsActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>

    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled }
    }

    @After fun close() { controller.pause().stop().destroy() }

    @Test @Config(qualifiers = "w360dp-h800dp")
    fun compactWindowKeepsPrimaryActionReachableAt100PercentFontWithOccludingInset() {
        assertWindowRow(360, 800, 1f)
    }

    @Test @Config(qualifiers = "w360dp-h800dp")
    fun compactWindowKeepsPrimaryActionReachableAt200PercentFontWithOccludingInset() {
        assertWindowRow(360, 800, 2f)
    }

    @Test @Config(qualifiers = "w600dp-h900dp")
    fun tabletHeightKeepsPrimaryActionReachableAt100PercentFontWithOccludingInset() {
        assertWindowRow(600, 900, 1f)
    }

    @Test @Config(qualifiers = "w600dp-h900dp")
    fun tabletHeightKeepsPrimaryActionReachableAt200PercentFontWithOccludingInset() {
        assertWindowRow(600, 900, 2f)
    }

    private fun assertWindowRow(widthDp: Int, heightDp: Int, fontScale: Float) {
        assertEquals("The qualifier did not apply the width typed beside it", widthDp,
            activity.resources.configuration.screenWidthDp)
        assertEquals("The qualifier did not apply the height typed beside it", heightDp,
            activity.resources.configuration.screenHeightDp)
        RuntimeEnvironment.setFontScale(fontScale)
        try {
            val checkpoint = Bundle()
            controller.pause().saveInstanceState(checkpoint).stop().destroy()
            controller = Robolectric.buildActivity(PreviewActivity::class.java)
                .create(checkpoint).start().resume().visible()
            await { button(R.string.save_draft).isEnabled }
            assertEquals("The typed font scale did not apply", fontScale,
                activity.resources.configuration.fontScale, 0f)
            val title = field(R.string.draft_title)
            val objective = field(R.string.context_objective)
            val context = field(R.string.context_context)
            title.setText("Viewport acknowledged baseline")
            button(R.string.save_draft).performClick()
            await {
                !button(R.string.save_draft).isEnabled && views().filterIsInstance<TextView>().any {
                    it.text.toString() == activity.getString(R.string.draft_saved)
                }
            }
            val baseline = (loaded() as PreviewDraftLoad.Available).record.baselineIdentity
            title.setText("Viewport pending title")
            objective.setText("Exact pending objective\nsecond line")
            context.setText("Exact pending context")
            assertTrue(title.requestFocus())
            title.setSelection(2, 9)

            val save = button(R.string.save_draft)
            val viewport = viewport()
            val content = viewport.getChildAt(0)
            // Isolate the actual Activity scroll tree from the simulated DecorView's fixed display.
            // Its real inset listener, child layout, scrolling and clipping still execute unchanged.
            (viewport.parent as ViewGroup).removeView(viewport)
            assertTrue(title.requestFocus())
            title.setSelection(2, 9)
            val initialPadding = Rect(content.paddingLeft, content.paddingTop,
                content.paddingRight, content.paddingBottom)
            val density = activity.resources.displayMetrics.density
            val designPadding = (24 * density).toInt()
            assertEquals("The form keeps its 24 dp design spacing on every side",
                Rect(designPadding, designPadding, designPadding, designPadding), initialPadding)
            val width = (widthDp * density).toInt()
            val height = (heightDp * density).toInt()
            val configurations = listOf(
                Rect(11, 29, 17, 43),
                Rect(0, 29, 0, 340), // An occluding keyboard-height inset.
                Rect(0, 29, 80, 0), // A landscape navigation-bar inset.
                Rect(0, 0, 0, 0)
            )
            for (insets in configurations) {
                viewport.dispatchApplyWindowInsets(windowInsets(insets))
                viewport.dispatchApplyWindowInsets(windowInsets(insets))
                // The viewport was removed from the DecorView above, so it is laid
                // out directly; the DecorView no longer holds it.
                measureAndLayout(viewport, width, height)
                shadowOf(Looper.getMainLooper()).idle()

                assertEquals("Inset updates replace the protected viewport; they do not accumulate",
                    insets, Rect(viewport.paddingLeft, viewport.paddingTop,
                        viewport.paddingRight, viewport.paddingBottom))
                assertEquals("Design spacing belongs to the form and stays independent of window insets",
                    initialPadding, Rect(content.paddingLeft, content.paddingTop,
                        content.paddingRight, content.paddingBottom))
                assertEquals("Viewport pending title", title.text.toString())
                assertEquals("Exact pending objective\nsecond line", objective.text.toString())
                assertEquals("Exact pending context", context.text.toString())
                assertTrue(title.hasFocus())
                assertEquals(2, title.selectionStart)
                assertEquals(9, title.selectionEnd)
                assertEquals(baseline, (loaded() as PreviewDraftLoad.Available).record.baselineIdentity)
                assertTrue(save.isEnabled)

                // Reachable means: some scroll offset puts the whole button inside the
                // clipped viewport. Take the button's top from layout, not from its clipped
                // visible rect, so a button wholly below the window still has a real top.
                var buttonTop = save.top
                var walker = save.parent as View
                while (walker !== content) {
                    val up = walker.parent as? View
                        ?: throw AssertionError("The save button is not inside the preview form")
                    buttonTop += walker.top
                    walker = up
                }
                // ScrollView clamps to the content's real maximum, so scrolling to the
                // button's top clears the inset unless the button is taller than the
                // clipped viewport, which the assertion below then names.
                viewport.scrollTo(0, buttonTop)
                shadowOf(Looper.getMainLooper()).idle()
                val visible = Rect()
                assertTrue(content.getGlobalVisibleRect(visible))
                assertEquals("System UI must clip the viewport after the form is scrolled down",
                    Rect(insets.left, insets.top, width - insets.right, height - insets.bottom),
                    visible)
                val action = Rect()
                assertTrue(save.getGlobalVisibleRect(action))
                assertTrue("At density " + density + " with font scale " + fontScale +
                        " the save button should be fully visible after scrolling; inset " + insets +
                        ", button size " + save.width + " by " + save.height +
                        ", button visible rect " + action + ", content visible rect " + visible +
                        ", window " + width + " by " + height + ", viewport height " +
                        viewport.height + ", scrolled to " + viewport.scrollY,
                        action.width() == save.width && action.height() == save.height &&
                        action.left >= visible.left && action.top >= visible.top &&
                        action.right <= visible.right && action.bottom <= visible.bottom)
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun measureAndLayout(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
    }

    // The pinned API28 runtime has this constructor; compileSdk35 hides it from app source.
    // Reflection is confined to constructing this test fixture, before public inset dispatch.
    private fun windowInsets(insets: Rect): WindowInsets =
        WindowInsets::class.java.getConstructor(Rect::class.java).newInstance(insets)

    private fun viewport() = activity.findViewById<ViewGroup>(android.R.id.content)
        .getChildAt(0) as ScrollView

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }

    private fun button(label: Int) = views().filterIsInstance<Button>().single {
        it.text.toString() == activity.getString(label)
    }

    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single {
            it.text.toString() == activity.getString(label)
        }
        assertNotEquals(View.NO_ID, caption.labelFor)
        return activity.findViewById(caption.labelFor)
    }

    private fun loaded() = readDraftAfterOwnedWork(activity) {
        PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the current preview state")
    }
}
