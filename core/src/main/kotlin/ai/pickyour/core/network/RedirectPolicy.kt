package ai.pickyour.core.network

import java.net.URI
import java.net.URISyntaxException

enum class RedirectRejection { NOT_A_REDIRECT, MISSING_LOCATION, TOO_MANY_REDIRECTS, METHOD_NOT_REPLAYABLE, DISALLOWED_TARGET, CROSS_ORIGIN }

sealed interface RedirectDecision {
    class Follow(val endpoint: AdmittedEndpoint, val method: String) : RedirectDecision {
        override fun toString() = "Follow($method)"
    }
    data class Refuse(val reason: RedirectRejection) : RedirectDecision
}

/**
 * Decides each redirect hop independently; nothing is followed automatically.
 *
 * Only safe, body-free methods (GET, HEAD) are replayed. Every target is resolved against the
 * current endpoint and must pass the same [EndpointPolicy] again, so an HTTPS to HTTP downgrade,
 * user info, a fragment or an unlisted origin are refused. By default the target must also keep
 * the current origin; a cross-origin hop between two allowlisted origins needs [allowCrossOrigin].
 */
class RedirectPolicy(
    private val endpoints: EndpointPolicy,
    val maxRedirects: Int = 3,
    private val allowCrossOrigin: Boolean = false,
) {
    init {
        require(maxRedirects in 0..10) { "Redirect bound is out of range" }
    }

    fun decide(from: AdmittedEndpoint, method: String, status: Int, location: String?, redirectsSoFar: Int): RedirectDecision {
        if (status !in REDIRECT_STATUSES) return RedirectDecision.Refuse(RedirectRejection.NOT_A_REDIRECT)
        if (location.isNullOrEmpty()) return RedirectDecision.Refuse(RedirectRejection.MISSING_LOCATION)
        if (redirectsSoFar >= maxRedirects) return RedirectDecision.Refuse(RedirectRejection.TOO_MANY_REDIRECTS)
        if (method !in REPLAYABLE) return RedirectDecision.Refuse(RedirectRejection.METHOD_NOT_REPLAYABLE)
        if (location.any { it.code !in 33..126 || it == '\\' }) return RedirectDecision.Refuse(RedirectRejection.DISALLOWED_TARGET)
        val target = try { from.uri.resolve(URI(location)) } catch (_: URISyntaxException) {
            return RedirectDecision.Refuse(RedirectRejection.DISALLOWED_TARGET)
        } catch (_: IllegalArgumentException) {
            return RedirectDecision.Refuse(RedirectRejection.DISALLOWED_TARGET)
        }
        val admitted = when (val decision = endpoints.inspect(target)) {
            is EndpointDecision.Admitted -> decision.endpoint
            is EndpointDecision.Rejected -> return RedirectDecision.Refuse(RedirectRejection.DISALLOWED_TARGET)
        }
        if (!allowCrossOrigin && admitted.origin != from.origin) return RedirectDecision.Refuse(RedirectRejection.CROSS_ORIGIN)
        return RedirectDecision.Follow(admitted, method)
    }

    private companion object {
        val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        val REPLAYABLE = setOf("GET", "HEAD")
    }
}
