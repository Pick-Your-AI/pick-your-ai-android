package ai.pickyour.core.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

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
 * Automatic redirects are off; each hop is re-admitted by a [RedirectPolicy] built from this client's
 * own [EndpointPolicy], so the first request and every hop share one allowlist. Caches are off.
 *
 * Process-wide preconditions: [HttpsURLConnection] still consults `java.net.CookieHandler.getDefault()`
 * and `java.net.Authenticator.setDefault(...)`. The "no cookies or credentials" guarantee holds only
 * while neither is installed in the process (for example, no default `CookieManager`). An adapter that
 * installs one must not rely on this client to keep cookies or credentials off its requests.
 *
 * Deadlines: the connect and per-read timeouts are bounded by the remaining whole-request budget when
 * each hop starts, and the budget is checked before every body read. Because a per-read timeout restarts
 * on every byte, each hop also arms a watchdog for the remaining budget. When it fires it closes the
 * hop's sockets and disconnects the connection, which ends a TLS handshake, status line, header or body
 * read that a slow server keeps alive one byte at a time, and the hop fails with
 * [TransportFailure.TIMEOUT] whatever the connection reported afterwards. The whole request therefore
 * ends close to [TransportTimeouts.totalMillis], up to watchdog scheduling delay.
 *
 * A body shorter or longer than its declared `Content-Length` fails with [TransportFailure.IO], the same
 * as a truncated chunked body.
 *
 * Nothing in the preview app calls this yet: the app has no INTERNET permission and no real endpoints
 * until the #35/#57 handoffs. Whether this transport stays in `core` or moves to a future `:data`
 * module (see modules.toml and the #34 decision) is left to the maintainers.
 */
class PolicyHttpsClient internal constructor(
    private val endpoints: EndpointPolicy,
    private val timeouts: TransportTimeouts,
    private val maxResponseBytes: Int,
    maxRedirects: Int,
    allowCrossOriginRedirects: Boolean,
    // Test seam: trust only these anchor certificates instead of the platform store. The client builds the
    // trust manager itself from the default PKIX algorithm, so chain, validity and hostname checks still run;
    // a caller cannot hand in a trust manager or socket factory that skips them.
    trustAnchors: KeyStore?,
    private val clock: () -> Long,
) {
    constructor(
        endpoints: EndpointPolicy,
        timeouts: TransportTimeouts = TransportTimeouts(),
        maxResponseBytes: Int = 1 shl 20,
        maxRedirects: Int = 3,
        allowCrossOriginRedirects: Boolean = false,
    ) : this(endpoints, timeouts, maxResponseBytes, maxRedirects, allowCrossOriginRedirects, null, System::nanoTime)

    private val redirects = RedirectPolicy(endpoints, maxRedirects, allowCrossOriginRedirects)

    private val sockets: SSLSocketFactory = if (trustAnchors == null) {
        HttpsURLConnection.getDefaultSSLSocketFactory()
    } else {
        require(trustAnchors.aliases().toList().any(trustAnchors::isCertificateEntry)) { "Trust anchors hold no certificate" }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustAnchors) }
        SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory
    }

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
                is Hop.Redirect -> when (val next = redirects.decide(endpoint, hop.status, hop.location, hops)) {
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
        val opened = TrackingSocketFactory(sockets)
        val fired = AtomicBoolean(false)
        val alarm = WATCHDOG.schedule({
            fired.set(true)
            opened.closeAll()
            connection.disconnect()
        }, remainingMillis.toLong(), TimeUnit.MILLISECONDS)
        try {
            connection.sslSocketFactory = opened
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.allowUserInteraction = false
            connection.doOutput = false
            connection.requestMethod = "GET"
            connection.connectTimeout = minOf(timeouts.connectMillis, remainingMillis)
            connection.readTimeout = minOf(timeouts.readMillis, remainingMillis)
            val status = connection.responseCode
            // After the watchdog fires, nothing the connection reports can be trusted.
            if (fired.get()) throw TransportFailureSignal(TransportFailure.TIMEOUT)
            if (status in 300..399) return Hop.Redirect(status, connection.getHeaderField("Location"))
            val declared = connection.contentLengthLong
            if (declared > maxResponseBytes) throw TransportFailureSignal(TransportFailure.RESPONSE_TOO_LARGE)
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val bytes = stream?.use { readBounded(it, deadline) } ?: ByteArray(0)
            if (fired.get()) throw TransportFailureSignal(TransportFailure.TIMEOUT)
            // A clean close before the declared length is a truncated body, not a complete response.
            if (declared >= 0 && bytes.size.toLong() != declared) throw TransportFailureSignal(TransportFailure.IO)
            return Hop.Done(HttpsResponse(status, connection.contentType, bytes))
        } catch (signal: TransportFailureSignal) {
            throw if (fired.get()) TransportFailureSignal(TransportFailure.TIMEOUT) else signal
        } catch (failure: IOException) {
            throw TransportFailureSignal(if (fired.get()) TransportFailure.TIMEOUT else classify(failure))
        } catch (failure: RuntimeException) {
            // A disconnect from the watchdog can surface as an unchecked exception on some platforms.
            if (fired.get()) throw TransportFailureSignal(TransportFailure.TIMEOUT)
            throw failure
        } finally {
            alarm.cancel(false)
            connection.disconnect()
            opened.closeAll()
        }
    }

    private fun classify(failure: IOException): TransportFailure = when (failure) {
        is SocketTimeoutException -> TransportFailure.TIMEOUT
        is SSLException -> TransportFailure.TLS_REJECTED
        is InterruptedIOException -> TransportFailure.TIMEOUT
        else -> TransportFailure.IO
    }

    /** Delegates to the trust-checked factory and remembers each socket so the watchdog can close it. */
    private class TrackingSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        private val sockets = CopyOnWriteArrayList<Socket>()
        private val closed = AtomicBoolean(false)

        fun closeAll() {
            closed.set(true)
            sockets.forEach { runCatching { it.close() } }
        }

        private fun <T : Socket> track(socket: T): T {
            sockets += socket
            if (closed.get()) runCatching { socket.close() }
            return socket
        }

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun createSocket(): Socket = track(delegate.createSocket())
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            track(s)
            return track(delegate.createSocket(s, host, port, autoClose))
        }
        override fun createSocket(host: String, port: Int): Socket = track(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            track(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = track(delegate.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            track(delegate.createSocket(address, port, localAddress, localPort))
    }

    private companion object {
        /** One shared daemon thread arms per-hop deadlines; cancelled alarms are removed at once. */
        val WATCHDOG = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "policy-https-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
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
