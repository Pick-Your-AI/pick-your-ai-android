package ai.pickyour.core.importing

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * A values list that records every read, so an ordering claim is watched rather than asserted: a
 * refusal that happens first must leave this list untouched.
 */
private class CountingValues(private val delegate: List<String>) : AbstractList<String>() {
    var reads: Int = 0
        private set
    var elementReads: Int = 0
        private set

    override fun get(index: Int): String {
        elementReads++
        return delegate[index]
    }

    override val size: Int
        get() {
            reads++
            return delegate.size
        }
}

/** Synthetic documents only: no document is sent, and no value in one is real. */
class OutboundDocumentLimitTest {
    private val limit = OutboundDocumentLimit()

    private fun reason(body: String, values: List<String>, depth: Int): OutboundRefusal =
        (limit.check(body, values, depth) as OutboundDecision.Refused).reason

    @Test fun `accepts a document inside every budget and sends it whole`() {
        val body = """{"kind":"model","version":"1"}"""
        val decision = limit.check(body, listOf("model", "1"), 2) as OutboundDecision.Accepted
        // Acceptance is never a truncation: the document goes out exactly as it stands.
        assertEquals(body, decision.body)
        assertEquals("OutboundDecision.Accepted", decision.toString())
    }

    @Test fun `refuses a byte breach before it touches a single item`() {
        val values = CountingValues(listOf("a".repeat(OutboundDocumentLimit.MAX_STRING_LENGTH + 1)))
        val body = """{"v":"a"}""" + "b".repeat(OutboundDocumentLimit.MAX_BYTES)
        val decision = limit.check(body, values, 1)
        assertEquals(OutboundRefusal.TOO_MANY_BYTES, (decision as OutboundDecision.Refused).reason)
        // The byte budget is decided from the caller's own text: no item was counted or walked.
        assertEquals(0, values.reads)
        assertEquals(0, values.elementReads)
    }

    @Test fun `refuses an item breach before it walks a value`() {
        val strict = OutboundDocumentLimit(maxBytes = 4_096, maxItems = 2, maxStringLength = 4)
        val values = CountingValues(listOf("ok", "ok", "also-ok"))
        val decision = strict.check("{}", values, 1)
        assertEquals(OutboundRefusal.TOO_MANY_ITEMS, (decision as OutboundDecision.Refused).reason)
        // Only the count was read; the walk over the values never started.
        assertEquals(1, values.reads)
        assertEquals(0, values.elementReads)
    }

    @Test fun `refuses a string breach at the first value over its budget`() {
        // The strict limit is the one under test: checking against the default budget would pass
        // for the wrong reason, because its string budget is far larger than this value.
        val strict = OutboundDocumentLimit(maxStringLength = 4)
        val values = CountingValues(listOf("ok", "over-long-value"))
        val decision = strict.check("{}", values, 1)
        assertEquals(OutboundRefusal.TOO_LONG_STRING, (decision as OutboundDecision.Refused).reason)
        assertEquals(2, values.elementReads)
    }

    @Test fun `refuses a depth breach and keeps its own reason`() {
        assertEquals(OutboundRefusal.TOO_DEEP, reason("{}", emptyList(), OutboundDocumentLimit.MAX_DEPTH + 1))
        assertEquals(
            "document is nested too deeply",
            (limit.check("{}", emptyList(), OutboundDocumentLimit.MAX_DEPTH + 1) as OutboundDecision.Refused)
                .reason.message(),
        )
    }

    @Test fun `a byte budget counts encoded bytes, not characters`() {
        // Each of these characters is two UTF-8 bytes, so half as many fit as characters would.
        val twoByte = "\u00e9"
        val strict = OutboundDocumentLimit(maxBytes = 2)
        val decision = strict.check(twoByte, emptyList(), 1)
        assertTrue(decision is OutboundDecision.Accepted)
        assertEquals(
            OutboundRefusal.TOO_MANY_BYTES,
            (strict.check(twoByte + twoByte, emptyList(), 1) as OutboundDecision.Refused).reason,
        )
    }

    @Test fun `a refusal renders neither the document nor any value in it`() {
        val strict = OutboundDocumentLimit(maxStringLength = 3)
        val decision = strict.check("{}", listOf("synthetic-secret-value"), 1) as OutboundDecision.Refused
        listOf(decision.toString(), decision.reason.message()).forEach { rendered ->
            assertFalse(rendered.contains("synthetic-secret-value"), rendered)
            assertFalse(rendered.contains("{}"), rendered)
        }
    }

    @Test fun `the limit takes its own budgets and guards them`() {
        assertTrue(limit.check("{}", emptyList(), OutboundDocumentLimit.MAX_DEPTH) is OutboundDecision.Accepted)
        assertThrows(IllegalArgumentException::class.java) { OutboundDocumentLimit(maxBytes = 0) }
        assertThrows(IllegalArgumentException::class.java) { OutboundDocumentLimit(maxStringLength = 0) }
        assertThrows(IllegalArgumentException::class.java) { OutboundDocumentLimit(maxItems = 0) }
        assertThrows(IllegalArgumentException::class.java) { OutboundDocumentLimit(maxDepth = 0) }
        assertThrows(IllegalArgumentException::class.java) { OutboundDocumentLimit(maxDepth = 65) }
    }
}
