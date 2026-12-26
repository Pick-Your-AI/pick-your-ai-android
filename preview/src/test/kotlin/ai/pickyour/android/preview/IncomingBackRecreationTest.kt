package ai.pickyour.android.preview

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.preview.PreviewActiveDraftStore
import ai.pickyour.core.preview.PreviewDraftLibrary
import ai.pickyour.core.preview.PreviewDraftLoad
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Synthetic local draft and Activity callbacks in Robolectric; not task-stack or device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class IncomingBackRecreationTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @After fun close() { if (::controller.isInitialized) controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) addAll(views(root.getChildAt(i)))
    }
    private fun button(label: Int) = views().filterIsInstance<Button>()
        .single { it.text.toString() == activity.getString(label) }
    private fun showsNotice(label: Int) = views().filterIsInstance<TextView>()
        .any { it.visibility == View.VISIBLE && it.text.toString() == activity.getString(label) }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(label) }
        return activity.findViewById(caption.labelFor)
    }
    private fun finishWork() {
        val worker = PreviewActivity::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(activity) as ExecutorService
        repeat(3) { AutosaveUiClock.idle(); worker.submit {}.get(15, TimeUnit.SECONDS); AutosaveUiClock.idle() }
    }

    @Suppress("DEPRECATION")
    @Test fun unsupportedWarmEntryAndRecreationRetireOldBackChoiceWithoutWritingPendingInput() {
        AutosaveUiClock.pause()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        finishWork()
        field(R.string.draft_title).setText("Synthetic acknowledged draft")
        button(R.string.save_draft).performClick()
        finishWork()
        val root = activity.noBackupFilesDir.toPath()
        val before = (readDraftAfterOwnedWork(activity) { PreviewDraftLibrary(root).openLegacy() } as PreviewDraftLoad.Available).record
        val active = PreviewActiveDraftStore(root).read()
        field(R.string.draft_title).setText("Synthetic pending title")
        field(R.string.workload_requests).setText("invalid")
        controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://outside.invalid/build/other")))
        finishWork()
        assertTrue(showsNotice(R.string.entry_unsupported))
        activity.onBackPressed()
        val oldChoice = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(oldChoice.isShowing)
        val oldActivity = activity
        val state = Bundle()
        controller.pause().saveInstanceState(state).stop().destroy()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
        finishWork()
        assertTrue(showsNotice(R.string.entry_unsupported))
        assertFalse(oldChoice.isShowing)
        oldChoice.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        AutosaveUiClock.idle()
        assertFalse(oldActivity.isFinishing)
        assertFalse(activity.isFinishing)
        assertEquals("Synthetic pending title", field(R.string.draft_title).text.toString())
        assertEquals("invalid", field(R.string.workload_requests).text.toString())
        assertFalse(button(R.string.save_draft).isEnabled)
        assertEquals(active, PreviewActiveDraftStore(root).read())
        assertEquals(before.baselineIdentity,
            (readDraftAfterOwnedWork(activity) { PreviewDraftLibrary(root).openLegacy() } as PreviewDraftLoad.Available).record.baselineIdentity)
        activity.onBackPressed()
        val newChoice = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertNotSame(oldChoice, newChoice)
        assertTrue(newChoice.isShowing)
    }
}
