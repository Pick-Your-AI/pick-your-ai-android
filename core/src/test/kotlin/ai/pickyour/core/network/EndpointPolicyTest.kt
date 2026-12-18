package ai.pickyour.core.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EndpointPolicyTest {
    private val policy = EndpointPolicy(setOf(HttpsOrigin.of("api.example.com"), HttpsOrigin.of("cdn.example.com", 8443)))

    private fun reason(raw: String) = (policy.inspect(raw) as? EndpointDecision.Rejected)?.reason

    @Test fun `admits exact configured https origins and keeps the destination`() {
        listOf(
            "https://api.example.com/v1/builds?page=2", "HTTPS://API.EXAMPLE.COM/", "https://api.example.com:443/v1",
            "https://api.example.com", "https://cdn.example.com:8443/asset",
        ).forEach {
            val admitted = (policy.inspect(it) as EndpointDecision.Admitted).endpoint
            assertEquals(it, admitted.uri.toString())
            assertEquals("AdmittedEndpoint", admitted.toString())
        }
    }

    @Test fun `cleartext and non-network schemes are refused before any io`() {
        listOf(
            "http://api.example.com/", "HTTP://api.example.com/", "ws://api.example.com/", "wss://api.example.com/",
            "ftp://api.example.com/", "file:///data/data/ai.pickyour.android.preview/files/x", "content://api.example.com/x",
            "javascript:alert(1)", "data:text/plain,x", "intent://api.example.com/", "//api.example.com/", "https:api.example.com",
            "/v1/builds",
        ).forEach { assertEquals(EndpointRejection.CLEARTEXT_OR_UNSUPPORTED_SCHEME, reason(it), it) }
    }

    @Test fun `hostile authorities cannot reach another origin`() {
        listOf(
            "https://api.example.com.attacker.test/", "https://attacker-api.example.com/", "https://attacker.test/api.example.com",
            "https://api.example.com:444/", "https://cdn.example.com/", "https://api.example.com./", "https://api.example.com:/",
            "https://api%2eexample.com/", "https://api.example.com%40attacker.test/", "https://127.0.0.1/", "https://[::1]/",
            "https://localhost/", "https://api.example.com:0443/",
        ).forEach { assertTrue(policy.inspect(it) is EndpointDecision.Rejected, it) }
        assertEquals(EndpointRejection.USER_INFO, reason("https://api.example.com@attacker.test/"))
        assertEquals(EndpointRejection.USER_INFO, reason("https://user:secret@api.example.com/"))
        assertEquals(EndpointRejection.FRAGMENT, reason("https://api.example.com/v1#token=secret"))
    }

    @Test fun `ambiguous characters and dot segments are malformed`() {
        listOf(
            "https://api.example.com\\@attacker.test/", " https://api.example.com/", "https://api.example.com/\n",
            "https://api.example.com/‮", "https://аpi.example.com/", "https://api.example.com/%xx", "",
            "https://api.example.com/v1/../admin", "https://api.example.com/./v1", "https://api.example.com/v1/%2e%2e/admin",
            "https://api.example.com/%2E/v1",
        ).forEach { assertTrue(policy.inspect(it) is EndpointDecision.Rejected, it) }
    }

    @Test fun `length is bounded before parsing and rejections never echo input`() {
        val small = EndpointPolicy(setOf(HttpsOrigin.of("api.example.com")), 24)
        assertEquals(EndpointRejection.TOO_LONG, (small.inspect("https://api.example.com/private-path") as EndpointDecision.Rejected).reason)
        listOf("https://user:password@api.example.com/", "http://api.example.com/?key=password", "https://api.example.com/?key=password").forEach {
            assertFalse(policy.inspect(it).toString().contains("password"), it)
        }
    }

    @Test fun `origin configuration is exact copied and refuses addresses and wildcards`() {
        val origins = mutableSetOf(HttpsOrigin.of("api.example.com"))
        val configured = EndpointPolicy(origins)
        origins.add(HttpsOrigin.of("attacker.test"))
        assertTrue(configured.inspect("https://attacker.test/") is EndpointDecision.Rejected)
        assertTrue(EndpointPolicy(emptySet()).inspect("https://api.example.com/") is EndpointDecision.Rejected)
        assertEquals(HttpsOrigin.of("API.Example.com"), HttpsOrigin.of("api.example.com", 443))
        listOf("", "*.example.com", "api.example.com/path", "api.example.com:443", "api.example.com.", "api.example.com?q=1",
            "127.0.0.1", "[::1]", "10.0.0.1", "-api.example.com", "api..example.com", "user@api.example.com", "аpi.example.com",
        ).forEach { assertThrows(IllegalArgumentException::class.java, { HttpsOrigin.of(it) }, it) }
        listOf(0, -1, 65_536).forEach { assertThrows(IllegalArgumentException::class.java) { HttpsOrigin.of("api.example.com", it) } }
        assertThrows(IllegalArgumentException::class.java) { EndpointPolicy(emptySet(), 0) }
    }
}
