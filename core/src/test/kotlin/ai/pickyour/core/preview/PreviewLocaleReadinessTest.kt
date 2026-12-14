package ai.pickyour.core.preview

import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Offline checks of literal catalog lookup only; this is not market or device qualification. */
class PreviewLocaleReadinessTest {
    @Test fun `lookup retains literal results across available default locales`() {
        data class Case(val query: String, val id: String, val name: String, val expected: Boolean)
        val cases = listOf(
            Case("fixture.i", "FIXTURE.I", "Sample", true),
            Case("1.25", "sample", "Value 1.25", true),
            Case("1,25", "sample", "Value 1.25", false),
            Case("énergie", "sample", "ÉNERGIE", true),
            Case("missing", "sample", "Sample", false),
        )
        val available = Locale.getAvailableLocales().map { it.toLanguageTag() }.toSet()
        val original = Locale.getDefault()
        try {
            // ROOT is always exercised. Requested locales absent on this runtime remain unverified.
            val locales = listOf(Locale.ROOT) + listOf("tr-TR", "fr-FR", "ar-EG")
                .filter { it in available }.map(Locale::forLanguageTag)
            for (locale in locales) {
                Locale.setDefault(locale)
                for (case in cases) {
                    assertEquals(case.expected, PreviewCatalogQuery(case.query)
                        .matches(case.id, case.name, "model", "1.0"),
                        "locale=${locale.toLanguageTag()}, query=${case.query}")
                }
            }
        } finally {
            Locale.setDefault(original)
        }
    }
}
