package ai.pickyour.core.importing

import java.nio.charset.StandardCharsets

/**
 * Why a document was refused before it was sent. A reason names the budget that was exceeded and
 * never carries the document, so a refusal cannot disclose what the document held.
 */
enum class OutboundRefusal {
    TOO_MANY_BYTES, TOO_MANY_ITEMS, TOO_LONG_STRING, TOO_DEEP;

    /** One fixed sentence per reason, with no fragment of the document. */
    fun message(): String = when (this) {
        TOO_MANY_BYTES -> "document is over its byte budget"
        TOO_MANY_ITEMS -> "document carries too many items"
        TOO_LONG_STRING -> "document carries a value over its string budget"
        TOO_DEEP -> "document is nested too deeply"
    }
}

sealed interface OutboundDecision {
    /**
     * The document may be sent exactly as it stands. Rendering it for any log remains the caller's
     * job and is never done by this type.
     */
    class Accepted internal constructor(val body: String) : OutboundDecision {
        override fun toString(): String = "OutboundDecision.Accepted"
    }

    data class Refused(val reason: OutboundRefusal) : OutboundDecision
}

/**
 * The budgets the client applies to a document it is about to send. Every budget is a denial: an
 * over-budget document is refused whole, never truncated, and never sent in part. The document this
 * repository already reads is bounded elsewhere; this type is the bounds on the way out, chosen to
 * be no smaller than the reading side's own so a document the client could read is one it can send.
 *
 * The values are provisory until accepted architecture and measured load name their own. They are
 * numbers, not policy: replacing them is one edit, and the code keeps working when it happens.
 */
class OutboundDocumentLimit(
    private val maxBytes: Int = MAX_BYTES,
    private val maxStringLength: Int = MAX_STRING_LENGTH,
    private val maxItems: Int = MAX_ITEMS,
    private val maxDepth: Int = MAX_DEPTH,
) {
    init {
        require(maxBytes > 0 && maxStringLength > 0 && maxItems > 0)
        // Recursive assembly is bounded even when callers supply their own budgets.
        require(maxDepth in 1..64)
    }

    /**
     * @param body the exact text to be sent.
     * @param values every value the body carries, as the caller already holds them.
     * @param depth the nesting depth of the body's structure, as the caller already knows it.
     */
    fun check(body: String, values: List<String>, depth: Int): OutboundDecision {
        // The byte budget is decided from the caller's own text before any item is counted or any
        // value is walked, so an oversized document never costs the caller a full item walk.
        if (body.toByteArray(StandardCharsets.UTF_8).size > maxBytes) return refuse(OutboundRefusal.TOO_MANY_BYTES)
        if (values.size > maxItems) return refuse(OutboundRefusal.TOO_MANY_ITEMS)
        for (value in values) {
            if (value.length > maxStringLength) return refuse(OutboundRefusal.TOO_LONG_STRING)
        }
        if (depth > maxDepth) return refuse(OutboundRefusal.TOO_DEEP)
        return OutboundDecision.Accepted(body)
    }

    private fun refuse(reason: OutboundRefusal) = OutboundDecision.Refused(reason)

    companion object {
        /** The same byte budget the repository's bounded reader already applies on the way in. */
        const val MAX_BYTES = 1_048_576

        /** The same value budget the repository's bounded reader already applies on the way in. */
        const val MAX_STRING_LENGTH = 16_384

        const val MAX_ITEMS = 100_000

        /** The same nesting budget the repository's bounded reader already applies on the way in. */
        const val MAX_DEPTH = 32
    }
}