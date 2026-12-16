package ai.pickyour.core.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class RedirectPolicyTest {
    private val endpoints = EndpointPolicy(setOf(HttpsOrigin.of("api.example.com"), HttpsOrigin.of("files.example.com")))
    private val redirects = RedirectPolicy(endpoints)
    private val from = (endpoints.inspect("https://api.example.com/v1/builds?page=1") as EndpointDecision.Admitted).endpoint

    private fun refusal(location: String?, status: Int = 302, hops: Int = 0, policy: RedirectPolicy = redirects) =
        (policy.decide(from, status, location, hops) as? RedirectDecision.Refuse)?.reason

    @Test fun `same origin relative and absolute targets are re-admitted`() {
        mapOf(
            "/v2/builds" to "https://api.example.com/v2/builds",
            "next?page=2" to "https://api.example.com/v1/next?page=2",
            "https://api.example.com/v3" to "https://api.example.com/v3",
        ).forEach { (location, expected) ->
            listOf(301, 302, 303, 307, 308).forEach { status ->
                val follow = redirects.decide(from, status, location, 0) as RedirectDecision.Follow
                assertEquals(expected, follow.endpoint.uri.toString())
            }
        }
        assertEquals("https://api.example.com/v2", (redirects.decide(from, 307, "/v2", 2) as RedirectDecision.Follow).endpoint.uri.toString())
    }

    @Test fun `downgrade foreign origin user info and fragment targets are refused`() {
        listOf(
            "http://api.example.com/v1", "//attacker.test/", "https://attacker.test/", "https://api.example.com@attacker.test/",
            "https://api.example.com:444/", "/v1#frag", "javascript:alert(1)", "file:///etc/hosts", "/v1/../../admin",
            "https://api.example.com\\@attacker.test/", "/v1\r\nSet-Cookie: a=b", "https://аpi.example.com/", "http://",
        ).forEach { assertEquals(RedirectRejection.DISALLOWED_TARGET, refusal(it), it) }
    }

    @Test fun `allowlisted cross origin hops need explicit opt in`() {
        assertEquals(RedirectRejection.CROSS_ORIGIN, refusal("https://files.example.com/a"))
        val crossing = RedirectPolicy(endpoints, allowCrossOrigin = true)
        assertEquals("https://files.example.com/a",
            (crossing.decide(from, 302, "https://files.example.com/a", 0) as RedirectDecision.Follow).endpoint.uri.toString())
        assertEquals(RedirectRejection.DISALLOWED_TARGET, refusal("https://attacker.test/", policy = crossing))
    }

    @Test fun `hop count statuses and missing locations are bounded`() {
        assertEquals(RedirectRejection.TOO_MANY_REDIRECTS, refusal("/v2", hops = 3))
        assertEquals(RedirectRejection.TOO_MANY_REDIRECTS, refusal("/v2", policy = RedirectPolicy(endpoints, maxRedirects = 0)))
        listOf(200, 300, 304, 305, 306, 309, 404).forEach { assertEquals(RedirectRejection.NOT_A_REDIRECT, refusal("/v2", status = it), "$it") }
        assertEquals(RedirectRejection.MISSING_LOCATION, refusal(null))
        assertEquals(RedirectRejection.MISSING_LOCATION, refusal(""))
        listOf(-1, 11).forEach { assertThrows(IllegalArgumentException::class.java) { RedirectPolicy(endpoints, maxRedirects = it) } }
    }

    @Test fun `decisions never print the target`() {
        val follow = redirects.decide(from, 302, "/v2?token=secret", 0)
        assertFalse(follow.toString().contains("secret"))
        assertFalse(redirects.decide(from, 302, "https://attacker.test/?token=secret", 0).toString().contains("secret"))
    }
}
