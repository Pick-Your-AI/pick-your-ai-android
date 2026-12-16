package ai.pickyour.core.crossclient

import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature
import com.fasterxml.jackson.databind.node.ObjectNode
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

internal data class ScenarioPins(
    val catalogId: String, val catalogRevision: BigInteger,
    val rulesetId: String, val rulesetVersion: String,
    val graphId: String, val graphRevision: BigInteger,
    val pricebookId: String, val pricebookRevision: BigInteger,
    val buildId: String, val buildRevision: BigInteger,
) {
    /** Names of the properties whose values differ, in declaration order. Empty = equal. */
    fun diff(other: ScenarioPins): List<String> {
        val names = mutableListOf<String>()
        if (catalogId != other.catalogId) names.add("catalogId")
        if (catalogRevision != other.catalogRevision) names.add("catalogRevision")
        if (rulesetId != other.rulesetId) names.add("rulesetId")
        if (rulesetVersion != other.rulesetVersion) names.add("rulesetVersion")
        if (graphId != other.graphId) names.add("graphId")
        if (graphRevision != other.graphRevision) names.add("graphRevision")
        if (pricebookId != other.pricebookId) names.add("pricebookId")
        if (pricebookRevision != other.pricebookRevision) names.add("pricebookRevision")
        if (buildId != other.buildId) names.add("buildId")
        if (buildRevision != other.buildRevision) names.add("buildRevision")
        return names
    }

    companion object {
        /** Reads each document's OWN id / version / revision; never reads a build lock. */
        fun fromVariant(variant: ScenarioVariant): ScenarioPins = ScenarioPins(
            catalogId = variant.catalog["id"].textValue(), catalogRevision = variant.catalog["revision"].bigIntegerValue(),
            rulesetId = variant.ruleset["id"].textValue(), rulesetVersion = variant.ruleset["version"].textValue(),
            graphId = variant.graph["id"].textValue(), graphRevision = variant.graph["revision"].bigIntegerValue(),
            pricebookId = variant.pricebook["id"].textValue(), pricebookRevision = variant.pricebook["revision"].bigIntegerValue(),
            buildId = variant.build["id"].textValue(), buildRevision = variant.build["revision"].bigIntegerValue(),
        )
    }
}

internal class ScenarioVariant(
    val build: ObjectNode, val catalog: ObjectNode, val ruleset: ObjectNode,
    val graph: ObjectNode, val pricebook: ObjectNode,
) {
    val pins: ScenarioPins get() = ScenarioPins.fromVariant(this)

    fun document(kind: ScenarioKind): ObjectNode = when (kind) {
        ScenarioKind.BUILD -> build
        ScenarioKind.CATALOG -> catalog
        ScenarioKind.RULESET -> ruleset
        ScenarioKind.PRICEBOOK -> pricebook
        ScenarioKind.GRAPH -> graph
    }

    fun deepCopy(): ScenarioVariant = ScenarioVariant(build.deepCopy(), catalog.deepCopy(), ruleset.deepCopy(), graph.deepCopy(), pricebook.deepCopy())
}

internal object ScenarioFixtures {
    /** The test fixtures' own mapper: it reads the frozen example files, builds in-memory variants and serialises the fixture documents; the product does not read or write with it (`read` below calls the product's reader). Its trailing-zero setting is off, so a parsed 1.0 stays 1.0. */
    val mapper: ObjectMapper = ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
        .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)

    /** Reads the bytes with the product's own reader, the one the draft store and the archive index use, so documents the product wrote are read the way the product reads them: a decimal number keeps the scale it was written with, so 0.40 stays 0.40 (the reader rejects a scale beyond plus or minus 10000, and a number longer than its length limit). */
    fun read(bytes: ByteArray): ObjectNode {
        val result = BoundedJsonReader().read(bytes.inputStream())
        if (result is JsonInputResult.Parsed) return result.value
        throw AssertionError("the product reader did not accept the document")
    }

    private fun load(kind: ScenarioKind): ObjectNode =
        ScenarioFixtures::class.java.getResourceAsStream("/contracts/v1/examples/${kind.resourceName}.json")!!
            .use { mapper.readTree(it) as ObjectNode }

    /** The frozen examples exactly as stored on the test classpath (all revisions 1); fresh copies each call. */
    fun plain(): ScenarioVariant = ScenarioVariant(
        build = load(ScenarioKind.BUILD), catalog = load(ScenarioKind.CATALOG), ruleset = load(ScenarioKind.RULESET),
        graph = load(ScenarioKind.GRAPH), pricebook = load(ScenarioKind.PRICEBOOK),
    )

    /** In-memory variant: catalog revision 3, pricebook revision 5, graph revision 7, build revision 19; locks rewritten to agree. */
    fun distinct(): ScenarioVariant = revised(BigInteger.valueOf(3))

    /** Like distinct() but the catalog revision is 2^70 so any narrowing to Long is caught. */
    fun huge(): ScenarioVariant = revised(BigInteger.ONE.shiftLeft(70))

    private fun revised(catalogRevision: BigInteger): ScenarioVariant {
        val variant = plain()
        variant.catalog.put("revision", catalogRevision)
        variant.pricebook.put("revision", BigInteger.valueOf(5))
        variant.graph.put("revision", BigInteger.valueOf(7))
        variant.build.put("revision", BigInteger.valueOf(19))
        val locks = variant.build["locks"] as ObjectNode
        locks.put("catalog_snapshot_id", variant.catalog["id"].textValue())
        locks.put("ruleset_id", variant.ruleset["id"].textValue())
        locks.put("ruleset_version", variant.ruleset["version"].textValue())
        locks.put("dependency_graph_id", variant.graph["id"].textValue())
        locks.put("dependency_graph_revision", variant.graph["revision"].bigIntegerValue())
        locks.put("pricebook_id", variant.pricebook["id"].textValue())
        return variant
    }

    /** Relative path (with / separators) -> sha-256 hex of every regular file under root, recursive. */
    fun directoryHashes(root: Path): Map<String, String> {
        val result = sortedMapOf<String, String>()
        Files.walk(root).use { stream ->
            val iterator = stream.iterator()
            while (iterator.hasNext()) {
                val file = iterator.next()
                if (!Files.isRegularFile(file)) continue
                val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))
                result[root.relativize(file).joinToString("/")] = digest.joinToString("") { "%02x".format(it.toInt() and 255) }
            }
        }
        return result
    }
}
