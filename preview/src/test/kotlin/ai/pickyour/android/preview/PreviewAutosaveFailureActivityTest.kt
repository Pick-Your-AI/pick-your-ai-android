package ai.pickyour.android.preview

import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.preview.*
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
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Actual canonical file writes under simulated Android lifecycle/clock, never installed-device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class PreviewAutosaveFailureActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        // Only explicit clock advances may cross a debounce deadline in these scheduler cases.
        AutosaveUiClock.pause()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled }
        assertEquals(PreviewDraftLoad.Missing, adapter().load())
    }
    @After fun close() { controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }
    private fun button(label: Int) = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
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
        fail("Timed out waiting for the autosave UI state")
    }

    private fun adapter() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    private fun loaded() = (readDraftAfterOwnedWork(activity, ::adapter) as PreviewDraftLoad.Available).record
    private fun dialog() = checkNotNull(ShadowAlertDialog.getLatestAlertDialog())
    private fun saveNow() {
        assertTrue(button(R.string.save_draft).isEnabled)
        button(R.string.save_draft).performClick()
        await { hasText(R.string.draft_saved) && !button(R.string.save_draft).isEnabled }
    }
    private fun finishWork() {
        val worker = PreviewActivity::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(activity) as ExecutorService
        repeat(2) { AutosaveUiClock.idle(); worker.submit {}.get(15, TimeUnit.SECONDS); AutosaveUiClock.idle() }
    }

    private fun seed(): PreviewStoredDraft {
        field(R.string.draft_title).setText("acknowledged")
        saveNow()
        finishWork()
        return loaded()
    }
    private fun recreate(state: Bundle = Bundle()) {
        controller.pause().saveInstanceState(state).stop().destroy()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
    }
    private fun reopen() {
        button(R.string.reopen_draft).performClick()
        dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        await { hasText(R.string.draft_saved) }
    }

    @Test fun manualSaveFailsWhileTheTransactionLockIsHeldAndRetryWithoutRecreationAdvancesTheHead() {
        val first = seed()
        val root = activity.noBackupFilesDir.toPath()
        val retained = loaded().history.map { it.revision to it.content }
        FileChannel.open(root.resolve("guest-draft").resolve("transaction.lock"), WRITE).use { channel ->
            channel.lock().use {
                field(R.string.draft_title).setText("retry this exact text")
                button(R.string.save_draft).performClick()
                await { hasText(R.string.draft_save_failed) }
            }
        }
        assertEquals(first.baselineIdentity, loaded().baselineIdentity)
        assertEquals(retained, loaded().history.map { it.revision to it.content })
        button(R.string.save_draft).performClick()
        await { hasText(R.string.draft_saved) }
        assertEquals(first.revision + 1, loaded().revision)
        assertEquals("retry this exact text", loaded().fields.title)
    }

    @Test fun aFullHistoryRejectsTheNextSaveAsHistoryFullAndKeepsEveryRetainedRevision() {
        var current = seed()
        for (index in 1 until 128) {
            current = (adapter().save(current, PreviewDraftFields("fill " + index)) as PreviewDraftSave.Saved).record
        }
        recreate()
        await { hasText(R.string.draft_reconcile) }
        reopen()
        val head = loaded().baselineIdentity
        val retained = loaded().history.map { it.revision to it.content }
        assertEquals(128, retained.size)
        field(R.string.draft_title).setText("history full trigger")
        button(R.string.save_draft).performClick()
        await { hasText(R.string.draft_history_full) }
        assertEquals(head, loaded().baselineIdentity)
        assertEquals(retained, loaded().history.map { it.revision to it.content })
    }

}
