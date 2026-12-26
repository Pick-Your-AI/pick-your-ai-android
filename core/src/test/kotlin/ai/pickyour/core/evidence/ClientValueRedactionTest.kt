package ai.pickyour.core.evidence

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Synthetic names and values only: no value in this file is a credential anyone holds. */
class ClientValueRedactionTest {
    private val planted = "synthetic-not-a-real-secret-0000"

    @Test fun `a planted secret value never renders`() {
        val fields = linkedMapOf(
            "authorization" to "Bearer $planted",
            "apiKey" to planted,
            "session_token" to planted,
        )
        val rendered = ClientValueRedaction.render(fields)
        rendered.values.forEach { value ->
            assertEquals(ClientValueRedaction.PLACEHOLDER, value)
        }
        // Watched on the rendered text itself, not only on the map.
        val text = rendered.toString()
        assertFalse(text.contains(planted), text)
        assertFalse(text.contains("Bearer"), text)
    }

    @Test fun `known non-secret names stay unredacted so the cost of the rule is visible`() {
        val fields = linkedMapOf(
            "keyVersion" to "1",
            "snapshotHash" to "0".repeat(64),
            "catalogItemId" to "model-provider",
            "version" to "1.0.0",
            "kind" to "model_provider",
            "name" to "example.invalid",
            "endpoint" to "https://example.invalid/v1",
            "weightsUri" to "https://example.invalid/weights.bin",
            "artifactId" to "artifact-0001",
            "id" to "0001",
            "publicKey" to "public-key-material-is-not-secret",
        )
        val rendered = ClientValueRedaction.render(fields)
        assertEquals(fields, rendered)
        assertEquals(fields.keys.toList(), rendered.keys.toList())
    }

    @Test fun `key material compounds are redacted wherever they are spelled`() {
        listOf(
            "apiKey", "API_KEY", "api-key", "access_key", "privateKey", "PRIVATE-KEY",
            "secretKey", "signing-key", "sessionKey", "encryptionKey", "masterKey",
        ).forEach { name ->
            assertTrue(ClientValueRedaction.isSensitive(name), name)
            assertEquals(ClientValueRedaction.PLACEHOLDER, ClientValueRedaction.renderValue(name, planted), name)
        }
    }

    @Test fun `other secret spellings are redacted and the placeholder is one fixed form`() {
        listOf("secret", "client_secret", "password", "passphrase", "credential", "bearer").forEach { name ->
            assertTrue(ClientValueRedaction.isSensitive(name), name)
        }
        assertEquals("[redacted]", ClientValueRedaction.PLACEHOLDER)
        assertEquals("ClientValueRedaction", ClientValueRedaction.toString())
        // A name with no letters or digits asks no question.
        assertFalse(ClientValueRedaction.isSensitive("---"))
    }

    @Test fun `a cookie header is redacted because it carries session material`() {
        // Cookie and Set-Cookie headers carry the session itself, in either spelling of the name.
        listOf("Cookie", "cookie", "Set-Cookie", "sessionCookie").forEach { name ->
            assertTrue(ClientValueRedaction.isSensitive(name), name)
            assertEquals(
                ClientValueRedaction.PLACEHOLDER,
                ClientValueRedaction.renderValue(name, planted),
                name,
            )
        }
        // The cost of a fragment is visible in both directions, as with any other fragment.
        assertEquals(ClientValueRedaction.PLACEHOLDER, ClientValueRedaction.renderValue("cookieCount", "3"))
        // No known non-secret name in the existing non-secret set turns sensitive: none of
        // keyVersion, snapshotHash, catalogItemId, version, kind, name, endpoint, weightsUri,
        // artifactId, id or publicKey contains "cookie".
    }

    @Test fun `a visible false positive stays visible`() {
        // "token" as a fragment matches an ordinary field name too. The rule is a list, so this
        // cost is known, asserted, and one line away from changing.
        assertTrue(ClientValueRedaction.isSensitive("tokenizer"))
        assertEquals(ClientValueRedaction.PLACEHOLDER, ClientValueRedaction.renderValue("tokenizer", "v2"))
    }
}