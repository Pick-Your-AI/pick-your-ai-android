package ai.pickyour.core.crossclient

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.BigIntegerNode
import com.fasterxml.jackson.databind.node.DecimalNode
import com.fasterxml.jackson.databind.node.IntNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.math.BigInteger

class SemanticComparisonTest {
    private fun eq(message: String, expected: Any?, actual: Any?) = assertEquals(expected, actual, message)
    private fun yes(message: String, condition: Boolean) = assertTrue(condition, message)
    private fun no(message: String, condition: Boolean) = assertFalse(condition, message)
    private val mapper = ScenarioFixtures.mapper

    private fun document(kind: ScenarioKind): ObjectNode = ScenarioFixtures.plain().document(kind)

    private fun memberNames(node: ObjectNode): List<String> = node.properties().map { it.key }

    private fun reversed(node: JsonNode): JsonNode = when {
        node.isObject -> mapper.createObjectNode().also { out ->
            for (name in memberNames(node as ObjectNode).reversed()) out.set<JsonNode>(name, reversed(node.get(name)))
        }
        node.isArray -> mapper.createArrayNode().also { out -> for (element in node) out.add(reversed(element)) }
        else -> node
    }

    private fun holder(value: JsonNode): ObjectNode = mapper.createObjectNode().also { it.set<JsonNode>("n", value) }

    private fun touches(difference: SemanticDifference, member: String) =
        difference.path == "/$member" || difference.path.startsWith("/$member/")

    /** C1: a document equals itself and its re-serialised, key-reversed copy, for all five kinds. */
    @Test
    fun identicalDocumentsHaveNoDifferencesForAllFiveKinds() {
        for (kind in ScenarioKind.entries) {
            val doc = document(kind)
            val same = SemanticComparison.compare(kind, doc, doc)
            yes("$kind: same instance must have no difference, got ${same.differences}", same.isIdentical)
            val copy = mapper.readTree(mapper.writeValueAsBytes(reversed(doc)))
            eq("$kind: reversed key order must keep the same first key last", memberNames(doc).reversed(), memberNames(copy as ObjectNode))
            val result = SemanticComparison.compare(kind, doc, copy)
            eq("$kind: identity differences against a reversed copy", 0, result.identity.size)
            eq("$kind: content differences against a reversed copy", 0, result.content.size)
            eq("$kind: spelling differences against a reversed copy", 0, result.spelling.size)
        }
    }

    /** C2: every top-level member, every applicable mutation, is reported at or under that member's path. */
    @Test
    fun everyTopLevelMemberChangeIsReported() {
        val expectedCounts = mapOf(ScenarioKind.BUILD to 13, ScenarioKind.CATALOG to 5, ScenarioKind.RULESET to 5, ScenarioKind.PRICEBOOK to 5, ScenarioKind.GRAPH to 4)
        for (kind in ScenarioKind.entries) {
            val doc = document(kind)
            val members = memberNames(doc)
            eq("$kind: top-level member count", expectedCounts[kind], members.size)
            var executed = 0
            for (member in members) {
                val value = doc.get(member)
                val mutations = listOf("append", "plusOne", "flip", "arrayAppend", "objectAdd", "remove")
                for (mutation in mutations) {
                    val copy = doc.deepCopy()
                    val applies: Boolean = when (mutation) {
                        "append" -> if (value.isTextual) { copy.put(member, value.textValue() + "x"); true } else false
                        "plusOne" -> if (value.isNumber) { copy.put(member, value.decimalValue().add(BigDecimal.ONE)); true } else false
                        "flip" -> if (value.isBoolean) { copy.put(member, !value.booleanValue()); true } else false
                        "arrayAppend" -> if (value.isArray) { (copy.get(member) as ArrayNode).add("appended"); true } else false
                        "objectAdd" -> if (value.isObject) { (copy.get(member) as ObjectNode).put("added_member", "x"); true } else false
                        "remove" -> { copy.remove(member); true }
                        else -> throw IllegalStateException("unknown mutation $mutation")
                    }
                    if (!applies) continue
                    executed++
                    val result = SemanticComparison.compare(kind, doc, copy)
                    yes("$kind: $mutation on /$member must be reported, got ${result.differences}", result.differences.any { touches(it, member) })
                    val reverse = SemanticComparison.compare(kind, copy, doc)
                    yes("$kind: $mutation on /$member must be reported in the other direction", reverse.differences.any { touches(it, member) })
                }
            }
            yes("$kind: at least one mutation per member must apply, executed $executed for ${members.size} members", executed >= members.size)
        }
    }

