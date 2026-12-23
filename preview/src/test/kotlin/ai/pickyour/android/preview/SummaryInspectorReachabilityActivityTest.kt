package ai.pickyour.android.preview

import android.app.AlertDialog
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Simulated Activity with an inset-clipped viewport; no installed-device or production-outcome claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SummaryInspectorReachabilityActivityTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()
    private lateinit var section: CurrentDraftSummarySection

    @Before fun launch() {
        AutosaveUiClock.pause()
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { enabled(R.string.save_draft) && enabled(R.string.retry_catalog) }
        finishWork()
    }
    @After fun close() { controller.pause().stop().destroy() }

    @Test @Config(qualifiers = "w360dp-h800dp")
    fun compactWindowKeepsExpandedInspectorReachableAtStandardFontWithOccludingInsets() {
        assertInspectorRows(1f)
    }

    @Test @Config(qualifiers = "w360dp-h800dp")
    fun compactWindowKeepsExpandedInspectorReachableAtLargeFontWithOccludingInsets() {
        assertInspectorRows(2f)
    }

    private fun assertInspectorRows(fontScale: Float) {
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
            val recorded = installRecorded()
            section = summary()
            expand()
            assertEquals(recorded.components.selections.size, inspectorRows().size)
            val toggle = inspectorToggle()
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
                viewport.scrollTo(0, topWithinContent(toggle, content))
                idle()
                assertEquals("System UI must clip the viewport after the form is scrolled down",
                    clipped, Rect().also { assertTrue(content.getGlobalVisibleRect(it)) })
                assertTrue("The inspector toggle must keep its touch target height under an occluding inset",
                    toggle.height >= (48 * density).toInt())
                assertFullyInside(clipped, viewport, toggle, fontScale, insets, density,
                        "The inspector toggle")
                for (row in inspectorRows()) {
                    viewport.scrollTo(0, topWithinContent(row, content))
                    idle()
                    assertFullyInside(clipped, viewport, row, fontScale, insets, density,
                        "A recorded selection row")
                }
                val expanded = inspectorRows().map { it.text.toString() }
                toggle.performClick()
                idle()
                assertEquals("Collapsing the inspector must not leave the expanded rows rendered",
                    "Show saved components", toggle.text.toString())
                assertTrue(inspectorRows().isEmpty())
                toggle.performClick()
                idle()
                assertEquals("Reopening the inspector renders the same recorded selections again",
                    expanded, inspectorRows().map { it.text.toString() })
            }
        } finally {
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

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) repeat(root.childCount) { addAll(views(root.getChildAt(it))) }
    }
    private fun enabled(label: Int) = views().filterIsInstance<Button>().any {
        it.text.toString() == activity.getString(label) && it.isEnabled
    }
    private fun button(label: Int) = views().filterIsInstance<Button>().single {
        it.text.toString() == activity.getString(label)
    }
    private fun summary() = activity.findViewById<CurrentDraftSummarySection>(R.id.draft_summary)
    private fun toggleOrNull() = views(section).filterIsInstance<Button>().singleOrNull {
        it.text.toString() == "Show saved components" || it.text.toString() == "Hide saved components"
    }
    private fun inspectorToggle(): Button {
        val value = toggleOrNull()
        assertNotNull("The acknowledged summary has no way to inspect its saved component identities", value)
        return requireNotNull(value)
    }
    private fun inspectorRows() = views(section).filterIsInstance<TextView>().filter {
        "Catalog item:" in it.text.toString()
    }
    private fun expand() {
        if (inspectorToggle().text.toString() == "Show saved components") inspectorToggle().performClick()
        idle()
    }
    private fun viewport() = activity.findViewById<ViewGroup>(android.R.id.content)
        .getChildAt(0) as ScrollView
    private fun store() = LocalDraftStore(activity.noBackupFilesDir.toPath().resolve("guest-draft"))
    private fun adapter() = PreviewDraftLibrary(activity.noBackupFilesDir.toPath()).openLegacy()
    private fun loaded() = (readDraftAfterOwnedWork(activity, ::adapter) as PreviewDraftLoad.Available).record
    private fun <T> previewField(name: String): T = PreviewActivity::class.java
        .getDeclaredField(name).apply { isAccessible = true }.get(activity) as T
    private fun executor() = previewField<ExecutorService>("worker")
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
            activity.getString(R.string.draft_saved) } && !enabled(R.string.save_draft) }
        finishWork()
    }
    private fun reopen() {
        button(R.string.reopen_draft).performClick()
        dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
    }
    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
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
                node.put("notes", "private-inspector-selection-note")
                if (node.getString("kind") == "model_provider")
                    node.getJSONObject("settings")
                        .put("credential_ref", "secret://private-inspector-provider")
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
