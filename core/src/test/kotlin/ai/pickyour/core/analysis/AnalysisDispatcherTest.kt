package ai.pickyour.core.analysis

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Deterministic controlled-adapter checks for the asynchronous boundary. The test thread plays
 * the UI (delivery) context; worker tasks run on a separate named thread.
 */
class AnalysisDispatcherTest {
    private val ui = Thread.currentThread()
    private val delivery = QueueExecutor()
    private val worker = QueueExecutor()
    private val observed = mutableListOf<AnalysisState<String>>()
    private val observerThreads = mutableListOf<Thread>()
    private val pool = Executors.newCachedThreadPool { Thread(it, WORKER_NAME) }

    @AfterEach
    fun stopPool() {
        pool.shutdownNow()
    }

    @Test
    fun successRunsTheSourceOnTheWorkerAndDeliversOnTheUiContext() {
        val source = ControlledSource { identity, _ -> "report ${identity.revision}" }
        val dispatcher = dispatcher(source)

        val ticket = dispatcher.request(identity(1))!!
        assertEquals(listOf(AnalysisState.Pending(ticket)), observed)
        assertTrue(source.threads.isEmpty(), "no source work before the worker runs")

        drainWorker()
        assertEquals(listOf(WORKER_NAME), source.threads)
        assertEquals(1, observed.size, "worker results are not visible until delivery")

        delivery.runAll()
        assertEquals(AnalysisState.Succeeded(ticket, "report 1"), observed.last())
        assertTrue(observerThreads.all { it === ui })
    }

    @Test
    fun failuresCrossTheTypedBoundaryWithoutBackendText() {
        val source = ControlledSource { _, _ -> throw UnknownHostException("api.internal secret-token") }
        val dispatcher = dispatcher(source, AdapterKind.TRANSPORT)

        val ticket = dispatcher.request(identity(1))!!
        drainWorker()
        delivery.runAll()

        val failed = observed.last() as AnalysisState.Failed
        assertSame(ticket, failed.ticket)
        assertEquals(AnalysisFailure.OFFLINE, failed.failure)
        assertFalse(observed.joinToString().contains("secret-token"))
    }

    @Test
    fun failureThenExplicitRetryGetsAFreshTicketAndSucceeds() {
        var attempt = 0
        val source = ControlledSource { _, _ -> if (attempt++ == 0) throw IOException("down") else "recovered" }
        val dispatcher = dispatcher(source)

        val first = dispatcher.request(identity(1))!!
        drainWorker(); delivery.runAll()
        assertEquals(AnalysisState.Failed(first, AnalysisFailure.STORAGE_UNAVAILABLE), observed.last())
        assertEquals(1, source.threads.size, "no automatic retry")

        val retry = dispatcher.request(identity(1))!!
        assertTrue(retry.sequence > first.sequence)
        drainWorker(); delivery.runAll()
        assertEquals(AnalysisState.Succeeded(retry, "recovered"), observed.last())
    }

    @Test
    fun outOfOrderOlderResponseCannotOverwriteTheNewerResult() {
        val olderStarted = CountDownLatch(1)
        val releaseOlder = CountDownLatch(1)
        val olderCancelled = CountDownLatch(1)
        val source = ControlledSource { identity, cancellation ->
            if (identity.revision == 1L) {
                cancellation.onCancel { olderCancelled.countDown() }
                olderStarted.countDown()
                assertTrue(releaseOlder.await(5, TimeUnit.SECONDS))
                "older"
            } else {
                "newer"
            }
        }
        val queue = QueueExecutor()
        val dispatcher = dispatcher(source, worker = pool, delivery = queue)

        dispatcher.request(identity(1))
        assertTrue(olderStarted.await(5, TimeUnit.SECONDS))
        val newer = dispatcher.request(identity(2))!!
        assertTrue(olderCancelled.await(5, TimeUnit.SECONDS), "superseded transport is told to stop")
        awaitDeliveries(queue, 1)
        queue.runAll()
        assertEquals(AnalysisState.Succeeded(newer, "newer"), observed.last())

        // The older adapter ignores its cancellation and answers late.
        releaseOlder.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        queue.runAll()
        assertEquals(AnalysisState.Succeeded(newer, "newer"), observed.last())
        assertFalse(observed.any { it is AnalysisState.Succeeded && it.report == "older" })
    }

    @Test
    fun aLateCompletionForASupersededTicketIsRejectedAtDelivery() {
        val source = ControlledSource { identity, _ -> "report ${identity.revision}" }
        val dispatcher = dispatcher(source)

        dispatcher.request(identity(1))
        drainWorker() // completes revision 1 on the worker; its delivery is still queued
        val newer = dispatcher.request(identity(2))!!
        delivery.runAll() // the older delivery arrives after the newer request
        assertEquals(AnalysisState.Pending(newer), observed.last())

        drainWorker(); delivery.runAll()
        assertEquals(AnalysisState.Succeeded(newer, "report 2"), observed.last())
    }

