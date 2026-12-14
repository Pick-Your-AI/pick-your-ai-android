package ai.pickyour.core.conformance

import ai.pickyour.core.contracts.*
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class CrossClientFixtureTest {
    @TestFactory
    fun exactNeutralWireCases(): List<DynamicTest> {
        val adapter = CrossClientFixtureAdapter()
        val mapper = ObjectMapper()
        return CrossClientFixtures.load().map { fixture ->
            DynamicTest.dynamicTest("wire:${fixture.id}") {
                val actual = adapter.observe(fixture)
                assertEquals(fixture.expected, actual.accepted, fixture.id)
                assertEquals(if (fixture.expected) true else null, actual.preserved, fixture.id)
                println("ANDROID_WIRE_CASE " + mapper.writeValueAsString(actual))
            }
        }
    }

    @Test
    fun findingEvidenceRetainsReasonScopeAndDeclaredMeasuredAcrossSourceVersions() {
        val mapper = ObjectMapper()
        val report = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/evaluation-report.json"))
            .use { mapper.readTree(it) as ObjectNode }
        val finding = report["findings"][0] as ObjectNode
        // Source versions are opaque evidence labels. They do not select or activate a source.
        val evidence = finding.putArray("evidence")
        for ((version, suffix) in listOf("1.0.0" to "old", "2.0.0" to "new")) {
            val row = evidence.addObject().put("path", "/synthetic/$suffix/capability")
                .put("source_version", version)
            row.putObject("observed").put("reason", "synthetic-reason-$suffix")
                .put("scope", "synthetic-scope-$suffix").put("declared", 128).put("measured", 96)
        }
        val bytes = mapper.writeValueAsBytes(report)
        val fixture = WireFixture("android-49-evidence-source-versions", FrozenDocument.EVALUATION_REPORT,
            bytes.toString(Charsets.UTF_8), CrossClientFixtures.sha256(bytes), true)
        val observation = CrossClientFixtureAdapter().observe(fixture)
        assertTrue(observation.accepted)
        assertEquals(true, observation.preserved)
        val decoder = FrozenEvaluationReportDecoder()
        val first = (decoder.decode(bytes.inputStream()) as FrozenEvaluationReportDecoding.Decoded).report
        val second = (decoder.decode(first.json.byteInputStream()) as FrozenEvaluationReportDecoding.Decoded).report
        for (decoded in listOf(first, second)) {
            val rows = requireNotNull(decoded.findings.first().evidence)
            assertEquals(2, rows.size)
            for ((index, suffix) in listOf("old", "new").withIndex()) {
                assertEquals("/synthetic/$suffix/capability", rows[index].path)
                assertEquals(if (index == 0) "1.0.0" else "2.0.0", rows[index].sourceVersion)
                val value = mapper.readTree(requireNotNull(rows[index].observed).json)
                assertEquals("synthetic-reason-$suffix", value["reason"].textValue())
                assertEquals("synthetic-scope-$suffix", value["scope"].textValue())
                assertEquals(128, value["declared"].intValue())
                assertEquals(96, value["measured"].intValue())
            }
        }
    }

    @Test
    fun tamperedOrTruncatedFixtureTransportCannotReachTheAdapter() {
        val original = javaClass.getResourceAsStream("/conformance/cross-client-v1.json.gz")!!.use { it.readBytes() }
        assertThrows(IllegalArgumentException::class.java) { CrossClientFixtures.load(original.copyOf(original.size - 1).inputStream()) }
        val changed = original.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { CrossClientFixtures.load(changed.inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { CrossClientFixtures.load((original + byteArrayOf(0)).inputStream()) }
    }

    @Test
    fun changedPayloadCannotReuseAQualifiedFixtureIdentity() {
        val fixture = CrossClientFixtures.load().first()
        assertThrows(IllegalArgumentException::class.java) {
            CrossClientFixtureAdapter().observe(fixture.copy(payloadJSON = fixture.payloadJSON + " "))
        }
    }
}
