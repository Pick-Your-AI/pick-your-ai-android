package ai.pickyour.core.importing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Four all-digit labels where one label is four or more characters long. java.net.URI registers
 * these as IPv4-shaped hosts, and a resolver reads a zero-padded label as the number it spells,
 * so 10.0.0.00001 is 10.0.0.1. Synthetic values only: nothing is fetched or resolved.
 */
class UriFieldRuleLongLabelTest {
    private val rule = UriFieldRule()

    private fun reason(raw: String): UriRuleRejection =
        (rule.inspect(raw) as UriRuleDecision.Refused).reason

    @Test fun `refuses a zero-padded label that spells a refused address`() {
        // The first three have a last label of five characters; the rest have a four-character
        // label that is a leading zero plus a decimal octet, read in decimal as well as octal.
        listOf(
            "https://127.0.0.00001/",
            "https://10.0.0.00001/",
            "https://192.168.0.00001/",
            "https://0010.0.0.1/",
            "https://0127.0.0.1/",
            "https://0192.168.0.1/",
            "https://10.0.0.0009/",
            "https://10.0.0.000000000001/",
            "https://10.0.0.00001:8443/",
            // More than three significant digits is out of range in any reading, so it is refused.
            "https://1.2.3.0000001234/",
            // Public in decimal (12.0.0.1); only the octal reading (10.0.0.1) is refused.
            "https://012.0.0.0001/",
        ).forEach { raw ->
            assertEquals(UriRuleRejection.PROHIBITED_DESTINATION, reason(raw), raw)
        }
    }

    @Test fun `accepts a zero-padded label when every reading names a public address`() {
        // A control for the fix above: padding alone is not a reason to refuse. The decimal
        // reading is public in each, and an octal reading is either public or not a number.
        listOf(
            "https://8.8.8.00008/",
            "https://0008.8.8.8/",
            "https://93.184.216.00034/",
        ).forEach { raw ->
            assertTrue(rule.inspect(raw) is UriRuleDecision.Accepted, raw)
        }
    }
}
