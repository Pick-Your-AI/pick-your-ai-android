package ai.pickyour.core.analysis

import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.CharacterCodingException
import java.nio.file.NoSuchFileException
import java.util.concurrent.TimeoutException

/**
 * Which side of the boundary an adapter sits on. Preview and local adapters read app-private
 * storage or packaged assets; remote adapters use a transport. The kind only chooses how an
 * otherwise unclassified error is reported; it never grants network or storage access.
 */
enum class AdapterKind { STORAGE, TRANSPORT }

/**
 * An adapter's explicit, already classified failure, for example an HTTP 401 mapped to
 * UNAUTHORIZED. It carries no message, cause or stack trace, so no backend text can travel
 * through it into state, logs or product copy.
 */
class ClassifiedFailureException(val failure: AnalysisFailure) :
    Exception(null, null, false, false) {
    override val message: String? get() = null
    override fun toString(): String = "ClassifiedFailureException($failure)"
}

/**
 * The one documented typed failure boundary for asynchronous storage and transport work.
 * Every adapter exception becomes one finite [AnalysisFailure]; throwable text, causes and
 * backend messages are dropped here and never reach UI state. Errors (out of memory, linkage)
 * are not exceptions and propagate unchanged. Cancellation is not a failure: callers check
 * cancellation before classifying.
 */
object AnalysisFailureBoundary {
    fun classify(kind: AdapterKind, error: Exception): AnalysisFailure = when (error) {
        is ClassifiedFailureException -> error.failure
        is SocketTimeoutException, is TimeoutException -> AnalysisFailure.TIMED_OUT
        is UnknownHostException, is ConnectException, is NoRouteToHostException ->
            if (kind == AdapterKind.TRANSPORT) AnalysisFailure.OFFLINE else AnalysisFailure.STORAGE_UNAVAILABLE
        is NoSuchFileException, is FileNotFoundException -> AnalysisFailure.NOT_FOUND
        is CharacterCodingException -> AnalysisFailure.INVALID_INPUT
        is SecurityException ->
            if (kind == AdapterKind.TRANSPORT) AnalysisFailure.UNAUTHORIZED else AnalysisFailure.STORAGE_UNAVAILABLE
        is IOException -> unavailable(kind)
        // An unexpected adapter exception still fails closed with a typed, text-free state.
        else -> unavailable(kind)
    }

    private fun unavailable(kind: AdapterKind): AnalysisFailure =
        if (kind == AdapterKind.TRANSPORT) AnalysisFailure.SERVICE_UNAVAILABLE else AnalysisFailure.STORAGE_UNAVAILABLE
}
