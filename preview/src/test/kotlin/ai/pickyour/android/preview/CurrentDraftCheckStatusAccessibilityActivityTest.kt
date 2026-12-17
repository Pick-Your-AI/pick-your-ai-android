package ai.pickyour.android.preview

import android.app.AlertDialog
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import ai.pickyour.core.preview.PreviewCurrentDraftAnalysis
import ai.pickyour.core.preview.PreviewCurrentDraftState
import ai.pickyour.core.preview.PreviewCurrentUnavailable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * Part of Android #64: the saved-draft check status stays understandable without colour and
 * complete at 200% font. Simulated Android (Robolectric, API 28) on the JVM; no installed-device,
 * TalkBack or measured-contrast claim.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CurrentDraftCheckStatusAccessibilityActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled && button(R.string.retry_catalog).isEnabled }
        button(R.string.save_draft).performClick()
        await { state() is PreviewCurrentDraftState.Current }
        finishWork()
    }
    @After fun close() { controller.pause().stop().destroy() }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(name: String): T =
        PreviewActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as T
    private fun worker() = field<ExecutorService>("worker")
    private fun section() = activity.findViewById<CurrentDraftCheckSection>(R.id.current_draft_check)
    private fun state() = (CurrentDraftCheckSection::class.java.getDeclaredField("analysis")
        .apply { isAccessible = true }.get(section()) as PreviewCurrentDraftAnalysis).state
    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root); if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun button(label: Int) = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }
    private fun status() = section().findViewById<TextView>(R.id.current_draft_check_status)
    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (System.nanoTime() < deadline) { idle(); if (condition()) return; Thread.sleep(10) }
        fail("Timed out waiting for the saved-draft check")
    }
    private fun finishWork() { repeat(5) { idle(); worker().submit {}.get(25, TimeUnit.SECONDS); idle() } }
    private fun recreateAtLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        val saved = Bundle()
        controller.pause().saveInstanceState(saved).stop().destroy()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(saved).start().resume().visible()
        finishWork()
        await { state() is PreviewCurrentDraftState.Current }
        finishWork()
        assertEquals(2f, activity.resources.configuration.fontScale, 0f)
    }

    /** The colour and decoration of every text in the section; state must never change these. */
    private data class Look(val id: Int, val text: Int, val background: Boolean, val drawables: Boolean)
    private fun looks() = views(section()).filterIsInstance<TextView>().filter { it !is Button }.map {
        Look(it.id, it.currentTextColor, it.background != null, it.compoundDrawablesRelative.any { d -> d != null } ||
            it.compoundDrawables.any { d -> d != null })
    }

    @Test fun checkStatusNamesEveryOutcomeInWordsWithoutAColourOrIconChange() {
        val current = state() as PreviewCurrentDraftState.Current
        val findings = current.outcome.findings
        assertTrue("The bundled draft must produce a failing rule to exercise the critical status",
            findings.any { it.outcome == "fail" })
        val text = status().text.toString()
        for (outcome in listOf("pass", "fail", "unknown", "skipped")) {
            val count = findings.count { it.outcome == outcome }
            assertTrue("The status must state the $outcome count in words: $text", Regex("\\b$count $outcome\\b").containsMatchIn(text))
        }
        assertTrue(text.contains(current.request.binding.sourceRevision.toString()))

        val currentLooks = looks()
        assertEquals("Every status text uses one text colour", 1, currentLooks.map { it.text }.distinct().size)
        assertTrue("No status text carries a background or icon", currentLooks.none { it.background || it.drawables })

        section().invalidate(PreviewCurrentUnavailable.READ_FAILED)
        idle()
        val failed = status().text.toString()
        assertEquals(activity.getString(R.string.current_check_failed), failed)
        assertNotEquals(text, failed)
        assertEquals("A failed check changes words, not colour or decoration", currentLooks, looks())
        assertFalse(section().findViewById<Button>(R.id.current_draft_check_inspect).isEnabled)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status().accessibilityLiveRegion)
    }

    @Test fun everyFindingRowAndDetailNamesItsOutcomeAndSeverityInWords() {
        val findings = (state() as PreviewCurrentDraftState.Current).outcome.findings
        section().findViewById<Button>(R.id.current_draft_check_inspect).performClick(); idle()
        val page = dialog()
        assertTrue(page.isShowing)
        val rows = (0 until page.listView.adapter.count).map { page.listView.adapter.getItem(it).toString() }
        assertEquals(minOf(10, findings.size), rows.size)
        rows.forEachIndexed { index, row ->
            val parts = row.split(" · ")
            assertEquals("Row $index has rule, outcome and severity: $row", 3, parts.size)
            assertTrue("Row $index states its outcome as a word: $row", parts[1].contains(findings[index].outcome))
            assertTrue("Row $index states its severity as a word: $row", parts[2].contains(findings[index].severity))
        }
        val failing = findings.take(10).indexOfFirst { it.outcome == "fail" }
        assertTrue("A failing rule is on the first page", failing >= 0)
        shadowOf(page).clickOnItem(failing); idle()
        val body = dialog().findViewById<TextView>(android.R.id.message).text.toString()
        assertTrue("The detail states the failing outcome in words: $body",
            body.substringAfter("\nOutcome: ").substringBefore("\n").contains("fail"))
        assertTrue("The detail states the severity in words: $body",
            body.substringAfter("\nSeverity: ").substringBefore("\n").contains(findings[failing].severity))
        dialog().getButton(AlertDialog.BUTTON_NEGATIVE)?.performClick()
        idle()
    }

    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowRtlLargeTextKeepsCheckStatusCompleteAndActionsReachable() {
        recreateAtLargeText()
        assertCheckLayout(320, 640, View.LAYOUT_DIRECTION_RTL)
    }

    @Test
    @Config(qualifiers = "w840dp-h360dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wideReducedViewportLargeTextKeepsCheckStatusCompleteAndActionsReachable() {
        recreateAtLargeText()
        // Deliberately reduced measured viewport; this is not an installed IME observation.
        assertCheckLayout(840, 360, View.LAYOUT_DIRECTION_LTR)
    }

    private fun layoutWindow(widthDp: Int, heightDp: Int) {
        val density = activity.resources.displayMetrics.density
        val root = activity.window.decorView
        val width = (widthDp * density).toInt()
        val height = (heightDp * density).toInt()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    private fun assertCheckLayout(widthDp: Int, heightDp: Int, direction: Int) {
        layoutWindow(widthDp, heightDp)
        assertEquals(direction, activity.window.decorView.layoutDirection)
        assertCompleteTexts("current")
        assertActionsReachable(widthDp, heightDp, inspectEnabled = true)

        section().invalidate(PreviewCurrentUnavailable.READ_FAILED)
        idle()
        layoutWindow(widthDp, heightDp)
        assertEquals(activity.getString(R.string.current_check_failed), status().text.toString())
        assertCompleteTexts("failed")
        assertActionsReachable(widthDp, heightDp, inspectEnabled = false)
    }

    private fun assertCompleteTexts(phase: String) {
        val texts = views(section()).filterIsInstance<TextView>()
        assertTrue(texts.any { it.id == R.id.current_draft_check_status })
        for (text in texts) {
            val layout = requireNotNull(text.layout) { "$phase text ${text.text} was not laid out" }
            assertEquals("$phase text must lay out every character: ${text.text}",
                text.text.length, layout.getLineEnd(layout.lineCount - 1))
            repeat(layout.lineCount) { assertEquals("$phase text must not be ellipsized: ${text.text}", 0, layout.getEllipsisCount(it)) }
            assertTrue("$phase text must not be clipped vertically: ${text.text}",
                layout.height <= text.height - text.compoundPaddingTop - text.compoundPaddingBottom)
        }
        assertNull(status().ellipsize)
    }

    private fun assertActionsReachable(widthDp: Int, heightDp: Int, inspectEnabled: Boolean) {
        val density = activity.resources.displayMetrics.density
        for (id in listOf(R.id.current_draft_check_status, R.id.current_draft_check_retry, R.id.current_draft_check_inspect)) {
            val target = section().findViewById<TextView>(id)
            target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
            idle()
            val visible = Rect()
            assertTrue("${target.text} must intersect the visible viewport", target.getGlobalVisibleRect(visible))
            assertEquals("The complete width of ${target.text} must be visible", target.width, visible.width())
            assertEquals("The complete height of ${target.text} must be visible", target.height, visible.height())
            if (target is Button) {
                assertTrue(target.width >= (48 * density).toInt())
                assertTrue(target.height >= (48 * density).toInt())
                assertTrue(target.isFocusable)
            }
        }
        assertEquals(inspectEnabled, section().findViewById<Button>(R.id.current_draft_check_inspect).isEnabled)
    }
}
