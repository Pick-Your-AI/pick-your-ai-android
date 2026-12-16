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

/** Real Views in a simulated Activity; the synthetic identification notice must stay visible. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class ResourceInspectionNoticeActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        AutosaveUiClock.pause()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled && button(R.string.retry_catalog).isEnabled }
    }

    @After fun close() {
        controller.pause().stop().destroy()
    }

    @Test fun syntheticNoticeIsShownOnTheResourceInspectionScreen() {
        val shown = views().filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals(1, shown.count { it == activity.getString(R.string.resource_inspection_notice) })
    }

    @Test fun syntheticNoticeSitsWithTheOtherResourceInspectionStrings() {
        val shown = views().filterIsInstance<TextView>().map { it.text.toString() }
        for (label in screenStrings) assertTrue(shown.contains(activity.getString(label)))
        val notice = activity.getString(R.string.resource_inspection_notice)
        assertTrue(notice.isNotEmpty())
        assertNotEquals(activity.getString(R.string.resource_inspection_heading), notice)
    }

    private val screenStrings = intArrayOf(
        R.string.resource_inspection_heading,
        R.string.resource_inspection_notice,
        R.string.resource_inspection_idle,
        R.string.resource_inspection_open,
    )

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        if (root.visibility == View.VISIBLE) {
            add(root)
            if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
        }
    }

    private fun button(label: Int, root: View = activity.window.decorView) = views(root)
        .filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }

    private fun idle() = AutosaveUiClock.idle()

    private fun await(predicate: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < end) { idle(); if (predicate()) return; Thread.sleep(10) }
        throw AssertionError("Expected current resource inspection state was not reached")
    }
}
