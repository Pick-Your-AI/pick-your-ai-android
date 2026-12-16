package ai.pickyour.android.preview

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.preview.PreviewCurrentDraftAnalysis
import ai.pickyour.core.preview.PreviewCurrentDraftState
import ai.pickyour.core.preview.PreviewCurrentUnavailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * Part of #101: result-change announcements are not flooded during recalculation. The saved-draft check
 * status and the summary's copy of it are both polite live regions, so a re-render with the same words must
 * not set either text again. Simulated Android only; no TalkBack or installed-device claim.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CurrentDraftCheckAnnouncementTest {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun repeatedSameReasonRendersKeepTheStatusTextAndSendItOnOnlyWhenTheWordsChange() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val sent = mutableListOf<String>()
        val section = CurrentDraftCheckSection(activity, Executor { it.run() }, { true }, { sent += it }, beforeInspect = {})
        try {
            activity.setContentView(section)
            val status = activity.findViewById<TextView>(R.id.current_draft_check_status)
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status.accessibilityLiveRegion)
            assertEquals(listOf(status.text.toString()), sent)

            section.invalidate(PreviewCurrentUnavailable.EDITING)
            val pending = activity.getString(R.string.current_check_pending)
            assertEquals(pending, status.text.toString())
            assertEquals(pending, sent.last())
            val shown = status.text
            val sentBefore = sent.size

            repeat(5) { section.invalidate(PreviewCurrentUnavailable.EDITING); idle() }
            assertSame("Identical words were set on the live region again", shown, status.text)
            assertEquals("Identical words were sent to the summary again", sentBefore, sent.size)

            section.invalidate(PreviewCurrentUnavailable.BACKGROUND)
            val background = activity.getString(R.string.current_check_background)
            assertEquals(background, status.text.toString())
            assertNotSame(shown, status.text)
            assertEquals(listOf(pending, background), sent.takeLast(2))
            assertEquals(sentBefore + 1, sent.size)

            section.invalidate(PreviewCurrentUnavailable.EDITING)
            assertEquals(pending, status.text.toString())
            assertEquals(listOf(pending, background, pending), sent.takeLast(3))
        } finally {
            section.close()
            controller.pause().stop().destroy()
        }
    }

    @Test fun typingIntoTheDraftTitleKeepsBothPoliteStatusRegionsUnchangedAfterTheFirstKeystroke() {
        val controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        val activity = controller.get()
        fun views(root: View = activity.window.decorView): List<View> = buildList {
            add(root); if (root is android.view.ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
        }
        fun button(label: Int) = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
        @Suppress("UNCHECKED_CAST")
        fun <T> field(name: String): T = PreviewActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as T
        fun state(): PreviewCurrentDraftState {
            val section = field<CurrentDraftCheckSection>("currentChecks")
            val analysis = CurrentDraftCheckSection::class.java.getDeclaredField("analysis").apply { isAccessible = true }.get(section)
            return (analysis as PreviewCurrentDraftAnalysis).state
        }
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
            while (System.nanoTime() < deadline) { idle(); if (condition()) return; Thread.sleep(10) }
            fail("Timed out waiting for the actual saved-draft check")
        }
        fun finishWork() { repeat(5) { idle(); field<ExecutorService>("worker").submit {}.get(25, TimeUnit.SECONDS); idle() } }
        try {
            await { button(R.string.save_draft).isEnabled && button(R.string.retry_catalog).isEnabled }
            button(R.string.save_draft).performClick()
            await { state() is PreviewCurrentDraftState.Current }
            finishWork()

            val status = activity.findViewById<TextView>(R.id.current_draft_check_status)
            val summary = activity.findViewById<TextView>(R.id.draft_summary_evaluation)
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status.accessibilityLiveRegion)
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, summary.accessibilityLiveRegion)
            val completed = status.text.toString()
            assertEquals(completed, summary.text.toString())

            val title = field<EditText>("title")
            title.append("A")
            val pending = activity.getString(R.string.current_check_pending)
            assertEquals(pending, status.text.toString())
            assertEquals(pending, summary.text.toString())
            val shownStatus = status.text
            val shownSummary = summary.text

            for (letter in "nother title") title.append(letter.toString())
            assertTrue(title.text.toString().endsWith("Another title"))
            assertSame("Each keystroke set the same check status again", shownStatus, status.text)
            assertSame("Each keystroke set the same summary status again", shownSummary, summary.text)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