    /** C3: identity members are named per kind and kept apart from content members. */
    @Test
    fun identityFieldsAreNamedAndSeparatedFromContent() {
        val literal = mapOf(
            ScenarioKind.BUILD to listOf("id", "revision"), ScenarioKind.CATALOG to listOf("id", "revision"),
            ScenarioKind.RULESET to listOf("id", "version"), ScenarioKind.PRICEBOOK to listOf("id", "revision"),
            ScenarioKind.GRAPH to listOf("id", "revision"),
        )
        for (kind in ScenarioKind.entries) {
            eq("$kind: identity field list", literal[kind], kind.identityFields)
            val doc = document(kind)
            for (member in memberNames(doc)) {
                val copy = doc.deepCopy()
                val value = doc.get(member)
                if (member in literal[kind]!!) {
                    if (value.isTextual) copy.put(member, value.textValue() + "x") else copy.put(member, value.bigIntegerValue() + BigInteger.ONE)
                    val result = SemanticComparison.compare(kind, doc, copy)
                    eq("$kind: changing /$member must give one identity difference", listOf("/$member"), result.identity.map { it.path })
                    eq("$kind: changing /$member must give no content difference", 0, result.content.size)
                } else {
                    copy.remove(member)
                    val result = SemanticComparison.compare(kind, doc, copy)
                    eq("$kind: removing /$member must give no identity difference", 0, result.identity.size)
                    eq("$kind: removing /$member must give one content difference", listOf("/$member"), result.content.map { it.path })
                }
            }
        }
    }

    /** C4: PROVISIONAL (question Q1 on issue #70): equal value with a different scale is SPELLING, a different value is CONTENT. */
    @Test
    fun numberSpellingIsReportedNotSilentlyNormalised() {
        val one = IntNode.valueOf(1)
        val oneZero = DecimalNode.valueOf(BigDecimal("1.0"))
        val oneZeroZero = DecimalNode.valueOf(BigDecimal("1.00"))
        val spelling = SemanticComparison.compare(ScenarioKind.BUILD, holder(one), holder(oneZero))
        eq("1 versus 1.0 is one spelling difference", listOf("/n"), spelling.spelling.map { it.path })
        eq("1 versus 1.0 is no content difference", 0, spelling.content.size)
        eq("1 versus 1.0 is no identity difference", 0, spelling.identity.size)
        eq("1.0 versus 1.00 is one spelling difference", 1, SemanticComparison.compare(ScenarioKind.BUILD, holder(oneZero), holder(oneZeroZero)).spelling.size)
        val exponent = SemanticComparison.compare(ScenarioKind.BUILD, holder(IntNode.valueOf(10)), holder(DecimalNode.valueOf(BigDecimal("1e1"))))
        eq("10 versus 1e1 differs only in scale", 1, exponent.spelling.size)
        val value = SemanticComparison.compare(ScenarioKind.BUILD, holder(one), holder(IntNode.valueOf(2)))
        eq("1 versus 2 is one content difference", listOf("/n"), value.content.map { it.path })
        eq("1 versus 2 is no spelling difference", 0, value.spelling.size)
        val two70 = BigInteger.ONE.shiftLeft(70)
        val big = SemanticComparison.compare(ScenarioKind.BUILD, holder(BigIntegerNode.valueOf(two70)), holder(BigIntegerNode.valueOf(two70 + BigInteger.ONE)))
        eq("2^70 versus 2^70+1 is one content difference", listOf("/n"), big.content.map { it.path })
        val parsed = SemanticComparison.compare(ScenarioKind.BUILD, ScenarioFixtures.read("{\"n\":1180591620717411303424}".toByteArray()), ScenarioFixtures.read("{\"n\":1180591620717411303425}".toByteArray()))
        eq("parsed 2^70 versus 2^70+1 is one content difference", 1, parsed.content.size)
        yes("equal numbers of equal scale are identical", SemanticComparison.compare(ScenarioKind.BUILD, holder(one), holder(IntNode.valueOf(1))).isIdentical)
        val parsedScale = SemanticComparison.compare(ScenarioKind.BUILD, ScenarioFixtures.read("{\"n\":1}".toByteArray()), ScenarioFixtures.read("{\"n\":1.0}".toByteArray()))
        eq("1 versus 1.0, read by the product's reader, is one spelling difference", listOf("/n"), parsedScale.spelling.map { it.path })
        yes("1 versus 1e0 has the same scale, so it is not a spelling difference (limit of question Q1 on issue #70, PROVISIONAL)",
            SemanticComparison.compare(ScenarioKind.BUILD, holder(one), holder(DecimalNode.valueOf(BigDecimal("1e0")))).isIdentical)
    }

