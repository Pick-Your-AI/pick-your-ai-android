package ai.pickyour.core.importing

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Synthetic values only: no value is fetched, no name is resolved and no credential is real. */
class UriFieldRuleTest {
    private val rule = UriFieldRule()
    private val prefix = "https://example.invalid/"

    private fun reason(raw: String): UriRuleRejection =
        (rule.inspect(raw) as UriRuleDecision.Refused).reason

    @Test fun `accepts ordinary https destinations and never renders the value`() {
        listOf(
            "https://example.invalid/v1",
            "HTTPS://EXAMPLE.INVALID/V1",
            "https://example.invalid:9443/a/%2F?q=one%20two#section",
            "https://example.invalid/a/%40b?q=1@2#frag@3",
            "https://example.invalid",
        ).forEach { raw ->
            val decision = rule.inspect(raw) as UriRuleDecision.Accepted
            assertEquals("example.invalid", decision.uri.host?.lowercase(), raw)
            // A uri can carry a private query parameter, so the accepted form never renders it.
            assertEquals("UriRuleDecision.Accepted", decision.toString(), raw)
        }
    }

    @Test fun `refuses schemes and opaque values`() {
        listOf(
            "http://example.invalid/", "javascript:alert(1)", "file:///etc/passwd",
            "content://example.invalid/a", "intent://example.invalid/", "data:text/plain,hi",
            "//example.invalid/", "https:example.invalid", "HTTPS:EXAMPLE.INVALID",
            "ftp://example.invalid/a",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.DISALLOWED_SCHEME, reason(raw), raw)
        }
    }

    @Test fun `refuses credentials carried in the authority only`() {
        listOf(
            "https://local-user:synthetic-password@example.invalid/v1",
            "https://***@example.invalid/v1",
            "https://***@example.invalid:9443/v1",
            // A second @ in the authority is a credential too: java.net.URI reads this value as a
            // registry authority, where the parsed userinfo is null but the raw authority still
            // carries the @, and the repository's own authority check reads it the same way.
            "https://a@b@example.invalid/v1",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.EMBEDDED_CREDENTIALS, reason(raw), raw)
        }
        // An empty authority component still carries credentials, and an @ anywhere outside the
        // authority is not a credential at all.
        assertTrue(rule.inspect("https://@example.invalid/v1") is UriRuleDecision.Refused)
        assertTrue(rule.inspect("https://example.invalid/at@sign") is UriRuleDecision.Accepted)
        assertTrue(rule.inspect("https://example.invalid/q?at@sign#defer@red") is UriRuleDecision.Accepted)
    }

    @Test fun `refuses a numeric host spelling the address it names`() {
        // A shorthand spelling of a literal address must not pass as a name. An old resolver reads
        // one label in decimal, in hexadecimal after a 0x or 0X prefix it strips, or in octal
        // after a leading zero, so all of these are the same loopback. The spelling is decoded and
        // the same family question is asked of it, so the answer cannot turn on whether a parser
        // registered the host or read the authority as a registry name. Predicted
        // PROHIBITED_DESTINATION for all of them; the break list watches this test, so a
        // relaxation reds it.
        listOf(
            "https://127.1/", "https://2130706433/", "https://0177.0.0.1/", "https://0x7f.0.0.1/",
            "https://0x7f000001/", "https://0X7F000001/", "https://017700000001/",
            // A four-label host with a leading zero in a label: read as octal, 012.0.0.1 is
            // 10.0.0.1, which this rule already refuses.
            "https://012.0.0.1/",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
        // A public shorthand names no block this class refuses: it is not refused as a
        // prohibited destination, though a parser may still call such an authority malformed
        // (93.184 is one: no host is returned for a numeric last label). A public name with a
        // digit in a label is a name, and only a numeric host is asked the numeric question,
        // which is what keeps this answer independent of the parser.
        listOf(
            "https://93.184/", "https://8.8.8.8/", "https://123.example.com/",
        ).forEach { raw ->
            val decision = rule.inspect(raw)
            assertTrue(
                decision !is UriRuleDecision.Refused ||
                    decision.reason != UriRuleRejection.PROHIBITED_DESTINATION,
                raw,
            )
        }
    }

    @Test fun `refuses literal special-use destinations without resolving any name`() {
        // java.net.URI will not hand back a host for a literal with an out-of-range octet, so both
        // of the broken literals below are decided from the value's text rather than from a parsed
        // host. They are destinations, not unreadable values.
        listOf(
            "https://localhost/", "https://LOCALHOST./v1", "https://ip6-localhost/",
            "https://ip6-loopback/", "https://0.0.0.0/", "https://127.0.0.1/",
            "https://127.8.9.1/", "https://10.0.0.5/", "https://100.64.0.1/",
            "https://169.254.1.1/", "https://172.16.0.1/", "https://172.31.255.255/",
            "https://3232235777/", "https://93.184.216.256/", "https://999.999.999.999/",
            "https://[::1]/", "https://[::]/", "https://[fe80::1]/", "https://[fc00::1]/",
            "https://[fd12:3456::1]/", "https://[::ffff:127.0.0.1]/", "https://[::ffff:c0a8:1]/",
            // The same loopback written with a hexadecimal mapping, which is a different spelling
            // of the same place and must be refused as one.
            "https://[::ffff:7f00:1]/",
            // Multicast is not a destination this client's value may carry, and 255.255.255.255
            // is a broadcast address rather than a host.
            "https://224.0.0.1/", "https://239.255.255.250/", "https://255.255.255.255/",
            // The IPv6 multicast block, and the same multicast address written as an IPv4 mapping.
            "https://[ff02::1]/", "https://[::ffff:e000:1]/",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
        // A public literal outside those blocks is refused by no destination rule here.
        listOf(
            "https://93.184.216.34/", "https://[2606:2800:220:1::]/",
            // The same public literal written as a hexadecimal IPv4 mapping.
            "https://[::ffff:5db8:d822]/",
        ).forEach { raw ->
            val decision = rule.inspect(raw)
            assertTrue(
                decision !is UriRuleDecision.Refused ||
                    decision.reason != UriRuleRejection.PROHIBITED_DESTINATION,
                raw,
            )
        }
    }

    @Test fun `refuses a literal by the address it decodes to, whatever its spelling`() {
        // The same loopback written out in full, as an IPv4-mapped address, as the IPv4-translated
        // spelling and as the deprecated IPv4-compatible one. Each was predicted
        // PROHIBITED_DESTINATION before it ran; the break list watches this test, so a relaxation
        // reds it.
        listOf(
            "https://[0:0:0:0:0:0:0:1]/",
            "https://[0000:0000:0000:0000:0000:0000:0000:0001]/",
            "https://[0:0:0:0:0:ffff:127.0.0.1]/",
            "https://[::ffff:0:127.0.0.1]/",
            "https://[::127.0.0.1]/",
            // A trailing dot is the absolute form of a name: it refuses a name that refuses and
            // never excuses one.
            "https://localhost./",
            "https://127.0.0.1./",
            "https://[::1]./",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
        // A public literal outside those blocks, and two ordinary names in their absolute form.
        // The dot at the end of a name is not a spelling of a loopback.
        listOf(
            "https://[2001:db8::1]/",
            "https://[2606:4700:4700::1111]/",
            "https://[::ffff:5db8:d822]/",
        ).forEach { raw ->
            val decision = rule.inspect(raw)
            assertTrue(
                decision !is UriRuleDecision.Refused ||
                    decision.reason != UriRuleRejection.PROHIBITED_DESTINATION,
                raw,
            )
        }
        assertTrue(rule.inspect("https://example.com./") is UriRuleDecision.Accepted)
        assertTrue(rule.inspect("https://sub.example.com./path") is UriRuleDecision.Accepted)
    }

    @Test fun `refuses and accepts the spellings the regression net names`() {
        // Router's regression net, one fixture per spelling: the prohibited destinations are
        // refused, the ordinary values are accepted, and the four that a different rule fires on
        // name that rule so a refusal cannot be confused with a different one. Predicted before
        // it ran; the break list watches this test, so a relaxation reds it.
        listOf(
            "https://127.1/",
            "https://127.0.1/",
            "https://0x7f.0.0.1/",
            "https://0177.0.0.1/",
            "https://012.0.0.1/",
            "https://0012.0.0.1/",
            "https://10.0.0.1/",
            "https://0xc0a80001/",
            "https://169.254.1.1/",
            "https://172.16.0.1/",
            "https://100.64.0.1/",
            "https://255.255.255.255/",
            "https://224.0.0.1/",
            "https://240.0.0.1/",
            "https://[FE80::1]/",
            "https://[FC00::1]/",
            "https://localhost:8443/path",
            // A bracketed literal with a port: the port sits after the closing bracket and the
            // question is asked of the literal itself, in both of its spellings of loopback.
            "https://[::1]:8443/",
            "https://[0:0:0:0:0:0:0:1]:8443/",
            // A numeric host with a port is still the address it spells.
            "https://0x7f000001:8443/",
            "https://127.1:8443/",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
        assertEquals(UriRuleRejection.EMBEDDED_CREDENTIALS, reason("https://user:pass@example.com/"))
        assertEquals(UriRuleRejection.DISALLOWED_SCHEME, reason("http://example.com/"))
        assertEquals(UriRuleRejection.MALFORMED, reason("https://[fe80::1%25eth0]/"))
        // A parser-declined authority carrying a port. The single colon is a port separator,
        // never the start of a literal, so the text under it is asked the name question and
        // this value is malformed rather than a destination. (A parser that declines an empty
        // label hands the text of the authority to the rule, as the repository's own percent
        // encoded-delimiter case already records.)
        assertEquals(UriRuleRejection.MALFORMED, reason("https://host..invalid:9443/"))
        // An ordinary name with a digit, a hyphen or an A-label, an uppercase scheme and two
        // public literals just outside the private blocks this class refuses.
        listOf(
            "https://2026.example.com/",
            "https://host-with-dash.example.com/",
            "https://xn--bcher-kva.example/",
            "HTTPS://EXAMPLE.COM",
            "https://172.32.0.1/",
            "https://100.128.0.1/",
            // A name with a port is an ordinary destination: the port is the parser's part.
            "https://example.com:9443/",
            "https://[2001:db8::1]/",
            "https://[2606:4700:4700::1111]/",
        ).forEach { raw ->
            assertTrue(rule.inspect(raw) is UriRuleDecision.Accepted, raw)
        }
    }

    @Test fun `refuses malformed and ambiguous values before any parse`() {
        val long = prefix + "a".repeat(UriFieldRule.MAX_URI_CHARS - prefix.length + 1)
        assertEquals(UriFieldRule.MAX_URI_CHARS + 1, long.length)
        listOf(
            "", " ", "https://example.invalid/a b", "https://example.invalid\\",
            "https://пример.рф/", "https://example.invalid/%zz", "https:///v1",
            "https://example.invalid%2eattacker.test/", long,
        ).forEach { raw ->
            assertEquals(UriRuleRejection.MALFORMED, reason(raw), raw)
        }
        val exact = prefix + "a".repeat(UriFieldRule.MAX_URI_CHARS - prefix.length)
        assertEquals(UriFieldRule.MAX_URI_CHARS, exact.length)
        assertTrue(rule.inspect(exact) is UriRuleDecision.Accepted)
    }

    @Test fun `a refusal renders neither the value nor any host it named`() {
        val raw = "https://local-user:synthetic-password@internal-host.invalid/v1"
        val decision = rule.inspect(raw) as UriRuleDecision.Refused
        assertEquals(UriRuleRejection.EMBEDDED_CREDENTIALS, decision.reason)
        listOf(decision.toString(), decision.reason.message()).forEach { rendered ->
            assertFalse(rendered.contains("synthetic-password"), rendered)
            assertFalse(rendered.contains("internal-host"), rendered)
        }
        assertEquals("value carries credentials in its authority", decision.reason.message())
    }

    @Test fun `the rule takes its own budgets and guards them`() {
        val short = UriFieldRule(maxUriChars = 8)
        assertEquals(
            UriRuleRejection.MALFORMED,
            (short.inspect("https://example.invalid/") as UriRuleDecision.Refused).reason,
        )
        // A prohibited name is a whole host name, so a dotted name is the ordinary call and a
        // single label is not a match.
        val blocked = UriFieldRule(prohibitedNames = setOf("example.invalid"))
        assertEquals(
            UriRuleRejection.PROHIBITED_DESTINATION,
            (blocked.inspect("https://example.invalid/") as UriRuleDecision.Refused).reason,
        )
        val label = UriFieldRule(prohibitedNames = setOf("example"))
        assertTrue(label.inspect("https://example.invalid/") is UriRuleDecision.Accepted)
        assertThrows(IllegalArgumentException::class.java) { UriFieldRule(maxUriChars = 0) }
        assertThrows(IllegalArgumentException::class.java) { UriFieldRule(maxUriChars = 65_537) }
        assertThrows(IllegalArgumentException::class.java) { UriFieldRule(prohibitedNames = setOf("exa mple")) }
        assertThrows(IllegalArgumentException::class.java) { UriFieldRule(prohibitedNames = setOf("")) }
        assertThrows(IllegalArgumentException::class.java) { UriFieldRule(prohibitedNames = setOf(".example.invalid")) }
        assertThrows(IllegalArgumentException::class.java) { UriFieldRule(prohibitedNames = setOf("example..invalid")) }
    }

    @Test fun `refuses a four-label host whose leading-zero label is octal`() {
        // A label with a leading zero is an octal octet to an old resolver, so 012.0.0.1 is
        // 10.0.0.1 and 012.1.2.3 is 10.1.2.3. Both readings of the host are asked and either one
        // refuses, so the answer can only gain refusals: 010.0.0.1 stays refused as decimal
        // private-use even though its octal reading is the public 8.0.0.1. Predicted
        // PROHIBITED_DESTINATION for every value below before this test was run; the first four
        // were accepted on the head it replaces.
        listOf(
            "https://012.0.0.1/",
            "https://012.0.0.1:8443/",
            "https://012.1.2.3/",
            "https://012.012.0.1/",
            "https://012.0.0.0/",
            // Already refused before the change, by the shorthand decoder rather than this arm:
            // the four-character label misses the arm and the octal octet is read on that path.
            "https://0012.0.0.1/",
            "https://010.0.0.1/",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
        // A leading-zero label is not refused for looking odd: when both readings name a public
        // address, the host stays accepted.
        listOf(
            "https://011.0.0.1/",
            "https://013.0.0.1/",
            "https://8.8.8.8/",
        ).forEach { raw ->
            val decision = rule.inspect(raw)
            assertTrue(
                decision !is UriRuleDecision.Refused ||
                    decision.reason != UriRuleRejection.PROHIBITED_DESTINATION,
                raw,
            )
        }
    }

    @Test fun `refuses an IPv6 dotted tail whose octet is octal`() {
        // The group decoder reads a dotted tail octet in decimal; a resolver reads a label with a
        // leading zero in octal, so [::ffff:012.0.0.1] names 10.0.0.1 there. The tail is asked
        // the IPv4 question as it is written when the address is one of the forms that carries an
        // IPv4 in its low 32 bits. Predicted PROHIBITED_DESTINATION before the run; all three
        // were accepted on the head this change replaces.
        listOf(
            "https://[::ffff:012.0.0.1]/",
            "https://[::012.0.0.1]/",
            "https://[0:0:0:0:0:ffff:012.0.0.1]/",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
        listOf(
            "https://[::ffff:011.0.0.1]/",
            "https://[::ffff:8.8.8.8]/",
        ).forEach { raw ->
            val decision = rule.inspect(raw)
            assertTrue(
                decision !is UriRuleDecision.Refused ||
                    decision.reason != UriRuleRejection.PROHIBITED_DESTINATION,
                raw,
            )
        }
    }

    @Test fun `decides a public address the same way whatever spelling its tail takes`() {
        // The tail of an address that embeds no IPv4 is bits of a public address, not a
        // destination of its own, so a dotted spelling and a hexadecimal spelling of the same
        // 128 bits must get the same answer. Predicted ACCEPTED for both before this test was
        // run.
        listOf(
            "https://[2606:4700::10.0.0.1]/",
            "https://[2606:4700::a00:1]/",
        ).forEach { raw ->
            val decision = rule.inspect(raw)
            assertTrue(
                decision !is UriRuleDecision.Refused ||
                    decision.reason != UriRuleRejection.PROHIBITED_DESTINATION,
                raw,
            )
        }
    }

    @Test fun `refuses the NAT64 form of a refused IPv4`() {
        // 64:ff9b::/96 writes the IPv4 address in the low 32 bits: [64:ff9b::7f00:1] is
        // 127.0.0.1 and [64:ff9b::c0a8:1] is the first address of the private-use block that
        // starts at c0a8:0. Predicted PROHIBITED_DESTINATION before the run; all three were accepted on
        // the head it replaces.
        listOf(
            "https://[64:ff9b::7f00:1]/",
            "https://[64:ff9b::c0a8:1]/",
            "https://[64:ff9b::a00:1]/",
            "https://[64:ff9b::7f00:1]:8443/",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
        // The prefix is not refused for its own sake: the same form over a public address is a
        // destination this rule accepts.
        listOf(
            "https://[64:ff9b::5db8:d822]/",
            "https://[64:ff9b::808:808]/",
        ).forEach { raw ->
            val decision = rule.inspect(raw)
            assertTrue(
                decision !is UriRuleDecision.Refused ||
                    decision.reason != UriRuleRejection.PROHIBITED_DESTINATION,
                raw,
            )
        }
    }

    @Test fun `refuses the six-to-four form of a refused IPv4`() {
        // 2002::/16 carries the IPv4 address in bits 16 to 47: [2002:7f00:1::] is 127.0.0.1 and
        // [2002:c0a8:101::] is a private-use address in the same block. Predicted
        // PROHIBITED_DESTINATION before the run; all three were accepted on the head it
        // replaces.
        listOf(
            "https://[2002:7f00:1::]/",
            "https://[2002:c0a8:101::]/",
            "https://[2002:a00:1::]/",
            "https://[2002:7f00:1::]:8443/",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
        listOf(
            "https://[2002:5db8:d822::]/",
            "https://[2002:808:808::]/",
        ).forEach { raw ->
            val decision = rule.inspect(raw)
            assertTrue(
                decision !is UriRuleDecision.Refused ||
                    decision.reason != UriRuleRejection.PROHIBITED_DESTINATION,
                raw,
            )
        }
    }
}