    @Test
    fun cancellationBeforeWorkStartsSkipsTheSourceEntirely() {
        val source = ControlledSource { _, _ -> "unused" }
        val dispatcher = dispatcher(source)

        val ticket = dispatcher.request(identity(1))!!
        assertTrue(dispatcher.cancel(ticket))
        assertEquals(AnalysisState.Cancelled(ticket), observed.last())

        drainWorker(); delivery.runAll()
        assertTrue(source.threads.isEmpty())
        assertEquals(AnalysisState.Cancelled(ticket), observed.last())
        assertFalse(dispatcher.cancel(ticket), "a second cancel changes nothing")
    }

    @Test
    fun cancellationDuringWorkSignalsTheAdapterAndRejectsItsLateResult() {
        val cancelled = AtomicReference<AnalysisCancellation>()
        val source = ControlledSource { _, cancellation ->
            cancelled.set(cancellation)
            "late"
        }
        val dispatcher = dispatcher(source)

        val ticket = dispatcher.request(identity(1))!!
        drainWorker()
        assertFalse(cancelled.get().isCancelled)
        assertTrue(dispatcher.cancel(ticket))
        assertTrue(cancelled.get().isCancelled)

        delivery.runAll()
        assertEquals(AnalysisState.Cancelled(ticket), observed.last())
    }

    @Test
    fun strayAdapterCancellationBecomesATypedFailureInsteadOfAHang() {
        val source = ControlledSource { _, _ -> throw AnalysisCancelledException() }
        val dispatcher = dispatcher(source)

        val ticket = dispatcher.request(identity(1))!!
        drainWorker(); delivery.runAll()
        assertEquals(AnalysisState.Failed(ticket, AnalysisFailure.STORAGE_UNAVAILABLE), observed.last())
    }

    @Test
    fun staleCancelCannotCancelTheNewerRequest() {
        val dispatcher = dispatcher(ControlledSource { _, _ -> "ok" })

        val old = dispatcher.request(identity(1))!!
        val newer = dispatcher.request(identity(2))!!
        assertFalse(dispatcher.cancel(old))
        assertEquals(AnalysisState.Pending(newer), observed.last())
    }

    @Test
    fun closeEndsTheOwnerLifetimeAndSilencesLaterDeliveries() {
        val seen = AtomicReference<AnalysisCancellation>()
        val coordinator = AnalysisCoordinator<String>()
        val dispatcher = dispatcher(ControlledSource { _, c -> seen.set(c); "after close" }, coordinator = coordinator)

        dispatcher.request(identity(1))
        drainWorker()
        val before = observed.size
        dispatcher.close()
        delivery.runAll()

        assertTrue(seen.get().isCancelled)
        assertEquals(before, observed.size, "no observer call after close")
        assertEquals(AnalysisState.Idle(null), coordinator.snapshot())
        assertNull(dispatcher.request(identity(2)))
    }

    @Test
    fun sourceWorkOnTheUiContextFailsFastBeforeAnyIo() {
        val source = ControlledSource { _, _ -> "must not run" }
        val dispatcher = dispatcher(source, worker = Executor { it.run() })

        assertThrows(IllegalStateException::class.java) { dispatcher.request(identity(1)) }
        assertTrue(source.threads.isEmpty())
        val failed = observed.last()
        assertTrue(failed is AnalysisState.Failed, "the guard ends the attempt instead of leaving it Pending")
        assertEquals(AnalysisFailure.STORAGE_UNAVAILABLE, (failed as AnalysisState.Failed).failure)
    }

    @Test
    fun dispatcherCallsOffTheUiContextAreRefused() {
        val dispatcher = dispatcher(ControlledSource { _, _ -> "ok" })
        val error = AtomicReference<Throwable>()
        val thread = Thread { error.set(runCatching { dispatcher.request(identity(1)) }.exceptionOrNull()) }
        thread.start(); thread.join()
        assertTrue(error.get() is IllegalStateException)
        assertTrue(observed.isEmpty())
    }

    @Test
    fun aShutDownWorkerBecomesATypedFailureInsteadOfAHungPendingState() {
        val rejecting = Executor { throw RejectedExecutionException("worker gone") }
        val dispatcher = dispatcher(ControlledSource { _, _ -> "unused" }, worker = rejecting)

        val ticket = dispatcher.request(identity(1))!!
        assertEquals(AnalysisState.Failed(ticket, AnalysisFailure.STORAGE_UNAVAILABLE), observed.last())
    }

    @Test
    fun anAdapterErrorEndsTheAttemptAndStillReachesTheWorker() {
        val dispatcher = dispatcher(ControlledSource { _, _ -> throw NotImplementedError("adapter.internal stub") })
        val ticket = dispatcher.request(identity(1))!!

        assertThrows(NotImplementedError::class.java) { drainWorker() }
        delivery.runAll()

        assertEquals(AnalysisState.Failed(ticket, AnalysisFailure.STORAGE_UNAVAILABLE), observed.last())
        assertSame(ui, observerThreads.last())
    }

