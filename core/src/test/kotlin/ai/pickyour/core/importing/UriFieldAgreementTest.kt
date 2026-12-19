package ai.pickyour.core.importing

import ai.pickyour.core.preview.PreviewSelectionSensitiveInput
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * The new rule and the repository's existing authority check answer the same question on the same
 * fixtures: does a uri value carry credentials in its authority. Neither check replaces the other
 * here, and nothing is re-pointed at the new rule by this file. Every question in it is asked of
 * the repository's own reader as well as of the new rule, so the test turns red if either the
 * fixtures or the new rule drift from the check this repository already runs. Unifying the two
 * remains a follow-up of its own, with nothing re-pointed here.
 *
 * Twelve fixtures, all five kinds: four carry userinfo in every kind, two are values the parser
 * refuses in every kind, six are clear. The destination question is deliberately not one of the
 * three questions this file asks, because a destination refusal says nothing about the authority
 * and this object answers nothing about destinations.
 */
class UriFieldAgreementTest {
    private val rule = UriFieldRule()
    private val mapper = ObjectMapper()

    private val kinds = listOf("model_provider", "model", "mcp_server", "integration", "fine_tuned_model")

    /** Every fixture the existing check has a real opinion about, plus the ambiguous ones. */
    private val fixtures = listOf(
        "https://local-user:synthetic-password@example.invalid/v1",
        "https://***@example.invalid/v1",
        "https://user@example.invalid:9443/a/%2F?q=exact#retained",
        // A second @ in the authority is a credential too: the repository's own check reads the raw
        // authority for an @, so this value is userinfo in every kind, and the new rule agrees.
        "https://a@b@example.invalid/v1",
        "https://example.invalid/a/%40b?q=1@2#frag@3",
        "custom+local://example.invalid:9443/a/%2F?q=exact#retained",
        "https://example.invalid/v1",
        "https://example.invalid./v1",
        "https://999.999.999.999/v1",
        "https://exa mple.invalid/v1",
        "https://example.invalid/%zz",
        "https://example.invalid:9443/a",
    )

    private fun settings(kind: String, value: String) =
        mapper.createObjectNode().put(PreviewSelectionSensitiveInput.uriField(kind) ?: error(kind), value)

    @Test fun `a credential in the authority is agreed from both sides`() {
        kinds.forEach { kind ->
            fixtures.filter { value ->
                PreviewSelectionSensitiveInput.hasRecognizedUserinfo(kind, settings(kind, value))
            }.forEach { value ->
                // The cast is the assertion, and it is also the compile-safe form: an Accepted here
                // is a watched failure, not an exception story after the fact.
                val decision = rule.inspect(value) as UriRuleDecision.Refused
                assertEquals(UriRuleRejection.EMBEDDED_CREDENTIALS, decision.reason, "$kind $value")
            }
        }
        // Watched the other way too: every fixture with credentials must reach both checks, so a
        // fixture that stops carrying userinfo for one kind fails here rather than quietly exiting.
        assertEquals(
            kinds.sumOf { kind ->
                fixtures.count { value ->
                    PreviewSelectionSensitiveInput.hasRecognizedUserinfo(kind, settings(kind, value))
                }
            },
            kinds.size * 4,
        )
    }

    @Test fun `a malformed value is agreed as malformed`() {
        kinds.forEach { kind ->
            fixtures.filter { value ->
                !PreviewSelectionSensitiveInput.allows(kind, settings(kind, value)) &&
                    !PreviewSelectionSensitiveInput.hasRecognizedUserinfo(kind, settings(kind, value))
            }.forEach { value ->
                // The cast is the assertion: an Accepted here is a failure, not an exception.
                val decision = rule.inspect(value) as UriRuleDecision.Refused
                assertEquals(UriRuleRejection.MALFORMED, decision.reason, "$kind $value")
            }
        }
    }

    @Test fun `a clear value is never read as credentials`() {
        kinds.forEach { kind ->
            fixtures.filter { value -> PreviewSelectionSensitiveInput.allows(kind, settings(kind, value)) }
                .forEach { value ->
                    val decision = rule.inspect(value)
                    val credential = decision is UriRuleDecision.Refused &&
                        decision.reason == UriRuleRejection.EMBEDDED_CREDENTIALS
                    assertFalse(credential, "$kind $value")
                }
        }
    }
}