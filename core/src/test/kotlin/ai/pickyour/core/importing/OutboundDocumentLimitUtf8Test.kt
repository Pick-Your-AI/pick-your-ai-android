package ai.pickyour.core.importing

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** A text that records every character read, so an early cutoff is watched rather than asserted. */
private class CountingChars(private val text: String) : CharSequence {
    var reads: Int = 0
        private set

    override val length: Int get() = text.length

    override fun get(index: Int): Char {
        reads++
        return text[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.subSequence(startIndex, endIndex)
}

/** Synthetic text only: every character here is a plain code point chosen for its encoded size. */
class OutboundDocumentLimitUtf8Test {
    private val twoByte = "\u00e9"
    private val threeByte = "\u20ac"
    private val fourByte = "\uD83D\uDE00"

    private fun accepts(maxBytes: Int, body: String): Boolean =
        OutboundDocumentLimit(maxBytes = maxBytes).check(body, emptyList(), 1) is OutboundDecision.Accepted

    @Test fun `an empty body is inside any budget`() {
        assertFalse(utf8SizeExceeds("", 1))
        assertTrue(accepts(1, ""))
    }

    @Test fun `one byte characters accept at the exact budget and refuse one over`() {
        assertTrue(accepts(8, "a".repeat(8)))
        assertFalse(accepts(8, "a".repeat(9)))
    }

    @Test fun `the default budget has the same exact boundary`() {
        val limit = OutboundDocumentLimit()
        val values = emptyList<String>()
        assertTrue(limit.check("a".repeat(OutboundDocumentLimit.MAX_BYTES), values, 1) is OutboundDecision.Accepted)
        val over = limit.check("a".repeat(OutboundDocumentLimit.MAX_BYTES + 1), values, 1)
        assertEquals(OutboundRefusal.TOO_MANY_BYTES, (over as OutboundDecision.Refused).reason)
        val threes = OutboundDocumentLimit.MAX_BYTES / 3
        assertTrue(limit.check(threeByte.repeat(threes), values, 1) is OutboundDecision.Accepted)
        assertFalse(limit.check(threeByte.repeat(threes + 1), values, 1) is OutboundDecision.Accepted)
    }

    @Test fun `two byte characters across the boundary`() {
        assertTrue(accepts(8, twoByte.repeat(4)))
        assertFalse(accepts(8, twoByte.repeat(4) + "a"))
        // A character that would straddle the budget is refused whole, never split.
        assertTrue(accepts(7, twoByte.repeat(3) + "a"))
        assertFalse(accepts(7, twoByte.repeat(4)))
    }

    @Test fun `three byte characters across the boundary`() {
        assertTrue(accepts(6, threeByte.repeat(2)))
        assertFalse(accepts(5, threeByte.repeat(2)))
        assertTrue(accepts(7, threeByte.repeat(2) + "a"))
        assertFalse(accepts(7, threeByte.repeat(2) + twoByte))
    }

    @Test fun `a surrogate pair is one four byte character`() {
        assertTrue(accepts(4, fourByte))
        assertFalse(accepts(3, fourByte))
        assertTrue(accepts(8, fourByte.repeat(2)))
        assertFalse(accepts(7, fourByte.repeat(2)))
        assertFalse(accepts(4, fourByte + "a"))
    }

    @Test fun `a lone surrogate counts the one byte the encoder writes for it`() {
        assertEquals(1, "\uD83D".toByteArray(Charsets.UTF_8).size)
        assertTrue(accepts(1, "\uD83D"))
        assertTrue(accepts(1, "\uDE00"))
        assertTrue(accepts(2, "\uDE00\uD83D"))
        assertFalse(accepts(1, "\uDE00\uD83D"))
        assertTrue(accepts(2, "\uD83Da"))
        assertFalse(accepts(1, "\uD83Da"))
    }

    @Test fun `the count agrees with the encoded size on every short mixed string`() {
        val alphabet = listOf("a", twoByte, threeByte, "\uD83D", "\uDE00", fourByte)
        var checked = 0
        fun walk(prefix: String, left: Int) {
            val size = prefix.toByteArray(Charsets.UTF_8).size
            assertFalse(utf8SizeExceeds(prefix, size), "at budget: " + prefix.map { it.code })
            if (size > 0) assertTrue(utf8SizeExceeds(prefix, size - 1), "one under: " + prefix.map { it.code })
            checked++
            if (left > 0) alphabet.forEach { walk(prefix + it, left - 1) }
        }
        walk("", 5)
        assertEquals(1 + 6 + 36 + 216 + 1296 + 7776, checked)
    }

    @Test fun `the count agrees with the encoded size on every single UTF-16 unit and every pair edge`() {
        for (unit in Char.MIN_VALUE..Char.MAX_VALUE) {
            val text = unit.toString()
            val size = text.toByteArray(Charsets.UTF_8).size
            assertFalse(utf8SizeExceeds(text, size), "at budget: " + unit.code)
            assertTrue(utf8SizeExceeds(text, size - 1), "one under: " + unit.code)
        }
        // The first and last high and low surrogates, in every pairing.
        for (high in listOf('\uD800', '\uDBFF')) {
            for (low in listOf('\uDC00', '\uDFFF')) {
                val text = "" + high + low
                assertFalse(utf8SizeExceeds(text, 4), text.map { it.code }.toString())
                assertTrue(utf8SizeExceeds(text, 3), text.map { it.code }.toString())
            }
        }
    }

    @Test fun `the walk stops at the first byte past the budget`() {
        val text = CountingChars("a".repeat(10_000))
        assertTrue(utf8SizeExceeds(text, 10))
        assertEquals(11, text.reads)
        val within = CountingChars("a".repeat(10))
        assertFalse(utf8SizeExceeds(within, 10))
        assertEquals(10, within.reads)
    }
}
