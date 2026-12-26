package ai.pickyour.android.preview

import android.app.AlertDialog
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Simulated Android lifecycle/resources on the JVM, never installed-device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class PreviewRestoreFailureActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled }
        assertTrue("Each test must start in an isolated empty Robolectric sandbox", adapter().load() is PreviewDraftLoad.Missing)
    }
    @After fun close() { controller.pause().stop().destroy() }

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

    private fun finishWork() {
        val worker = PreviewActivity::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(activity) as ExecutorService
        repeat(2) { AutosaveUiClock.idle(); worker.submit {}.get(15, TimeUnit.SECONDS); AutosaveUiClock.idle() }
    }

    private fun adapter() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    private fun loaded() = (readDraftAfterOwnedWork(activity, ::adapter) as PreviewDraftLoad.Available).record
    private fun dialog() = ShadowAlertDialog.getLatestAlertDialog()!!

    private fun historyRevision(index: Int): AlertDialog {
        val previous = ShadowAlertDialog.getLatestAlertDialog()
        button(R.string.draft_history).performClick()
        await { dialog() !== previous && dialog().isShowing }
        val picker = dialog()
        shadowOf(picker).clickOnItem(index)
        await { dialog() !== picker && dialog().isShowing }
        return dialog()
    }

    private fun restoreConfirmation(index: Int): AlertDialog {
        val detail = historyRevision(index)
        detail.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        await { dialog() !== detail && dialog().isShowing }
        return dialog()
    }

    @Test fun restoreWhileTransactionLockIsHeldReportsSaveFailedAndKeepsTheHead() {
        field(R.string.draft_title).setText("retained title")
        save()
        field(R.string.draft_title).setText("current title")
        save()
        val baseline = loaded().baselineIdentity
        val retained = loaded().history.map { it.revision to it.content }
        val root = activity.noBackupFilesDir.toPath()
        finishWork()
        FileChannel.open(root.resolve("guest-draft").resolve("transaction.lock"), WRITE).use { channel ->
            channel.lock().use {
                val confirmation = restoreConfirmation(1)
                confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                await { hasText(R.string.draft_save_failed) }
            }
        }
        assertEquals(baseline, loaded().baselineIdentity)
        assertEquals(retained, loaded().history.map { it.revision to it.content })
        assertTrue(button(R.string.draft_history).isEnabled)
    }

    @Test fun restoreAfterAnExternalWriteReportsConflictAndDisablesStorage() {
        field(R.string.draft_title).setText("retained title")
        save()
        field(R.string.draft_title).setText("current title")
        save()
        finishWork()
        val external = (adapter().save(loaded(), PreviewDraftFields("other writer")) as PreviewDraftSave.Saved).record
        val head = external.baselineIdentity
        val retained = loaded().history.map { it.revision to it.content }
        val confirmation = restoreConfirmation(1)
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        await { hasText(R.string.draft_conflict) }
        assertFalse(button(R.string.save_draft).isEnabled)
        assertFalse(button(R.string.draft_history).isEnabled)
        assertEquals(head, loaded().baselineIdentity)
        assertEquals(retained, loaded().history.map { it.revision to it.content })
    }

    @Test fun restoreWhileLibraryLockIsHeldReportsUncertainAndDisablesStorage() {
        field(R.string.draft_title).setText("retained title")
        save()
        field(R.string.draft_title).setText("current title")
        save()
        val baseline = loaded().baselineIdentity
        val retained = loaded().history.map { it.revision to it.content }
        val root = activity.noBackupFilesDir.toPath()
        button(R.string.draft_history).performClick()
        await { dialog().isShowing }
        finishWork()
        FileChannel.open(root.resolve(".preview-library.lock"), WRITE).use { channel ->
            channel.lock().use {
                shadowOf(dialog()).clickOnItem(1)
                await { dialog().isShowing }
                dialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
                await { dialog().isShowing }
                dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                await { hasText(R.string.draft_uncertain) }
                assertFalse(button(R.string.save_draft).isEnabled)
                assertFalse(button(R.string.draft_history).isEnabled)
            }
        }
        assertEquals(baseline, loaded().baselineIdentity)
        assertEquals(retained, loaded().history.map { it.revision to it.content })
    }

}
