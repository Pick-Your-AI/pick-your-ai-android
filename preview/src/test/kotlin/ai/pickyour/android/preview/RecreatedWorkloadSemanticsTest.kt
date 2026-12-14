package ai.pickyour.android.preview

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Synthetic API 28 accessibility metadata; this does not exercise an assistive technology. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class RecreatedWorkloadSemanticsTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @After fun close() { if (::controller.isInitialized) controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) addAll(views(root.getChildAt(i)))
    }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(label) }
        return activity.findViewById(caption.labelFor)
    }
    private fun finishWork() {
        val worker = PreviewActivity::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(activity) as ExecutorService
        repeat(3) { AutosaveUiClock.idle(); worker.submit {}.get(15, TimeUnit.SECONDS); AutosaveUiClock.idle() }
    }
    private fun assertErrorSemantics(expectedInvalid: Boolean) {
        val editor = field(R.string.workload_requests)
        val node = editor.createAccessibilityNodeInfo()
        try {
            assertEquals(expectedInvalid, node.isContentInvalid)
            if (expectedInvalid) {
                assertNotNull(editor.error)
                assertEquals(editor.error.toString(), node.error.toString())
                assertTrue(node.error.toString().contains("requests per day"))
            } else {
                assertNull(editor.error)
                assertNull(node.error)
            }
        } finally { node.recycle() }
    }

    @Test fun retainedInvalidWorkloadExposesAndClearsErrorMetadataAfterRecreation() {
        AutosaveUiClock.pause()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        finishWork()
        field(R.string.workload_requests).setText("-1")
        assertErrorSemantics(true)
        val state = Bundle()
        controller.pause().saveInstanceState(state).stop().destroy()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
        finishWork()
        assertEquals("-1", field(R.string.workload_requests).text.toString())
        assertErrorSemantics(true)
        field(R.string.workload_requests).setText("1")
        assertErrorSemantics(false)
    }
}
