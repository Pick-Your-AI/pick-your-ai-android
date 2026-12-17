package ai.pickyour.core.network

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * One explicitly configured HTTPS origin: an exact lower-case ASCII DNS name and a port.
 * IP literals, wildcards, trailing dots, paths and embedded ports are refused, so every
 * admitted connection is checked against a certificate name rather than an address.
 */
class HttpsOrigin private constructor(val host: String, val port: Int) {
    override fun equals(other: Any?) = other is HttpsOrigin && other.host == host && other.port == port
    override fun hashCode() = host.hashCode() * 31 + port
    override fun toString() = "HttpsOrigin($host:$port)"

    companion object {
        private val LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")

        fun of(host: String, port: Int = 443): HttpsOrigin {
            require(port in 1..65_535) { "Origin port is out of range" }
            require(host.length in 1..253 && host.all { it.code in 33..126 }) { "Origin host is not a bounded ASCII name" }
            val lower = host.lowercase(Locale.ROOT)
            val labels = lower.split('.')
            require(labels.all { LABEL.matches(it) }) { "Origin host must be an exact DNS name" }
            // A numeric final label is an IPv4 literal (or ambiguous with one).
            require(!labels.last().all { it.isDigit() }) { "Origin host must not be an IP literal" }
            return HttpsOrigin(lower, port)
        }
    }
}

/** A URL that passed [EndpointPolicy]. Query strings may carry private values, so it never prints them. */
class AdmittedEndpoint internal constructor(val uri: URI, val origin: HttpsOrigin) {
    override fun toString(): String = "AdmittedEndpoint"
}

enum class EndpointRejection { TOO_LONG, MALFORMED, CLEARTEXT_OR_UNSUPPORTED_SCHEME, USER_INFO, FRAGMENT, DISALLOWED_ORIGIN }

sealed interface EndpointDecision {
    class Admitted(val endpoint: AdmittedEndpoint) : EndpointDecision {
        override fun toString() = "Admitted"
    }
    data class Rejected(val reason: EndpointRejection) : EndpointDecision
}

/**
 * Admission for outbound HTTPS requests to an explicitly configured set of origins (#89).
 *
 * This is the network counterpart of the browser-only [ai.pickyour.core.navigation.ExternalLinkPolicy]:
 * HTTPS only (cleartext is refused before any IO), exact origin match, no user info, no fragment,
 * no encoded authority delimiters and no dot segments that would normalise to another path.
 * It performs no DNS or network IO and names no real endpoint; staging and production origins
 * stay unavailable until the #35/#57 handoffs supply them.
 */
class EndpointPolicy(allowedOrigins: Set<HttpsOrigin>, private val maxLength: Int = 2048) {
    private val origins: Set<HttpsOrigin> = allowedOrigins.toSet()

    init {
        require(maxLength in 16..65_536) { "Endpoint length bound is out of range" }
    }

    fun inspect(raw: String): EndpointDecision {
        if (raw.length > maxLength) return reject(EndpointRejection.TOO_LONG)
        // Reject control, space, non-ASCII (homoglyph) and backslash before URI parsing.
        if (raw.isEmpty() || raw.any { it.code !in 33..126 || it == '\\' }) return reject(EndpointRejection.MALFORMED)
        val uri = try { URI(raw) } catch (_: URISyntaxException) { return reject(EndpointRejection.MALFORMED) }
        return inspect(uri)
    }

    internal fun inspect(uri: URI): EndpointDecision {
        val text = uri.toString()
        if (text.length > maxLength) return reject(EndpointRejection.TOO_LONG)
        if (text.isEmpty() || text.any { it.code !in 33..126 || it == '\\' }) return reject(EndpointRejection.MALFORMED)
        if (!uri.isAbsolute || !uri.scheme.equals("https", ignoreCase = true) || uri.isOpaque) {
            return reject(EndpointRejection.CLEARTEXT_OR_UNSUPPORTED_SCHEME)
        }
        if (uri.rawUserInfo != null) return reject(EndpointRejection.USER_INFO)
        if (uri.rawFragment != null) return reject(EndpointRejection.FRAGMENT)
        val host = uri.host ?: return reject(EndpointRejection.DISALLOWED_ORIGIN)
        if (host.endsWith('.')) return reject(EndpointRejection.DISALLOWED_ORIGIN)
        val port = if (uri.port == -1) 443 else uri.port
        val origin = try { HttpsOrigin.of(host, port) } catch (_: IllegalArgumentException) {
            return reject(EndpointRejection.DISALLOWED_ORIGIN)
        }
        if (origin !in origins) return reject(EndpointRejection.DISALLOWED_ORIGIN)
        // Prevent parser disagreement on encoded delimiters and empty ports ("host:").
        val expected = host + if (uri.port == -1) "" else ":${uri.port}"
        if (uri.rawAuthority != expected) return reject(EndpointRejection.DISALLOWED_ORIGIN)
        val path = uri.rawPath ?: ""
        if (path.isNotEmpty() && !path.startsWith('/')) return reject(EndpointRejection.MALFORMED)
        if (uri.normalize().rawPath != uri.rawPath || DOT_SEGMENT.containsMatchIn(path)) {
            return reject(EndpointRejection.MALFORMED)
        }
        return EndpointDecision.Admitted(AdmittedEndpoint(uri, origin))
    }

    private fun reject(reason: EndpointRejection) = EndpointDecision.Rejected(reason)

    private companion object {
        // Percent-encoded dot segments ("%2e%2e") would bypass URI.normalize().
        val DOT_SEGMENT = Regex("(^|/)(\\.|%2[eE]){1,2}(/|$)")
    }
}
