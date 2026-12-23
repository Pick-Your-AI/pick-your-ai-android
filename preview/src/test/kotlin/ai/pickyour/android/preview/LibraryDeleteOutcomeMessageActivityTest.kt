package ai.pickyour.android.preview

import android.app.AlertDialog
import android.os.Looper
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

/** Pins the two local delete-outcome messages no existing UI test referenced. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class LibraryDeleteOutcomeMessageActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()
    private val library get() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath())

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled }
    }

    @After fun close() { controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }

    private fun button(label: Int): Button = views().filterIsInstance<Button>()
        .single { it.text.toString() == activity.getString(label) }

    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>()
            .single { it.text.toString() == activity.getString(label) }
        assertNotEquals(View.NO_ID, caption.labelFor)
        return activity.findViewById(caption.labelFor)
    }

    private fun hasText(label: Int) = views().filterIsInstance<TextView>()
        .any { it.text.toString() == activity.getString(label) }

    private fun loaded() = (readDraftAfterOwnedWork(activity) { library.openLegacy() }
        as PreviewDraftLoad.Available).record

    private fun listed() = readLibraryAfterOwnedWork(activity) { library.list() }.also {
        assertTrue("Expected an available library after owned work, observed: $it",
            it is PreviewLibraryRead.Available)
    }

    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit UI state")
    }

    private fun finishWork() {
        val workerField = PreviewActivity::class.java.getDeclaredField("worker").apply { isAccessible = true }
        val worker = workerField.get(activity) as ExecutorService
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            worker.submit {}.get(15, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun saveDraft(title: String) {
        field(R.string.draft_title).setText(title)
        assertTrue(button(R.string.save_draft).isEnabled)
        button(R.string.save_draft).performClick()
        await { hasText(R.string.draft_saved) && !button(R.string.save_draft).isEnabled }
    }

    private fun openDeleteConfirmation(): AlertDialog {
        val previous = ShadowAlertDialog.getLatestAlertDialog()
        button(R.string.library_open).performClick()
        await { ShadowAlertDialog.getLatestAlertDialog()?.let { it !== previous && it.isShowing } == true }
        val picker = dialog()
        shadowOf(picker).clickOnItem(0)
        val entry = dialog()
        entry.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        await { dialog() !== entry && dialog().isShowing }
        finishWork()
        return dialog()
    }

    @Test fun staleTokenDeleteShowsConflictMessageAndKeepsDraft() {
        saveDraft("saved before deletion")
        val confirmation = openDeleteConfirmation()
        val outside = library.openLegacy()
            .save(loaded(), PreviewDraftFields("other writer"), PreviewDraftContext("new disk"))
            as PreviewDraftSave.Saved
        val historyBefore = loaded().history.map { it.revision }
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        await { button(R.string.library_open).isEnabled &&
            shadowOf(dialog()).message.toString() == activity.getString(R.string.library_delete_conflict) }
        finishWork()
        assertEquals(activity.getString(R.string.library_delete_conflict),
            shadowOf(dialog()).message.toString())
        assertTrue((listed() as PreviewLibraryRead.Available).entries.isNotEmpty())
        assertEquals("other writer", loaded().fields.title)
        assertEquals(outside.record.revision, loaded().revision)
        assertEquals(outside.record.baselineIdentity, loaded().baselineIdentity)
        assertEquals(historyBefore, loaded().history.map { it.revision })
    }

    @Test fun heldLibraryLockDeleteShowsFailedMessageAndKeepsDraft() {
        saveDraft("saved before deletion")
        val confirmation = openDeleteConfirmation()
        val baselineBefore = loaded().baselineIdentity
        val historyBefore = loaded().history.map { it.revision }
        val root = activity.noBackupFilesDir.toPath()
        FileChannel.open(root.resolve(".preview-library.lock"), WRITE).use { channel ->
            channel.lock().use {
                confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                await { button(R.string.library_open).isEnabled &&
                    shadowOf(dialog()).message.toString() ==
                        activity.getString(R.string.library_delete_failed) }
            }
        }
        finishWork()
        assertEquals(activity.getString(R.string.library_delete_failed),
            shadowOf(dialog()).message.toString())
        assertTrue((listed() as PreviewLibraryRead.Available).entries.isNotEmpty())
        assertEquals(baselineBefore, loaded().baselineIdentity)
        assertEquals(historyBefore, loaded().history.map { it.revision })
    }
}
