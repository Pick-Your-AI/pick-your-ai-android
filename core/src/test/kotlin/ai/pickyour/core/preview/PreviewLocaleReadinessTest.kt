package ai.pickyour.core.preview

import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock

/** Offline contract-format checks; not market, translation, or device qualification. */
@ResourceLock("default-locale")
class PreviewLocaleReadinessTest {
    @Test fun `workload preserves canonical values and rejects localized numeric input`() {
        val original = Locale.getDefault()
        try {
            for (tag in listOf("tr-TR", "fr-FR", "ar-EG")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                val input = PreviewWorkloadInputs(region = "fictional-region", currency = "EUR", budget = "1.2500", requests = "12")
                val parsed = input.parsed()
                assertNotNull(parsed, tag)
                assertEquals("fictional-region", parsed!!.region, tag)
                assertEquals("EUR", parsed.currency, tag)
                assertEquals("1.2500", parsed.monthlyBudgetAmount!!.encoded, tag)
                assertEquals(input, PreviewWorkloadInputs.from(parsed), tag)
                assertNull(input.copy(budget = "1,25").parsed(), tag)
                assertNull(input.copy(budget = "١٫٢٥").parsed(), tag)
                assertNull(input.copy(requests = "١٢").parsed(), tag)
            }
        } finally {
            Locale.setDefault(original)
        }
    }
}