    @Test
    fun aCancelledAttemptWhoseAdapterErrorsDeliversNothing() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val escaped = AtomicReference<Throwable>()
        val source = ControlledSource { _, _ ->
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            throw NotImplementedError()
        }
        val running = Executor { command ->
            pool.execute {
                try {
                    command.run()
                } catch (error: Throwable) {
                    escaped.set(error)
                } finally {
                    finished.countDown()
                }
            }
        }
        val dispatcher = dispatcher(source, worker = running)
        val ticket = dispatcher.request(identity(1))!!
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertTrue(dispatcher.cancel(ticket))
        release.countDown()

        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertTrue(escaped.get() is NotImplementedError, "the Error still reaches the worker")
        assertEquals(0, delivery.size())
        assertEquals(AnalysisState.Cancelled(ticket), observed.last())
    }

    @Test
    fun anInlineWorkerThatThrowsOtherThanRejectionStillEndsTheAttempt() {
        val broken = Executor { throw IllegalArgumentException("executor.internal misconfigured") }
        val dispatcher = dispatcher(ControlledSource { _, _ -> "unused" }, worker = broken)

        assertThrows(IllegalArgumentException::class.java) { dispatcher.request(identity(1)) }
        val failed = observed.last()
        assertTrue(failed is AnalysisState.Failed)
        assertEquals(AnalysisFailure.STORAGE_UNAVAILABLE, (failed as AnalysisState.Failed).failure)
    }

    @Test
    fun aThrowingObserverDoesNotLeaveTheRequestUnscheduled() {
        var throwOnce = true
        val dispatcher = AnalysisDispatcher(
            AnalysisCoordinator(), ControlledSource { _, _ -> "ready" }, AdapterKind.STORAGE, worker, delivery,
            { Thread.currentThread() === ui },
        ) {
            observed += it
            if (throwOnce) {
                throwOnce = false
                throw IllegalStateException("screen.internal render bug")
            }
        }

        assertThrows(IllegalStateException::class.java) { dispatcher.request(identity(1)) }
        assertEquals(1, worker.size())
        drainWorker()
        delivery.runAll()

        val done = observed.last()
        assertTrue(done is AnalysisState.Succeeded)
        assertEquals("ready", (done as AnalysisState.Succeeded).report)
    }

    @Test
    fun anObserverCanStartTheNextRequestFromADelivery() {
        lateinit var dispatcher: AnalysisDispatcher<String>
        val started = mutableListOf<AnalysisTicket?>()
        dispatcher = AnalysisDispatcher(
            AnalysisCoordinator(), ControlledSource { identity, _ -> "r${identity.revision}" }, AdapterKind.STORAGE,
            worker, delivery, { Thread.currentThread() === ui },
        ) {
            observed += it
            if (it is AnalysisState.Succeeded && started.isEmpty()) started += dispatcher.request(identity(2))
        }

        dispatcher.request(identity(1))
        drainWorker()
        delivery.runAll()
        drainWorker()
        delivery.runAll()

        assertEquals(1, started.size)
        val done = observed.last()
        assertTrue(done is AnalysisState.Succeeded)
        assertEquals("r2", (done as AnalysisState.Succeeded).report)
    }

    private fun dispatcher(
        source: AnalysisSource<String>,
        kind: AdapterKind = AdapterKind.STORAGE,
        worker: Executor = this.worker,
        delivery: Executor = this.delivery,
        coordinator: AnalysisCoordinator<String> = AnalysisCoordinator(),
    ) = AnalysisDispatcher(coordinator, source, kind, worker, delivery, { Thread.currentThread() === ui }) {
        observed += it
        observerThreads += Thread.currentThread()
    }

    private fun drainWorker() {
        val failure = AtomicReference<Throwable>()
        val thread = Thread({ failure.set(runCatching { worker.runAll() }.exceptionOrNull()) }, WORKER_NAME)
        thread.start()
        thread.join(5_000)
        failure.get()?.let { throw it }
    }

    private fun awaitDeliveries(queue: QueueExecutor, count: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (queue.size() < count) {
            check(System.nanoTime() < deadline) { "delivery did not arrive" }
            Thread.sleep(5)
        }
    }

    private fun identity(revision: Long) = AnalysisIdentity("draft", revision, "catalog", "graph", "rules", "prices")

    private class ControlledSource(
        private val answer: (AnalysisIdentity, AnalysisCancellation) -> String,
    ) : AnalysisSource<String> {
        val threads: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

        override fun load(identity: AnalysisIdentity, cancellation: AnalysisCancellation): String {
            threads += Thread.currentThread().name
            return answer(identity, cancellation)
        }
    }

    private class QueueExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            synchronized(tasks) { tasks.addLast(command) }
        }

        fun size(): Int = synchronized(tasks) { tasks.size }

        fun runAll() {
            while (true) {
                val next = synchronized(tasks) { tasks.removeFirstOrNull() } ?: return
                next.run()
            }
        }
    }

    private companion object {
        const val WORKER_NAME = "analysis-worker"
    }
}
