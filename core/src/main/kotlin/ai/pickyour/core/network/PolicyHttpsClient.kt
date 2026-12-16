package ai.pickyour.core.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory

/** Bounded connect, per-read and whole-request deadlines, in milliseconds. */
class TransportTimeouts(val connectMillis: Int = 10_000, val readMillis: Int = 15_000, val totalMillis: Int = 30_000) {
    init {
        require(connectMillis in 1..120_000 && readMillis in 1..120_000 && totalMillis in 1..300_000) { "Timeout is out of range" }
        require(connectMillis <= totalMillis && readMillis <= totalMillis) { "A step timeout exceeds the total deadline" }
    }
}

/** A bounded response. Bodies can hold private content, so only the status and size print. */
class HttpsResponse internal constructor(val status: Int, val contentType: String?, private val bytes: ByteArray) {
    val size: Int get() = bytes.size
    fun body(): ByteArray = bytes.copyOf()
    override fun toString() = "HttpsResponse(status=$status, bytes=${bytes.size})"
}

enum class TransportFailure { ENDPOINT_REJECTED, REDIRECT_REFUSED, TLS_REJECTED, TIMEOUT, RESPONSE_TOO_LARGE, NOT_HTTPS, IO }

/** Outcomes carry fixed codes only: never a URL, header, body or exception message. */
sealed interface TransportResult {
    class Success(val response: HttpsResponse) : TransportResult {
        override fun toString() = "Success($response)"
    }
    data class Failed(
        val failure: TransportFailure,
        val endpointRejection: EndpointRejection? = null,
        val redirectRejection: RedirectRejection? = null,
    ) : TransportResult
}

/**
 * Minimal GET client that enforces [EndpointPolicy], [RedirectPolicy] and [TransportTimeouts] (#89).
 *
 * It uses [HttpsURLConnection], which exists on both the JVM and Android, with the platform's default
 * certificate validation and hostname verification. There is deliberately no public way to replace the
 * trust manager or hostname verifier, disable checks, add headers or send cookies or credentials.
 * Automatic redirects are off; each hop is re-admitted by [RedirectPolicy]. Caches are off.
 *
 * Nothing in the preview app calls this yet: the app has no INTERNET permission and no real endpoints
 * until the #35/#57 handoffs. This is the transport boundary those adapters must use.
 */
class PolicyHttpsClient internal constructor(
    private val endpoints: EndpointPolicy,
    private val redirects: RedirectPolicy,
    private val timeouts: TransportTimeouts,
    private val maxResponseBytes: Int,
    // Test seam that can only narrow trust to supplied anchors; chain and hostname checks still run.
    private val narrowedTrust: SSLSocketFactory?,
    private val clock: () -> Long,
) {
    constructor(
        endpoints: EndpointPolicy,
        redirects: RedirectPolicy,
        timeouts: TransportTimeouts = TransportTimeouts(),
        maxResponseBytes: Int = 1 shl 20,
    ) : this(endpoints, redirects, timeouts, maxResponseBytes, null, System::nanoTime)

    init {
        require(maxResponseBytes in 1..(64 shl 20)) { "Response bound is out of range" }
    }

    fun get(raw: String): TransportResult {
        var endpoint = when (val decision = endpoints.inspect(raw)) {
            is EndpointDecision.Admitted -> decision.endpoint
            is EndpointDecision.Rejected -> return TransportResult.Failed(TransportFailure.ENDPOINT_REJECTED, endpointRejection = decision.reason)
        }
        val deadline = clock() + timeouts.totalMillis * 1_000_000L
        var hops = 0
        while (true) {
            val remaining = remainingMillis(deadline) ?: return TransportResult.Failed(TransportFailure.TIMEOUT)
            val hop = try { exchange(endpoint, remaining, deadline) } catch (failure: TransportFailureSignal) {
                return TransportResult.Failed(failure.failure)
            }
            when (hop) {
                is Hop.Done -> return TransportResult.Success(hop.response)
                is Hop.Redirect -> when (val next = redirects.decide(endpoint, "GET", hop.status, hop.location, hops)) {
                    is RedirectDecision.Follow -> { endpoint = next.endpoint; hops++ }
                    is RedirectDecision.Refuse -> return TransportResult.Failed(TransportFailure.REDIRECT_REFUSED, redirectRejection = next.reason)
                }
            }
        }
    }

    private sealed interface Hop {
        class Done(val response: HttpsResponse) : Hop
        class Redirect(val status: Int, val location: String?) : Hop
    }

    private class TransportFailureSignal(val failure: TransportFailure) : Exception(null, null, false, false)

    private fun exchange(endpoint: AdmittedEndpoint, remainingMillis: Int, deadline: Long): Hop {
        val connection = try { endpoint.uri.toURL().openConnection() } catch (_: IOException) {
            throw TransportFailureSignal(TransportFailure.IO)
        } catch (_: IllegalArgumentException) {
            throw TransportFailureSignal(TransportFailure.IO)
        }
        if (connection !is HttpsURLConnection) throw TransportFailureSignal(TransportFailure.NOT_HTTPS)
        try {
            narrowedTrust?.let { connection.sslSocketFactory = it }
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.allowUserInteraction = false
            connection.doOutput = false
            connection.requestMethod = "GET"
            connection.connectTimeout = minOf(timeouts.connectMillis, remainingMillis)
            connection.readTimeout = minOf(timeouts.readMillis, remainingMillis)
            val status = connection.responseCode
            if (status in 300..399) return Hop.Redirect(status, connection.getHeaderField("Location"))
            val declared = connection.contentLengthLong
            if (declared > maxResponseBytes) throw TransportFailureSignal(TransportFailure.RESPONSE_TOO_LARGE)
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val bytes = stream?.use { readBounded(it, deadline) } ?: ByteArray(0)
            return Hop.Done(HttpsResponse(status, connection.contentType, bytes))
        } catch (signal: TransportFailureSignal) {
            throw signal
        } catch (_: SocketTimeoutException) {
            throw TransportFailureSignal(TransportFailure.TIMEOUT)
        } catch (_: SSLException) {
            throw TransportFailureSignal(TransportFailure.TLS_REJECTED)
        } catch (_: InterruptedIOException) {
            throw TransportFailureSignal(TransportFailure.TIMEOUT)
        } catch (_: IOException) {
            throw TransportFailureSignal(TransportFailure.IO)
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: InputStream, deadline: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            if (remainingMillis(deadline) == null) throw TransportFailureSignal(TransportFailure.TIMEOUT)
            val read = input.read(buffer)
            if (read < 0) return out.toByteArray()
            if (out.size() + read > maxResponseBytes) throw TransportFailureSignal(TransportFailure.RESPONSE_TOO_LARGE)
            out.write(buffer, 0, read)
        }
    }

    private fun remainingMillis(deadline: Long): Int? {
        val left = (deadline - clock()) / 1_000_000L
        return if (left <= 0) null else left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