    /** C5: array order matters, object key order does not, an empty array is not a missing member. */
    @Test
    fun arrayOrderMattersAndObjectKeyOrderDoesNot() {
        val doc = document(ScenarioKind.BUILD)
        val swapped = doc.deepCopy()
        val selections = swapped.get("selections") as ArrayNode
        val first = selections.get(0).deepCopy<JsonNode>()
        val second = selections.get(1).deepCopy<JsonNode>()
        selections.set(0, second)
        selections.set(1, first)
        val order = SemanticComparison.compare(ScenarioKind.BUILD, doc, swapped)
        no("swapping two selections must be a difference", order.isIdentical)
        yes("swap differences must sit under /selections/0 or /selections/1: ${order.differences}",
            order.differences.all {
                it.path == "/selections/0" || it.path == "/selections/1" ||
                    it.path.startsWith("/selections/0/") || it.path.startsWith("/selections/1/")
            })
        eq("the swap is a content difference only", 0, order.identity.size)
        val keys = doc.deepCopy()
        val objectives = keys.get("objectives") as ObjectNode
        val names = memberNames(objectives)
        val a = objectives.get(names[0]); val b = objectives.get(names[1])
        objectives.remove(names[0]); objectives.remove(names[1])
        objectives.set<JsonNode>(names[1], b); objectives.set<JsonNode>(names[0], a)
        no("the key swap must really change the order", memberNames(objectives) == names)
        yes("swapping two object keys is not a difference", SemanticComparison.compare(ScenarioKind.BUILD, doc, keys).isIdentical)
        val catalog = document(ScenarioKind.CATALOG)
        val emptied = catalog.deepCopy().also { it.set<JsonNode>("items", mapper.createArrayNode()) }
        val missing = catalog.deepCopy().also { it.remove("items") }
        yes("empty array versus empty array is identical", SemanticComparison.compare(ScenarioKind.CATALOG, emptied, emptied.deepCopy()).isIdentical)
        val gap = SemanticComparison.compare(ScenarioKind.CATALOG, emptied, missing)
        eq("an empty array versus a missing member is one difference at /items", listOf("/items"), gap.differences.map { it.path })
        val mixed = SemanticComparison.compare(ScenarioKind.BUILD, holder(TextNode.valueOf("1")), holder(IntNode.valueOf(1)))
        eq("the string \"1\" versus the number 1 is one content difference at /n", listOf("/n"), mixed.content.map { it.path })
        eq("the string \"1\" versus the number 1 is the only difference", 1, mixed.differences.size)
    }
}
