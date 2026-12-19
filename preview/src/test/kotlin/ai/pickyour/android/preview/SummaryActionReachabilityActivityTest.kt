package ai.pickyour.android.preview

import android.app.AlertDialog
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import ai.pickyour.core.drafts.*
import ai.pickyour.core.preview.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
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
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * Simulated Activity with an inset-clipped viewport; no installed-device or production-outcome claim.
 *
 * A click is checked to move focus, and the destination is then scrolled into view by the test. The click alone
 * does not do that here: ScrollView's own scroll-to-child ignores the inset padding, and with the manual scroll
 * removed the workload field stayed wholly behind the 340 px bottom inset. That click-scroll gap is not pinned by
 * these rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SummaryActionReachabilityActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()
    private var delayedFirstRelease: CountDownLatch? = null
    private var delayedEvaluation: CountDownLatch? = null

    @Before fun launch() {
        AutosaveUiClock.pause()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled && button(R.string.retry_catalog).isEnabled }
        finishWork()
    }
    @After fun close() {
        delayedFirstRelease?.countDown()
        delayedEvaluation?.countDown()
        controller.pause().stop().destroy()
    }

    @Test @Config(qualifiers = "w360dp-h800dp")
    fun compactWindowKeepsSummaryActionsFocusedAndReachableByScrollingAtStandardFontWithOccludingInsets() {
        assertActionRows(1f, false)
    }

    @Test @Config(qualifiers = "w360dp-h800dp")
    fun compactWindowKeepsSummaryActionsFocusedAndReachableByScrollingAtLargeFontWithOccludingInsets() {
        assertActionRows(2f, false)
    }

    @Test @Config(qualifiers = "w360dp-h800dp")
    fun compactWindowKeepsSummaryActionsReachableAtStandardFontWhileEvaluationIsDelayed() {
        assertActionRows(1f, true)
    }

    @Test @Config(qualifiers = "w360dp-h800dp")
    fun compactWindowKeepsSummaryActionsReachableAtLargeFontWhileEvaluationIsDelayed() {
        assertActionRows(2f, true)
    }

    private fun assertActionRows(fontScale: Float, delayed: Boolean) {
        RuntimeEnvironment.setFontScale(fontScale)
        try {
            recreate()
            await { enabled(R.string.save_draft) && enabled(R.string.retry_catalog) }
            assertEquals("The qualifier did not apply the width typed beside it", 360,
                activity.resources.configuration.screenWidthDp)
            assertEquals("The qualifier did not apply the height typed beside it", 800,
                activity.resources.configuration.screenHeightDp)
            assertEquals("The typed font scale did not apply", fontScale,
                activity.resources.configuration.fontScale, 0f)
            installRecorded()
            var inFlight = ""
            var evaluation: TextView? = null
            var checkStatus: TextView? = null
            if (delayed) {
                beginDelayedEvaluation()
                inFlight = activity.getString(R.string.current_check_rechecking,
                    loaded().revision.toString())
                evaluation = summary()
                    .findViewById<TextView>(R.id.draft_summary_evaluation)
                checkStatus = activity
                    .findViewById<TextView>(R.id.current_draft_check_status)
                assertEquals("A held evaluation must be shown as in flight in the summary",
                    inFlight, evaluation.text.toString())
                assertEquals("A held evaluation must be shown as in flight in the check section",
                    inFlight, checkStatus.text.toString())
                val laneInputs = action(R.id.draft_summary_input_action)
                val laneComponents = action(R.id.draft_summary_component_action)
                val lanePlanning = action(R.id.draft_summary_planning_action)
                assertTrue("The required-input action must stay enabled while the evaluation is in flight",
                    laneInputs.isEnabled)
                assertTrue("The saved-components action must stay enabled while the evaluation is in flight",
                    laneComponents.isEnabled)
                assertTrue("The planning action must stay enabled while the evaluation is in flight",
                    lanePlanning.isEnabled)
            }
            val inputs = action(R.id.draft_summary_input_action)
            val components = action(R.id.draft_summary_component_action)
            val planning = action(R.id.draft_summary_planning_action)
            assertTrue(inputs.isEnabled)
            assertTrue(components.isEnabled)
            assertTrue(planning.isEnabled)
            val region = field(R.string.workload_region)
            val guidance = caption(R.string.planning_heading)
            val manage = button(R.string.component_manage)
            val retained = disk()
            val viewport = viewport()
            val content = viewport.getChildAt(0)
            // Isolate the actual Activity scroll tree from the simulated DecorView's fixed display.
            // Its real inset listener, child layout, scrolling and clipping still execute unchanged.
            (viewport.parent as ViewGroup).removeView(viewport)
            val initialPadding = Rect(content.paddingLeft, content.paddingTop,
                content.paddingRight, content.paddingBottom)
            val density = activity.resources.displayMetrics.density
            val width = (360 * density).toInt()
            val height = (800 * density).toInt()
            val configurations = listOf(
                Rect(0, 29, 0, 340), // An occluding keyboard-height inset.
                Rect(0, 29, 80, 0), // A landscape navigation-bar inset.
            )
            for (insets in configurations) {
                viewport.dispatchApplyWindowInsets(windowInsets(insets))
                viewport.dispatchApplyWindowInsets(windowInsets(insets))
                // The viewport was removed from the DecorView above, so it is laid
                // out directly; the DecorView no longer holds it.
                measureAndLayout(viewport, width, height)
                idle()
                assertEquals("Inset updates replace the protected viewport; they do not accumulate",
                    insets, Rect(viewport.paddingLeft, viewport.paddingTop,
                        viewport.paddingRight, viewport.paddingBottom))
                assertEquals("Design spacing belongs to the form and stays independent of window insets",
                    initialPadding, Rect(content.paddingLeft, content.paddingTop,
                        content.paddingRight, content.paddingBottom))
                val clipped = Rect(insets.left, insets.top, width - insets.right, height - insets.bottom)
                viewport.scrollTo(0, topWithinContent(planning, content))
                idle()
                assertEquals("System UI must clip the viewport after the form is scrolled down",
                    clipped, Rect().also { assertTrue(content.getGlobalVisibleRect(it)) })

                viewport.scrollTo(0, topWithinContent(inputs, content))
                idle()
                assertFullyInside(clipped, viewport, inputs, fontScale, insets, density,
                    "The required-input action")
                inputs.performClick()
                assertTrue(region.hasFocus())
                viewport.scrollTo(0, topWithinContent(region, content))
                idle()
                assertFullyInside(clipped, viewport, region, fontScale, insets, density,
                    "The workload region field")

                viewport.scrollTo(0, topWithinContent(components, content))
                idle()
                assertFullyInside(clipped, viewport, components, fontScale, insets, density,
                    "The saved-components action")
                ShadowAlertDialog.reset()
                components.performClick()
                assertTrue("The manage dialog must open on this pass", dialog().isShowing)
                assertEquals(activity.getString(R.string.component_manage),
                    shadowOf(dialog()).title.toString())
                dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                idle()
                viewport.scrollTo(0, topWithinContent(manage, content))
                idle()
                assertFullyInside(clipped, viewport, manage, fontScale, insets, density,
                    "The component form manage control")

                viewport.scrollTo(0, topWithinContent(planning, content))
                idle()
                assertFullyInside(clipped, viewport, planning, fontScale, insets, density,
                    "The planning action")
                planning.performClick()
                assertTrue(guidance.hasFocus())
                viewport.scrollTo(0, topWithinContent(guidance, content))
                idle()
                assertFullyInside(clipped, viewport, guidance, fontScale, insets, density,
                    "The planning heading")

                if (delayed) {
                    assertEquals("The held evaluation must still be in flight in the summary " +
                        "after the last click", inFlight, evaluation?.text.toString())
                    assertEquals("The held evaluation must still be in flight in the check section " +
                        "after the last click", inFlight, checkStatus?.text.toString())
                }
                assertEquals("Summary navigation must not write the retained store", retained, disk())
            }
        } finally {
            delayedFirstRelease?.countDown()
            delayedFirstRelease = null
            delayedEvaluation?.countDown()
            delayedEvaluation = null
            finishWork()
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun measureAndLayout(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
    }

    // Reflection is confined to constructing this test fixture, before public inset dispatch.
    private fun windowInsets(insets: Rect): WindowInsets =
        WindowInsets::class.java.getConstructor(Rect::class.java).newInstance(insets)

    // Reachable means: some scroll offset puts the whole view inside the clipped viewport. Take the
    // view's top from layout, not from its clipped visible rect, so a view wholly below the window
    // still has a real top.
    private fun topWithinContent(view: View, content: View): Int {
        var total = view.top
        var walker = view.parent as? View
            ?: throw AssertionError("The view is not inside the preview form")
        while (walker !== content) {
            val up = walker.parent as? View
                ?: throw AssertionError("The view is not inside the preview form")
            total += walker.top
            walker = up
        }
        return total
    }

    private fun assertFullyInside(clipped: Rect, viewport: ScrollView, view: View, fontScale: Float,
            insets: Rect, density: Float, what: String) {
        val rect = Rect()
        assertTrue("$what has no size", view.width > 0 && view.height > 0)
        assertTrue("$what is not visible", view.getGlobalVisibleRect(rect))
        // getGlobalVisibleRect already intersects with the padded viewport, so containment alone passes a sliver.
        assertEquals("$what must be wholly visible: width", view.width, rect.width())
        assertEquals("$what must be wholly visible: height", view.height, rect.height())
        assertTrue("$what is not reachable by scrolling at density $density with font scale $fontScale; " +
            "inset $insets, view rect $rect, clipped viewport rect $clipped, view top ${view.top}, " +
            "view height ${view.height}, viewport height ${viewport.height}, " +
            "scrolled to ${viewport.scrollY}",
            rect.left >= clipped.left && rect.top >= clipped.top &&
                rect.right <= clipped.right && rect.bottom <= clipped.bottom)
    }

    /** The actual save runs; a following barrier keeps its new evaluation queued for UI observation. */
    private fun beginDelayedEvaluation() {
        val firstEntered = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val savedEntered = CountDownLatch(1)
        val evaluateRelease = CountDownLatch(1)
        delayedFirstRelease = firstRelease
        delayedEvaluation = evaluateRelease
        executor().execute { firstEntered.countDown(); check(firstRelease.await(25, TimeUnit.SECONDS)) }
        assertTrue(firstEntered.await(10, TimeUnit.SECONDS))
        field(R.string.draft_title).setText("Delayed evaluation observation")
        button(R.string.save_draft).performClick()
        // Platform confirmation callbacks are posted; enqueue their save before the following barrier.
        idle()
        assertTrue(storageBusy())
        executor().execute { savedEntered.countDown(); check(evaluateRelease.await(25, TimeUnit.SECONDS)) }
        firstRelease.countDown()
        assertTrue(savedEntered.await(15, TimeUnit.SECONDS))
        await { !storageBusy() }
    }

    private fun <T> previewField(name: String): T = PreviewActivity::class.java
        .getDeclaredField(name).apply { isAccessible = true }.get(activity) as T
    private fun executor() = previewField<ExecutorService>("worker")
    private fun storageBusy() = previewField<Boolean>("storageBusy")

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun button(label: Int) = views().filterIsInstance<Button>().single {
        it.text.toString() == activity.getString(label)
    }
    private fun enabled(label: Int) = views().filterIsInstance<Button>().any {
        it.text.toString() == activity.getString(label) && it.isEnabled
    }
    private fun caption(label: Int) = views().filterIsInstance<TextView>().single {
        it.text.toString() == activity.getString(label)
    }
    private fun field(label: Int): EditText {
        val caption = views().filterIsInstance<TextView>().single {
            it.text.toString() == activity.getString(label)
        }
        assertNotEquals(View.NO_ID, caption.labelFor)
        return activity.findViewById(caption.labelFor)
    }
    private fun summary() = activity.findViewById<CurrentDraftSummarySection>(R.id.draft_summary)
    private fun action(id: Int) = summary().findViewById<Button>(id)
    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
    private fun viewport() = activity.findViewById<ViewGroup>(android.R.id.content)
        .getChildAt(0) as ScrollView
    private fun store() = LocalDraftStore(activity.noBackupFilesDir.toPath().resolve("guest-draft"))
    private fun adapter() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    private fun loaded() = (readDraftAfterOwnedWork(activity, ::adapter) as PreviewDraftLoad.Available).record
    private fun disk() = Files.walk(activity.noBackupFilesDir.toPath()).use { paths ->
        paths.filter { Files.isRegularFile(it) }.toList().associate {
            activity.noBackupFilesDir.toPath().relativize(it).toString() to
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(it)).toList()
        }
    }
    private fun idle() = AutosaveUiClock.idle()
    private fun finishWork() { repeat(2) { idle(); executor().submit {}.get(15, TimeUnit.SECONDS); idle() } }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) { idle(); if (condition()) return; Thread.sleep(10) }
        fail("Timed out waiting for the actual draft state")
    }
    private fun save() {
        button(R.string.save_draft).performClick()
        await { views().filterIsInstance<TextView>().any { it.text.toString() ==
            activity.getString(R.string.draft_saved) } && !button(R.string.save_draft).isEnabled }
        finishWork()
    }
    private fun reopen() {
        button(R.string.reopen_draft).performClick()
        dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
    }
    private fun recreate() {
        val state = Bundle()
        controller.pause().saveInstanceState(state).stop().destroy()
        controller = Robolectric.buildActivity(PreviewActivity::class.java)
            .create(state).start().resume().visible()
        finishWork()
    }
    /** Actual canonical-store update, then explicit Activity reopen; no UI authority is injected. */
    private fun installRecorded(): PreviewStoredDraft {
        save()
        val old = (store().load() as DraftLoad.Available).draft
        val array = activity.assets.open("build.json").bufferedReader()
            .use { JSONObject(it.readText()).getJSONArray("selections") }
        val entries = (0 until array.length()).map { array.getJSONObject(it) }
            .filter { it.getString("kind") in setOf("model", "model_provider") }
            .map { node ->
                node.put("enabled", node.getString("kind") == "model")
                node.put("notes", "private-action-selection-note")
                if (node.getString("kind") == "model_provider")
                    node.getJSONObject("settings").put("credential_ref", "secret://private-action-provider")
                LocalSelection.fromJson(node.toString().toByteArray())
            }
        assertEquals(2, entries.size)
        val next = store().save(old.version, old.content.withComponents(DraftSelections(entries)))
            as DraftSave.Saved
        reopen()
        await { summary().findViewById<TextView>(R.id.draft_summary_source).text.toString() ==
            activity.getString(R.string.draft_summary_saved, next.draft.version.number.toString()) }
        finishWork()
        return loaded()
    }
}
