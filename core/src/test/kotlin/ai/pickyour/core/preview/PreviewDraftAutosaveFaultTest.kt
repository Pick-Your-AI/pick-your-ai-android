package ai.pickyour.core.preview

import ai.pickyour.core.drafts.DraftWorkload
import ai.pickyour.core.drafts.LocalDraftStore
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** A scheduler or a cancellation handle that fails must not escape or revive a retired request. */
class PreviewDraftAutosaveFaultTest {
    @TempDir lateinit var root: Path

    /** Manual scheduler whose scheduling and handle cancellation can be made to throw. */
    private class Scheduler : PreviewAutosaveScheduler {
        class Task(val at: Long, val action: () -> Unit) { var cancelled = false; var fired = false }
        var now = 0L
        var schedulingThrows = false
        var handleThrows = false
        var handleCalls = 0
        val tasks = mutableListOf<Task>()
        override fun schedule(delayMillis: Long, action: () -> Unit): PreviewAutosaveCancellation? {
            if (schedulingThrows) throw IllegalStateException("injected scheduler failure")
            val task = Task(now + delayMillis, action)
            tasks += task
            return PreviewAutosaveCancellation {
                handleCalls++
                if (handleThrows) throw IllegalStateException("injected cancellation failure")
                task.cancelled = true
            }
        }
        fun advance(millis: Long) {
            now += millis
            tasks.filter { !it.fired && !it.cancelled && it.at <= now }.toList().forEach {
                it.fired = true
                it.action()
            }
        }
    }

    private val id = PreviewDraftId("guest-draft")
    private fun adapter() = PreviewDraftPersistence(LocalDraftStore(root))
    private fun loaded() = (adapter().load() as PreviewDraftLoad.Available).record
    private fun input(title: String, context: String? = null) = PreviewPendingDraft(
        PreviewDraftFields(title), PreviewDraftContext("objective", context), DraftWorkload())
    private fun write(request: PreviewAutosaveRequest) = adapter().save(request.expected,
        request.pending.fields, request.pending.context, request.pending.workload)
    private fun bytes() = Files.walk(root).use { paths -> paths.filter { Files.isRegularFile(it) }.toList()
        .associate { root.relativize(it).toString() to Files.readAllBytes(it).toList() } }

    @Test fun `a scheduler that throws pauses the session without a write or a stuck request`() {
        val scheduler = Scheduler().apply { schedulingThrows = true }
        var ready = 0
        val autosave = PreviewDraftAutosave(scheduler) {
            ready++
            assertTrue(write(it) is PreviewDraftSave.Saved)
        }
        assertEquals(PreviewDraftLoad.Missing, adapter().load())
        val before = bytes()
        val request = PreviewAutosaveRequest(id, null, Any(), input("retry"))
        assertFalse(autosave.schedule(request))
        assertTrue(autosave.isPaused)
        assertEquals(0, ready)
        assertTrue(scheduler.tasks.isEmpty())
        assertEquals(before, bytes())
        assertEquals(PreviewDraftLoad.Missing, adapter().load())
        scheduler.schedulingThrows = false
        assertFalse(autosave.schedule(request))
        assertTrue(scheduler.tasks.isEmpty())
        autosave.resume()
        assertTrue(autosave.schedule(request))
        scheduler.advance(PreviewDraftAutosave.DELAY_MILLIS - 1)
        assertEquals(PreviewDraftLoad.Missing, adapter().load())
        scheduler.advance(1)
        assertEquals(1, ready)
        assertEquals("retry", loaded().fields.title)
    }

    @Test fun `a cancellation handle that throws neither escapes nor revives the retired request`() {
        val scheduler = Scheduler().apply { handleThrows = true }
        val ready = mutableListOf<PreviewAutosaveRequest>()
        val autosave = PreviewDraftAutosave(scheduler) { req ->
            ready += req
            assertTrue(write(req) is PreviewDraftSave.Saved)
        }
        val authority = Any()
        val first = PreviewAutosaveRequest(id, null, authority, input("first"))
        val second = PreviewAutosaveRequest(id, null, authority, input("second"))
        assertTrue(autosave.schedule(first))
        assertTrue(autosave.schedule(second))
        assertEquals(1, scheduler.handleCalls)
        assertEquals(2, scheduler.tasks.size)
        scheduler.tasks[0].action()
        assertTrue(ready.isEmpty())
        scheduler.tasks[1].action()
        assertEquals(1, ready.size)
        assertSame(second, ready.single())
        assertEquals("second", loaded().fields.title)
        val afterSecond = bytes()

        val third = PreviewAutosaveRequest(id, null, authority, input("third"))
        assertTrue(autosave.schedule(third))
        assertEquals(1, scheduler.handleCalls)
        autosave.cancel()
        assertEquals(2, scheduler.handleCalls)
        scheduler.tasks[2].action()
        assertEquals(1, ready.size)

        val fourth = PreviewAutosaveRequest(id, null, authority, input("fourth"))
        assertTrue(autosave.schedule(fourth))
        assertEquals(2, scheduler.handleCalls)
        autosave.close()
        assertEquals(3, scheduler.handleCalls)
        scheduler.tasks[3].action()
        assertEquals(1, ready.size)
        assertFalse(autosave.schedule(PreviewAutosaveRequest(id, null, authority, input("after close"))))
        assertEquals("second", loaded().fields.title)
        assertEquals(afterSecond, bytes())
    }
}
