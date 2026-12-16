package ai.pickyour.android.preview

import android.app.AlertDialog
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import ai.pickyour.core.drafts.Activation
import ai.pickyour.core.drafts.OptionalTier
import ai.pickyour.core.preview.PreviewDraftFields
import ai.pickyour.core.preview.PreviewDraftLibrary
import ai.pickyour.core.preview.PreviewDraftLoad
import ai.pickyour.core.preview.PreviewDraftSave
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

/** Real preview controls on a simulated Activity; never installed-device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class OptionalTierCommitResultActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled }
        assertTrue(adapter().load() is PreviewDraftLoad.Missing)
        button(R.string.save_draft).performClick()
        await { hasText(R.string.draft_saved) && button(R.string.library_new).isEnabled }
    }
    @After fun close() { controller.pause().stop().destroy() }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }
    private fun button(label: Int) = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
    private fun tierButton(tier: OptionalTier = OptionalTier.T3) = views().filterIsInstance<Button>()
        .single { it.text.toString().startsWith("${tier.name}:") }
    private fun hasText(label: Int) = views().filterIsInstance<TextView>().any { it.text.toString() == activity.getString(label) }
    private fun adapter() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    private fun loaded() = (readDraftAfterOwnedWork(activity, ::adapter) as PreviewDraftLoad.Available).record
    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit UI state")
    }
    private fun confirmation(): AlertDialog {
        tierButton().performClick()
        shadowOf(dialog()).clickOnItem(Activation.ENABLED.ordinal)
        return dialog()
    }
    private fun finishWork() {
        val worker = PreviewActivity::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(activity) as ExecutorService
        repeat(2) { AutosaveUiClock.idle(); worker.submit {}.get(15, TimeUnit.SECONDS); AutosaveUiClock.idle() }
    }

    @Test fun tierCommitAfterAnOutsideWriteReportsConflict() {
        val confirmation = confirmation()
        finishWork()
        val external = (adapter().save(loaded(), PreviewDraftFields("other writer"))
            as PreviewDraftSave.Saved).record
        val retained = loaded().history.map { it.revision to it.content }
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        await { hasText(R.string.draft_conflict) }
        assertFalse(button(R.string.save_draft).isEnabled)
        assertFalse(button(R.string.draft_history).isEnabled)
        assertEquals(external.baselineIdentity, loaded().baselineIdentity)
        assertEquals(retained, loaded().history.map { it.revision to it.content })
        assertEquals(Activation.DISABLED, loaded().optionalTiers.getValue(OptionalTier.T3).activation)
    }

    @Test fun tierCommitWhileTheLibraryLockIsHeldReportsUncertain() {
        val confirmation = confirmation()
        val baseline = loaded().baselineIdentity
        val retained = loaded().history.map { it.revision to it.content }
        val root = activity.noBackupFilesDir.toPath()
        finishWork()
        FileChannel.open(root.resolve(".preview-library.lock"), WRITE).use { channel ->
            channel.lock().use {
                confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                await { hasText(R.string.draft_uncertain) }
                assertFalse(button(R.string.save_draft).isEnabled)
                assertFalse(button(R.string.draft_history).isEnabled)
            }
        }
        assertEquals(baseline, loaded().baselineIdentity)
        assertEquals(retained, loaded().history.map { it.revision to it.content })
        assertEquals(Activation.DISABLED, loaded().optionalTiers.getValue(OptionalTier.T3).activation)
    }

    @Test fun tierCommitWhileTheDraftTransactionLockIsHeldReportsSaveFailed() {
        val confirmation = confirmation()
        val baseline = loaded().baselineIdentity
        val retained = loaded().history.map { it.revision to it.content }
        val root = activity.noBackupFilesDir.toPath()
        finishWork()
        FileChannel.open(root.resolve("guest-draft").resolve("transaction.lock"), WRITE).use { channel ->
            channel.lock().use {
                confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                await { hasText(R.string.draft_save_failed) }
            }
        }
        assertEquals(baseline, loaded().baselineIdentity)
        assertEquals(retained, loaded().history.map { it.revision to it.content })
        assertEquals(Activation.DISABLED, loaded().optionalTiers.getValue(OptionalTier.T3).activation)
    }
}
