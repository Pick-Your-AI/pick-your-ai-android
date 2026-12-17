package ai.pickyour.core.analysis

/** Why the screen shows something other than a report. Client-local presentation, not a wire contract. */
enum class AnalysisRecoveryReason {
    NO_DRAFT, NOT_STARTED, LOADING, CANCELLED, OFFLINE, TIMED_OUT, PERMISSION_DENIED,
    UNAVAILABLE_VERSION, INVALID_INPUT, STORAGE_UNAVAILABLE, SERVER_FAILURE,
}

/** What the person may choose. Nothing here runs by itself. */
enum class AnalysisRecoveryAction {
    /** Start the same inputs again with a fresh ticket. Reads only; never writes the draft. */
    RETRY,
    /** Stop waiting for the current attempt. */
    CANCEL,
    /** Return to the entered values, unchanged, so the person can correct them. */
    EDIT_INPUT,
    /** Leave this analysis; the draft and its edits stay as they are. */
    GO_BACK,
}

/** What is missing when retrying the same inputs cannot help. */
enum class AnalysisMissingRequirement { DRAFT, ACCESS, PUBLISHED_VERSION, VALID_INPUT }

/**
 * Recovery for one coordinator snapshot. [attempt] is the exact identity that a retry repeats,
 * so a recovery never moves to newer catalog, ruleset or price data in place of what was asked.
 * No previous report is carried: a failure never shows an older or current result as this one.
 */
class AnalysisRecovery internal constructor(
    val reason: AnalysisRecoveryReason,
    actions: List<AnalysisRecoveryAction>,
    val missing: AnalysisMissingRequirement?,
    val attempt: AnalysisIdentity?,
) {
    val actions: List<AnalysisRecoveryAction> = java.util.Collections.unmodifiableList(ArrayList(actions))

    init {
        require(this.actions.isNotEmpty()) { "Every state needs a usable action" }
        require(this.actions.size == this.actions.toSet().size)
        require(AnalysisRecoveryAction.RETRY !in this.actions || attempt != null)
        // Without a retry, the screen must say what is missing rather than leave a dead end.
        require(AnalysisRecoveryAction.RETRY in this.actions || reason == AnalysisRecoveryReason.LOADING || missing != null)
    }

    override fun toString(): String = "AnalysisRecovery($reason, $actions, $missing)"
}

/** Null only for a succeeded report, which needs no recovery. */
fun analysisRecovery(state: AnalysisState<*>): AnalysisRecovery? = when (state) {
    is AnalysisState.Succeeded<*> -> null
    is AnalysisState.Idle -> if (state.identity == null) {
        recovery(AnalysisRecoveryReason.NO_DRAFT, listOf(AnalysisRecoveryAction.GO_BACK),
            AnalysisMissingRequirement.DRAFT, null)
    } else {
        recovery(AnalysisRecoveryReason.NOT_STARTED, listOf(AnalysisRecoveryAction.RETRY), null, state.identity)
    }
    // A pending attempt always offers a way out, so no state is an indefinite spinner.
    is AnalysisState.Pending -> recovery(AnalysisRecoveryReason.LOADING,
        listOf(AnalysisRecoveryAction.CANCEL, AnalysisRecoveryAction.GO_BACK), null, state.ticket.identity)
    is AnalysisState.Cancelled -> retryable(AnalysisRecoveryReason.CANCELLED, state.ticket.identity)
    is AnalysisState.Failed -> failed(state.failure, state.ticket.identity)
}

private fun failed(failure: AnalysisFailure, attempt: AnalysisIdentity): AnalysisRecovery = when (failure) {
    AnalysisFailure.OFFLINE -> retryable(AnalysisRecoveryReason.OFFLINE, attempt)
    AnalysisFailure.TIMED_OUT -> retryable(AnalysisRecoveryReason.TIMED_OUT, attempt)
    AnalysisFailure.STORAGE_UNAVAILABLE -> retryable(AnalysisRecoveryReason.STORAGE_UNAVAILABLE, attempt)
    AnalysisFailure.SERVICE_UNAVAILABLE -> retryable(AnalysisRecoveryReason.SERVER_FAILURE, attempt)
    // The client has no sign-in flow, so it explains the missing access instead of offering one.
    AnalysisFailure.UNAUTHORIZED -> recovery(AnalysisRecoveryReason.PERMISSION_DENIED,
        listOf(AnalysisRecoveryAction.GO_BACK), AnalysisMissingRequirement.ACCESS, attempt)
    // Repeating the request cannot publish the missing version, and current data must not stand in.
    AnalysisFailure.NOT_FOUND -> recovery(AnalysisRecoveryReason.UNAVAILABLE_VERSION,
        listOf(AnalysisRecoveryAction.GO_BACK), AnalysisMissingRequirement.PUBLISHED_VERSION, attempt)
    AnalysisFailure.INVALID_INPUT -> recovery(AnalysisRecoveryReason.INVALID_INPUT,
        listOf(AnalysisRecoveryAction.EDIT_INPUT, AnalysisRecoveryAction.GO_BACK),
        AnalysisMissingRequirement.VALID_INPUT, attempt)
}

private fun retryable(reason: AnalysisRecoveryReason, attempt: AnalysisIdentity) =
    recovery(reason, listOf(AnalysisRecoveryAction.RETRY, AnalysisRecoveryAction.GO_BACK), null, attempt)

private fun recovery(reason: AnalysisRecoveryReason, actions: List<AnalysisRecoveryAction>,
    missing: AnalysisMissingRequirement?, attempt: AnalysisIdentity?) = AnalysisRecovery(reason, actions, missing, attempt)

/**
 * Starts one retry only if [shown] is still the coordinator's state and it offers RETRY.
 * A second tap, a stale screen or a state that changed underneath returns null and starts nothing,
 * so a recovery never repeats a request the person did not choose again.
 */
fun <R> AnalysisCoordinator<R>.retryFrom(shown: AnalysisState<R>): AnalysisTicket? = synchronized(this) {
    if (snapshot() !== shown) return@synchronized null
    val recovery = analysisRecovery(shown) ?: return@synchronized null
    if (AnalysisRecoveryAction.RETRY !in recovery.actions) return@synchronized null
    start(recovery.attempt ?: return@synchronized null)
}

/** Cancels only the attempt the person saw pending; a newer attempt is left alone. */
fun <R> AnalysisCoordinator<R>.cancelFrom(shown: AnalysisState<R>): Boolean = synchronized(this) {
    val pending = shown as? AnalysisState.Pending ?: return@synchronized false
    snapshot() === shown && cancel(pending.ticket)
}
