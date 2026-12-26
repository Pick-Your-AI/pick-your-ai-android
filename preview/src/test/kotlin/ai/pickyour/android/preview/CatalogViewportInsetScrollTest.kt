package ai.pickyour.android.preview

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CatalogViewportInsetScrollTest {
    private val controllers = mutableListOf<ActivityController<Activity>>()

    @After fun close() { controllers.forEach { it.pause().stop().destroy() } }

    private fun buildScroll(top: Int, bottom: Int, clip: Boolean = true): Pair<CatalogViewportScrollView, List<View>> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().also(controllers::add).get()
        val scroll = CatalogViewportScrollView(activity).apply {
            setPadding(0, top, 0, bottom)
            clipToPadding = clip
        }
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val children = (0 until 10).map {
            View(activity).also { row -> content.addView(row, LinearLayout.LayoutParams(-1, 100)) }
        }
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))
        activity.setContentView(FrameLayout(activity).apply {
            addView(scroll, FrameLayout.LayoutParams(400, 600))
        })
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        scroll.layout(0, 0, 400, 600)
        return scroll to children
    }

    @Test fun requestRectangleOnScreenScrollsChildClearOfBottomAndTopInsetPadding() {
        val (scroll, rows) = buildScroll(top = 40, bottom = 300, clip = true)
        val clipped = Rect(0, 40, 400, 300)

        // Row 4 sits at content y=400..500 (scroll coord 440..540), wholly behind the 300px bottom inset at scrollY=0.
        assertTrue(rows[4].requestRectangleOnScreen(Rect(0, 0, rows[4].width, rows[4].height), true))
        val downRect = Rect()
        assertTrue(rows[4].getGlobalVisibleRect(downRect))
        assertEquals(100, downRect.height())
        assertTrue(clipped.contains(downRect))

        // Scroll past row 1, then bring row 1 back clear of the 40px top inset.
        scroll.scrollTo(0, 300)
        assertTrue(rows[1].requestRectangleOnScreen(Rect(0, 0, rows[1].width, rows[1].height), true))
        val upRect = Rect()
        assertTrue(rows[1].getGlobalVisibleRect(upRect))
        assertEquals(100, upRect.height())
        assertTrue(clipped.contains(upRect))
    }

    @Test fun emptyDrawableIntervalReturnsZeroScrollDelta() {
        val (scroll, rows) = buildScroll(top = 300, bottom = 300, clip = true)
        rows[5].requestRectangleOnScreen(Rect(0, 0, rows[5].width, rows[5].height), true)
        assertEquals(0, scroll.scrollY)
    }
}
