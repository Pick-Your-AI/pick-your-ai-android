package ai.pickyour.core.analysis

import java.util.concurrent.CancellationException

/** Thrown by [AnalysisCancellation.throwIfCancelled]; the dispatcher treats it as cancellation, never a failure. */
class AnalysisCancelledException : CancellationException("Analysis cancelled")

/**
 * Cooperative cancellation handed to an adapter for one attempt. Adapters poll [isCancelled] or
 * register [onCancel] to close a stream or abort a transport call. Cancelling only signals; the
 * coordinator separately refuses any late result from the cancelled attempt.
 *
 * Hooks run synchronously on the thread that cancels. For [AnalysisDispatcher] that is the
 * delivery (UI) context, so a hook must be quick and non-blocking: set a flag or call a
 * non-blocking abort, and leave any blocking close to the worker.
 */
class AnalysisCancellation {
    private val listeners = ArrayList<() -> Unit>()

    @Volatile
    private var cancelled = false

    val isCancelled: Boolean get() = cancelled

    /** Runs [listener] once on cancellation, immediately when already cancelled. */
    fun onCancel(listener: () -> Unit) {
        val runNow = synchronized(listeners) {
            if (!cancelled) listeners += listener
            cancelled
        }
        if (runNow) notify(listener)
    }

    fun throwIfCancelled() {
        if (cancelled) throw AnalysisCancelledException()
    }

    internal fun cancel() {
        val pending = synchronized(listeners) {
            if (cancelled) return
            cancelled = true
            listeners.toList().also { listeners.clear() }
        }
        pending.forEach(::notify)
    }

    // A failing abort hook must not stop other hooks or the cancellation itself.
    private fun notify(listener: () -> Unit) {
        try {
            listener()
        } catch (_: Exception) {
        }
    }
}
