package ai.pickyour.core.contracts

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Wire decoding preserves the independently supplied finding axes; it does not evaluate them. */
class FrozenEvidenceAxesTest {
    @Test fun `outcome severity and opaque evidence survive every combination and round trip`() {
        val mapper = ObjectMapper()
        val original = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/evaluation-report.json"))
            .use { mapper.readTree(it) as ObjectNode }
        val decoder = FrozenEvaluationReportDecoder()
        for (outcome in FrozenFindingOutcome.entries) {
            for (severity in FrozenFindingSeverity.entries) {
                val input = original.deepCopy()
                val finding = input["findings"][0] as ObjectNode
                finding.put("outcome", outcome.encoded).put("severity", severity.encoded)
                val row = mapper.createObjectNode().put("path", "/spec/capability")
                    .put("observed", "unknown").put("expected", true).put("source_version", "1.0.0")
                finding.putArray("evidence").add(row)
                fun decode(json: String): FrozenReportFinding {
                    val result = decoder.decode(json.byteInputStream()) as FrozenEvaluationReportDecoding.Decoded
                    return result.report.findings.first()
                }
                val result = decoder.decode(input.toString().byteInputStream()) as FrozenEvaluationReportDecoding.Decoded
                for (actual in listOf(result.report.findings.first(), decode(result.report.json))) {
                    assertEquals(outcome, actual.outcome)
                    assertEquals(severity, actual.severity)
                    val evidence = requireNotNull(actual.evidence).single()
                    assertEquals("/spec/capability", evidence.path)
                    assertEquals("\"unknown\"", evidence.observed?.json)
                    assertEquals("true", evidence.expected?.json)
                    assertEquals("1.0.0", evidence.sourceVersion)
                }
            }
        }
    }
}
