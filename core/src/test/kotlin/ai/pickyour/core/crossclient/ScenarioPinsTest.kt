package ai.pickyour.core.crossclient

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier
import java.math.BigInteger

class ScenarioPinsTest {
    private fun eq(message: String, expected: Any?, actual: Any?) = assertEquals(expected, actual, message)
    private val two70: BigInteger = BigInteger.ONE.shiftLeft(70)

    private fun checkLocks(label: String, variant: ScenarioVariant) {
        val pins = variant.pins
        val locks = variant.build["locks"]
        eq("$label: catalog_snapshot_id must equal the catalog's own id", pins.catalogId, locks["catalog_snapshot_id"].textValue())
        eq("$label: ruleset_id must equal the ruleset's own id", pins.rulesetId, locks["ruleset_id"].textValue())
        eq("$label: ruleset_version must equal the ruleset's own version", pins.rulesetVersion, locks["ruleset_version"].textValue())
        eq("$label: dependency_graph_id must equal the graph's own id", pins.graphId, locks["dependency_graph_id"].textValue())
        eq("$label: dependency_graph_revision must equal the graph's own revision", pins.graphRevision, locks["dependency_graph_revision"].bigIntegerValue())
        eq("$label: pricebook_id must equal the pricebook's own id", pins.pricebookId, locks["pricebook_id"].textValue())
    }

    /** P1: the six build locks agree with the pinned documents; the record has exactly ten properties. */
    @Test
    fun pinsFromFixturesMatchBuildLocksForEveryLockField() {
        val plain = ScenarioFixtures.plain()
        val distinct = ScenarioFixtures.distinct()
        checkLocks("plain", plain)
        checkLocks("distinct", distinct)
        // Literal values, so reading one document's value from another document is caught.
        eq("plain pins", ScenarioPins(
            "catalog.fixture.1", BigInteger.ONE, "rules.fixture.1", "1.0.0", "dependencies.core.1", BigInteger.ONE,
            "prices.fixture.1", BigInteger.ONE, "build.fixture.1", BigInteger.ONE), plain.pins)
        eq("distinct pins", ScenarioPins(
            "catalog.fixture.1", BigInteger.valueOf(3), "rules.fixture.1", "1.0.0", "dependencies.core.1", BigInteger.valueOf(7),
            "prices.fixture.1", BigInteger.valueOf(5), "build.fixture.1", BigInteger.valueOf(19)), distinct.pins)
        eq("huge catalog revision must be exactly 2^70", two70, ScenarioFixtures.huge().pins.catalogRevision)
        eq("2^70 literal", BigInteger("1180591620717411303424"), two70)
        val properties = ScenarioPins::class.java.declaredFields.filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
        eq("the pins record must have exactly ten properties", 10, properties.size)
        eq("PROPERTY_COUNT must be 10", 10, ScenarioPins.PROPERTY_COUNT)
    }

    /** P2: change only one property; diff names exactly that property. */
    @Test
    fun eachPinFieldMismatchIsNamedAlone() {
        val base = ScenarioFixtures.huge().pins
        val cases: List<Pair<String, (ScenarioPins) -> ScenarioPins>> = listOf(
            "catalogId" to { p: ScenarioPins -> p.copy(catalogId = p.catalogId + "x") },
            "catalogRevision" to { p: ScenarioPins -> p.copy(catalogRevision = p.catalogRevision + BigInteger.ONE) },
            "rulesetId" to { p: ScenarioPins -> p.copy(rulesetId = p.rulesetId + "x") },
            "rulesetVersion" to { p: ScenarioPins -> p.copy(rulesetVersion = p.rulesetVersion + "x") },
            "graphId" to { p: ScenarioPins -> p.copy(graphId = p.graphId + "x") },
            "graphRevision" to { p: ScenarioPins -> p.copy(graphRevision = p.graphRevision + BigInteger.ONE) },
            "pricebookId" to { p: ScenarioPins -> p.copy(pricebookId = p.pricebookId + "x") },
            "pricebookRevision" to { p: ScenarioPins -> p.copy(pricebookRevision = p.pricebookRevision + BigInteger.ONE) },
            "buildId" to { p: ScenarioPins -> p.copy(buildId = p.buildId + "x") },
            "buildRevision" to { p: ScenarioPins -> p.copy(buildRevision = p.buildRevision + BigInteger.ONE) },
        )
        eq("the case list must cover every property", ScenarioPins.PROPERTY_COUNT, cases.size)
        val declared = ScenarioPins::class.java.declaredFields.filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }.map { it.name }
        eq("the case names must be the declared property names", declared.toSet(), cases.map { it.first }.toSet())
        eq("equal pins have no difference", emptyList<String>(), base.diff(base.copy()))
        for ((name, change) in cases) {
            eq("changing only $name must name only $name", listOf(name), base.diff(change(base)))
        }
        eq("catalogRevision 2^70 vs 2^70+1", listOf("catalogRevision"), base.diff(base.copy(catalogRevision = two70 + BigInteger.ONE)))
        eq("difference above bit 64 must be seen", listOf("catalogRevision"), base.diff(base.copy(catalogRevision = two70 + BigInteger.ONE.shiftLeft(64))))
    }

    /** P3: the example's locks object has exactly six members, none of them a catalog or pricebook revision. */
    @Test
    fun buildLocksPinNeitherCatalogRevisionNorPricebookRevision() {
        val locks = ScenarioFixtures.plain().build["locks"] as ObjectNode
        val names = locks.properties().map { it.key }.toSet()
        eq("the build locks must be exactly these six members", setOf(
            "catalog_snapshot_id", "ruleset_id", "ruleset_version", "dependency_graph_id", "dependency_graph_revision", "pricebook_id"), names)
        eq("six lock members", 6, locks.size())
    }
}
