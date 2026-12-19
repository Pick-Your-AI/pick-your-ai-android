package ai.pickyour.core.evidence

import java.util.Locale

/**
 * The rule a local log or diagnostic path applies before a name and its value are written down.
 * This type creates no sink, no collector, no endpoint, no event and no upload: it answers one
 * question, what a value must become before it leaves this process. A caller decides when to ask.
 *
 * The sensitive-name list is a code-local constant. Bare "key" is deliberately not sensitive on its
 * own, because names such as a key version or a snapshot key are ordinary values here; the compounds
 * that do mean key material are named. The cost of a list is visible in both directions: a name a
 * future field needs and this list misses is a one-line change.
 */
object ClientValueRedaction {
    /** The one placeholder a sensitive value becomes. A fixed form, so a log shape does not leak. */
    const val PLACEHOLDER: String = "[redacted]"

    private val sensitiveFragments = listOf(
        "secret", "token", "password", "passphrase", "credential", "authorization", "bearer",
        "cookie", // a Cookie or Set-Cookie header carries session material
    )

    private val sensitiveKeyCompounds = listOf(
        "apikey", "privatekey", "secretkey", "accesskey", "signingkey", "sessionkey",
        "encryptionkey", "masterkey",
    )

    /**
     * True when a field's value must never leave the client. A name is compared as its lower-case
     * letters and digits, so `API_KEY`, `api-key` and `apiKey` are the same question.
     */
    fun isSensitive(name: String): Boolean {
        val normalized = name.lowercase(Locale.ROOT).filter { char -> char.isLetterOrDigit() }
        if (normalized.isEmpty()) return false
        return sensitiveFragments.any { fragment -> normalized.contains(fragment) } ||
            sensitiveKeyCompounds.any { compound -> normalized.contains(compound) }
    }

    /** Every sensitive value becomes the placeholder; every other value is returned unchanged. */
    fun renderValue(name: String, value: String): String =
        if (isSensitive(name)) PLACEHOLDER else value

    /**
     * The rendering a local log path should use. A new map is returned in the caller's order; the
     * input map is never modified and no value is copied into it.
     */
    fun render(fields: Map<String, String>): Map<String, String> =
        fields.mapValues { (name, value) -> renderValue(name, value) }

    override fun toString(): String = "ClientValueRedaction"
}