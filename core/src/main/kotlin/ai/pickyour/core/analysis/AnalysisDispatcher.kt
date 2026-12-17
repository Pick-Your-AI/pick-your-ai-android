package ai.pickyour.core.analysis

import java.util.IdentityHashMap
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * One interchangeable adapter: preview fixtures, local storage or a remote transport. It runs
 * only on the dispatcher's worker, never on the delivery (UI) context. It returns an immutable
 * report or throws; [AnalysisFailureBoundary] classifies the exception. It must not mutate UI
 * state or the coordinator, and it owns no compatibility or revision authority.
 */
fun interface AnalysisSource<R> {
    fun load(identity: AnalysisIdentity, cancellation: AnalysisCancellation): R
}

/**
 * Connects an [AnalysisCoordinator] to a worker executor and a delivery executor.
 *
 * - [request], [cancel] and [close] are called on the delivery context, normally the UI thread.
 * - [AnalysisSource.load] runs only on [worker]; running it on the delivery context fails fast.
 * - Results return through [delivery] and change state only while their opaque ticket is still
 *   current, so superseded, cancelled or closed work cannot overwrite the visible state.
 * - A newer request cancels the older attempt's [AnalysisCancellation], so transports can abort.
 *   Its hooks run on the delivery context, so they must not block.
 * - [observer] receives a coordinator snapshot on the delivery context after every accepted
 *   transition, outside the dispatcher's lock, and never after [close]. An observer that throws
 *   does not stop the request from being scheduled.
 * - An adapter Error is rethrown on the worker after the attempt is ended as a typed failure.
 *
 * The dispatcher performs no retries, scheduling of its own, persistence or logging.
 */
class AnalysisDispatcher<R>(
    private val coordinator: AnalysisCoordinator<R>,
    private val source: AnalysisSource<R>,
    private val kind: AdapterKind,
    private val worker: Executor,
    private val delivery: Executor,
    private val onDeliveryContext: () -> Boolean,
    private val observer: (AnalysisState<R>) -> Unit,
) {
    private val lock = Any()
    private val inFlight = IdentityHashMap<AnalysisTicket, AnalysisCancellation>()
    private var closed = false

    /** Starts a new attempt for [identity]. Returns null after [close]. */
    fun request(identity: AnalysisIdentity): AnalysisTicket? {
        requireDeliveryContext()
        val cancellation = AnalysisCancellation()
        val ticket: AnalysisTicket
        val superseded: List<AnalysisCancellation>
        val pending: AnalysisState<R>
        synchronized(lock) {
            if (closed) return null
            ticket = coordinator.start(identity)
            superseded = inFlight.values.toList()
            inFlight.clear()
            inFlight[ticket] = cancellation
            pending = coordinator.snapshot()
        }
        superseded.forEach { it.cancel() }
        // Scheduling still happens when the observer throws, so the ticket cannot stay Pending.
        try {
            observer(pending)
        } finally {
            schedule(ticket, cancellation)
        }
        return ticket
    }

    private fun schedule(ticket: AnalysisTicket, cancellation: AnalysisCancellation) {
        try {
            worker.execute { work(ticket, cancellation) }
        } catch (error: RuntimeException) {
            // A shut-down worker, or one that ran the work inline and tripped the context guard,
            // ends as a typed failure, never a hung Pending state. The guard still fails fast.
            complete(ticket, cancellation, Outcome.Failed(unavailable(kind)))
            if (error !is RejectedExecutionException) throw error
        }
    }

    /** Cancels [ticket] when it is still the current attempt. A stale ticket changes nothing. */
    fun cancel(ticket: AnalysisTicket): Boolean {
        requireDeliveryContext()
        val cancellation: AnalysisCancellation
        val accepted: Boolean
        val state: AnalysisState<R>
        synchronized(lock) {
            if (closed) return false
            cancellation = inFlight.remove(ticket) ?: return false
            accepted = coordinator.cancel(ticket)
            state = coordinator.snapshot()
        }
        cancellation.cancel()
        if (accepted) observer(state)
        return accepted
    }

    /** Ends the owner's lifetime: cancels all work, clears state and silences the observer. */
    fun close() {
        requireDeliveryContext()
        val pending: List<AnalysisCancellation>
        synchronized(lock) {
            if (closed) return
            closed = true
            pending = inFlight.values.toList()
            inFlight.clear()
            coordinator.clear()
        }
        pending.forEach { it.cancel() }
    }

    private fun work(ticket: AnalysisTicket, cancellation: AnalysisCancellation) {
        check(!onDeliveryContext()) { "Analysis sources must not run on the delivery context" }
        if (cancellation.isCancelled) return
        val outcome = try {
            Outcome.Succeeded(source.load(ticket.identity, cancellation))
        } catch (_: CancellationException) {
            if (cancellation.isCancelled) return
            // An adapter cannot cancel on its own; a stray cancellation must not leave Pending forever.
            Outcome.Failed(unavailable(kind))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            if (cancellation.isCancelled) return
            Outcome.Failed(unavailable(kind))
        } catch (error: Exception) {
            if (cancellation.isCancelled) return
            Outcome.Failed(AnalysisFailureBoundary.classify(kind, error))
        } catch (error: Throwable) {
            // An Error is not classified or swallowed, but the attempt must still end.
            if (!cancellation.isCancelled) runCatching {
                delivery.execute { complete(ticket, cancellation, Outcome.Failed(unavailable(kind))) }
            }
            throw error
        }
        if (cancellation.isCancelled) return
        try {
            delivery.execute { complete(ticket, cancellation, outcome) }
        } catch (_: RejectedExecutionException) {
            // The delivery context is gone; nothing may observe this result.
        }
    }

    private fun complete(ticket: AnalysisTicket, cancellation: AnalysisCancellation, outcome: Outcome<R>) {
        val state = synchronized(lock) {
            if (closed || inFlight[ticket] !== cancellation) return
            inFlight.remove(ticket)
            val accepted = when (outcome) {
                is Outcome.Succeeded -> coordinator.succeed(ticket, outcome.report)
                is Outcome.Failed -> coordinator.fail(ticket, outcome.failure)
            }
            if (!accepted) return
            coordinator.snapshot()
        }
        // Outside the lock, so an observer may call request, cancel or close.
        observer(state)
    }

    private fun requireDeliveryContext() =
        check(onDeliveryContext()) { "Dispatcher calls belong on the delivery context" }

    private fun unavailable(kind: AdapterKind): AnalysisFailure =
        if (kind == AdapterKind.TRANSPORT) AnalysisFailure.SERVICE_UNAVAILABLE else AnalysisFailure.STORAGE_UNAVAILABLE

    private sealed interface Outcome<out R> {
        class Succeeded<R>(val report: R) : Outcome<R>
        class Failed(val failure: AnalysisFailure) : Outcome<Nothing>
    }
}
