package ai.pickyour.android.preview

import android.app.AlertDialog
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import ai.pickyour.core.cache.ArtifactHash
import ai.pickyour.core.cache.CacheInstall
import ai.pickyour.core.cache.VerifiedArtifactCache
import ai.pickyour.core.drafts.DraftLoad
import ai.pickyour.core.drafts.DraftStorageFailure
import ai.pickyour.core.drafts.LocalDraftStore
import ai.pickyour.core.preview.PreviewDraftAutosave
import ai.pickyour.core.preview.PreviewDraftLibrary
import ai.pickyour.core.preview.PreviewDraftLoad
import org.json.JSONObject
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
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Local draft failure paths through the real activity; seeded bytes only, never device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class SystemStateDraftPathsActivityTest {
    private companion object {
        const val SEEDED_MARKER = "SEEDED_MARKER_4a7c"
    }

    private lateinit var controller: ActivityController<PreviewActivity>
    private var pendingSince = 0L
    private val activity get() = controller.get()
    private val root get() = activity.noBackupFilesDir.toPath()
    private val draftRoot get() = root.resolve("guest-draft")

    @Before fun saveBaselineAndEnterPendingForm() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled }
        assertTrue(adapter().load() is PreviewDraftLoad.Missing)
        field(R.string.catalog_search).setText("cat.model.fixture")
        views().filterIsInstance<Button>().single { it.text.toString().startsWith("Open FICTIONAL") }.performClick()
        ShadowAlertDialog.getLatestAlertDialog()!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        await { hasText(activity.getString(R.string.selected_sample, "FICTIONAL Model")) }
        field(R.string.draft_title).setText("saved synthetic title")
        button(R.string.save_draft).performClick()
        await { hasText(activity.getString(R.string.draft_saved)) && !button(R.string.save_draft).isEnabled }
        // Pause autosave before the pending edits, as the pinned baseline does.
        AutosaveUiClock.pause()
        pendingSince = SystemClock.uptimeMillis()
        field(R.string.draft_title).setText("pending synthetic title")
        field(R.string.context_objective).setText("pending synthetic objective")
        field(R.string.context_context).setText("pending synthetic context")
        field(R.string.workload_region).setText("pending synthetic region")
        field(R.string.workload_budget).setText("12.00")
        assertBeforeAutosave()
    }

    @After fun close() { controller.pause().stop().destroy() }

    @Test fun busyLockReadSettlesWithoutLoadingTextOrExceptionText() {
        FileChannel.open(draftRoot.resolve("transaction.lock"), WRITE).use { channel ->
            channel.lock().use {
                reopen()
                assertSettledWithoutProgress()
                assertNoExceptionText()
                assertRecoveryAction(R.string.draft_load_failed)
            }
        }
    }

    @Test fun repeatedReopenTapsWhileBusyMakeNoWrite() {
        FileChannel.open(draftRoot.resolve("transaction.lock"), WRITE).use { channel ->
            channel.lock().use {
                val before = markUntouched(root)
                val beforeBytes = retainedBytes()
                reopen()
                reopen()
                settle()
                val after = fingerprint(root)
                assertEquals(before, after)
                assertEquals(beforeBytes, retainedBytes())
                assertPendingFields()
            }
        }
    }

    @Test fun repeatedSaveTapOnBlockedDraftMakesNoWrite() {
        FileChannel.open(draftRoot.resolve("transaction.lock"), WRITE).use { channel ->
            channel.lock().use {
                reopen()
                assertFalse(button(R.string.save_draft).isEnabled)
                val before = markUntouched(root)
                val beforeBytes = retainedBytes()
                repeat(2) {
                    button(R.string.save_draft).performClick()
                    settleWorker()
                }
                settle()
                val after = fingerprint(root)
                assertEquals(before, after)
                assertEquals(beforeBytes, retainedBytes())
                assertFalse(button(R.string.save_draft).isEnabled)
            }
        }
    }

    @Test fun corruptDraftSettlesWithGuidanceAndNoLoadingText() {
        stopChangeAndRecreate { path -> damageRetainedDraftWithSeededMarker(path) }
        assertSettledWithoutProgress()
        assertNoExceptionText()
        assertRecoveryAction(R.string.draft_load_corrupt)
    }

    @Test fun futureFormatDraftSettlesWithGuidanceAndNoExceptionText() {
        stopChangeAndRecreate { path -> makeFutureLocalFormat(path) }
        assertSettledWithoutProgress()
        assertNoExceptionText()
        assertRecoveryAction(R.string.draft_load_unsupported)
    }

    @Test fun repeatedReopenOfCorruptDraftNeverRewritesBytes() {
        val seeded = stopChangeAndRecreate { path -> damageRetainedDraftWithSeededMarker(path) }
        assertEquals(seeded, retainedBytes())
        val before = markUntouched(root)
        val beforeBytes = retainedBytes()
        repeat(2) { reopen() }
        settle()
        val after = fingerprint(root)
        assertEquals(before, after)
        assertEquals(beforeBytes, retainedBytes())
    }

    @Test fun detectorSeesASameContentRewrite() {
        val before = markUntouched(root)
        val beforeBytes = retainedBytes()
        val revisions = draftRoot.resolve("revisions")
        val active = String(Files.readAllBytes(revisions.resolve("active")), Charsets.US_ASCII)
        val target = revisions.resolve("$active.bin")
        Files.write(target, Files.readAllBytes(target))
        settle()
        val after = fingerprint(root)
        assertNotEquals("fingerprint must differ after same-content rewrite", before, after)
        assertEquals("byte map must stay equal", beforeBytes, retainedBytes())
    }

    /** Control: atomic replace with same bytes must change mtime/fileKey. */
    @Test fun detectorSeesAnAtomicReplace() {
        val before = markUntouched(root)
        val revisions = draftRoot.resolve("revisions")
        val active = String(Files.readAllBytes(revisions.resolve("active")), Charsets.US_ASCII)
        val target = revisions.resolve("$active.bin")
        val bytes = Files.readAllBytes(target)
        val temp = Files.createTempFile(revisions, "atomic-", ".tmp")
        Files.write(temp, bytes)
        Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        settle()
        val after = fingerprint(root)
        assertNotEquals("fingerprint must differ after atomic replace", before, after)
    }

    /** Control: when nothing writes, fingerprint must stay equal. */
    @Test fun detectorSeesNothingWhenNothingWrites() {
        val before = markUntouched(root)
        settle()
        val after = fingerprint(root)
        assertEquals("fingerprint must stay equal when nothing writes", before, after)
    }

    /** Stop the activity, change the retained draft files, recreate, settle. Returns the bytes seeded before recreate. */
    private fun stopChangeAndRecreate(change: (Path) -> Unit): Map<String, String> {
        val base = root
        val path = draftRoot
        val state = Bundle()
        settleWorker()
        controller.pause().saveInstanceState(state).stop().destroy()
        change(path)
        val seeded = retainedBytes(base)
        controller = Robolectric.buildActivity(PreviewActivity::class.java).create(state).start().resume().visible()
        await { button(R.string.reopen_draft).isEnabled }
        settleWorker()
        return seeded
    }

    private fun damageRetainedDraftWithSeededMarker(path: Path) {
        val revisions = path.resolve("revisions")
        val active = String(Files.readAllBytes(revisions.resolve("active")), Charsets.US_ASCII)
        // Damage only the synthetic test fixture; the app must never repair it.
        Files.write(revisions.resolve("$active.bin"),
            "synthetic corrupt retained payload $SEEDED_MARKER".toByteArray(Charsets.UTF_8))
        assertEquals(DraftLoad.Failed(DraftStorageFailure.CORRUPT), LocalDraftStore(path).load())
    }

    private fun makeFutureLocalFormat(path: Path) {
        val revisions = path.resolve("revisions")
        val active = String(Files.readAllBytes(revisions.resolve("active")), Charsets.US_ASCII)
        val payload = JSONObject(String(Files.readAllBytes(revisions.resolve("$active.bin")), Charsets.UTF_8))
            .put("local_format_version", 99).toString().toByteArray(Charsets.UTF_8)
        val cache = VerifiedArtifactCache(revisions, LocalDraftStore.MAX_BYTES)
        assertTrue(cache.install(ArtifactHash(digest(payload)), payload.inputStream()) is CacheInstall.Activated)
        assertEquals(DraftLoad.Failed(DraftStorageFailure.UNSUPPORTED_VERSION), LocalDraftStore(path).load())
    }

    // (S) settled, no progress: none of the four progress texts is visible, and no ProgressBar exists.
    private fun assertSettledWithoutProgress() {
        val progressTexts = listOf(R.string.draft_loading, R.string.draft_saving, R.string.working, R.string.planning_loading)
            .map { activity.getString(it) }
        assertTrue("A visible progress text remains after settling",
            views().filterIsInstance<TextView>().none { it.isShown && it.text.toString() in progressTexts })
        assertTrue("A ProgressBar remains in the view tree", views().none { it is android.widget.ProgressBar })
    }

    // (E) no exception text: no visible TextView carries exception, stack or seeded-marker text.
    private fun assertNoExceptionText() {
        val banned = listOf("Exception", "java.", "kotlin.", ".kt:", "at ai.pickyour", "Error:", SEEDED_MARKER)
        for (view in views().filterIsInstance<TextView>().filter { it.isShown }) {
            val text = view.text.toString()
            for (token in banned) assertFalse("Visible text must not contain a banned token", text.contains(token))
        }
    }

    // (R) recovery action: the expected guidance is visible and Reopen is enabled.
    private fun assertRecoveryAction(guidance: Int) {
        val message = activity.getString(guidance)
        assertTrue("The recovery guidance must be visible",
            views().filterIsInstance<TextView>().any { it.isShown && it.text.toString() == message })
        assertTrue("Reopen must be enabled after the failed read", button(R.string.reopen_draft).isEnabled)
    }

    private fun assertPendingFields() {
        assertEquals("pending synthetic title", field(R.string.draft_title).text.toString())
        assertEquals("pending synthetic objective", field(R.string.context_objective).text.toString())
        assertEquals("pending synthetic context", field(R.string.context_context).text.toString())
        assertEquals("pending synthetic region", field(R.string.workload_region).text.toString())
        assertEquals("12.00", field(R.string.workload_budget).text.toString())
    }

    private fun assertBeforeAutosave() {
        assertTrue("Recovery controls stay before autosave",
            SystemClock.uptimeMillis() in pendingSince until pendingSince + PreviewDraftAutosave.DELAY_MILLIS)
    }

    private fun reopen() {
        button(R.string.reopen_draft).performClick()
        val confirmation = ShadowAlertDialog.getLatestAlertDialog()!!
        assertTrue(confirmation.isShowing)
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        await { button(R.string.reopen_draft).isEnabled }
        settleWorker()
    }

    private fun adapter() = PreviewDraftLibrary(root).openLegacy()
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun retainedBytes(directory: Path = root): Map<String, String> = Files.walk(directory).use { paths ->
        paths.filter { Files.isRegularFile(it) }.toList().associate { directory.relativize(it).toString() to digest(Files.readAllBytes(it)) }
    }

    /** Fingerprint of every entry under [directory]: path, isRegularFile, size, SHA-256, mtime nanos, fileKey. */
    private fun fingerprint(directory: Path): List<FingerprintEntry> = Files.walk(directory).use { paths ->
        paths.map { path ->
            val rel = directory.relativize(path).toString()
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
            val hash = if (attrs.isRegularFile) digest(Files.readAllBytes(path)) else ""
            FingerprintEntry(rel, attrs.isRegularFile, attrs.size(), hash, attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS), attrs.fileKey())
        }.toList().sortedBy { it.path }
    }

    /** Sets every file's AND directory's lastModifiedTime to a fixed old instant, then returns the fingerprint. */
    private fun markUntouched(directory: Path): List<FingerprintEntry> {
        val oldTime = FileTime.fromMillis(1_000_000_000_000L)
        Files.walk(directory).use { paths ->
            paths.forEach { path ->
                Files.setAttribute(path, "lastModifiedTime", oldTime, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            }
        }
        return fingerprint(directory)
    }

    /** Lets background workers finish, then idles the main looper twice. */
    private fun settle() {
        settleWorker()
        shadowOf(Looper.getMainLooper()).idle()
        await { button(R.string.reopen_draft).isEnabled || button(R.string.save_draft).isEnabled }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** One fingerprint entry. */
    private data class FingerprintEntry(
        val path: String,
        val isRegularFile: Boolean,
        val size: Long,
        val sha256: String,
        val mtimeNanos: Long,
        val fileKey: Any?
    )

    private fun hasText(text: String) = views().filterIsInstance<TextView>().any { it.text.toString() == text }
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
    private fun worker() = PreviewActivity::class.java.getDeclaredField("worker").apply { isAccessible = true }
        .get(activity) as ExecutorService
    private fun settleWorker() {
        AutosaveUiClock.idle()
        worker().submit {}.get(15, TimeUnit.SECONDS)
        AutosaveUiClock.idle()
    }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            AutosaveUiClock.idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit draft recovery state")
    }
}
