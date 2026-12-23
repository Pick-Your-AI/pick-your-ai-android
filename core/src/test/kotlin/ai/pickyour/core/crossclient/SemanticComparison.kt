package ai.pickyour.core.crossclient

import com.fasterxml.jackson.databind.JsonNode

internal enum class ScenarioKind(val resourceName: String, val identityFields: List<String>) {
    BUILD("build", listOf("id", "revision")),
    CATALOG("catalog", listOf("id", "revision")),
    RULESET("ruleset", listOf("id", "version")),
    PRICEBOOK("pricebook", listOf("id", "revision")),
    GRAPH("dependency-graph", listOf("id", "revision")),
}

internal enum class DifferenceClass { IDENTITY, CONTENT, SPELLING }

/** [path] is a JSON pointer such as "/revision" or "/selections/0/id"; the empty path is the document root. */
internal data class SemanticDifference(val path: String, val kind: DifferenceClass, val left: String?, val right: String?)

internal class SemanticResult(val differences: List<SemanticDifference>) {
    val identity: List<SemanticDifference> get() = differences.filter { it.kind == DifferenceClass.IDENTITY }
    val content: List<SemanticDifference> get() = differences.filter { it.kind == DifferenceClass.CONTENT }
    val spelling: List<SemanticDifference> get() = differences.filter { it.kind == DifferenceClass.SPELLING }
    val isIdentical: Boolean get() = differences.isEmpty()
}

internal object SemanticComparison {
    /**
     * PROVISIONAL (question Q1 on issue #70): numbers equal in decimal value but written with a different scale are SPELLING, not CONTENT;
     * a different decimal value is CONTENT (IDENTITY when the top-level member is one of kind.identityFields).
     * Objects: member order does not matter; a missing or extra member is a difference at that member's path.
     * Arrays: ordered, element by element; extra elements are differences at their own index.
     */
    fun compare(kind: ScenarioKind, left: JsonNode, right: JsonNode): SemanticResult {
        val raw = mutableListOf<Raw>()
        if (left.isObject && right.isObject) {
            val names = linkedSetOf<String>()
            names.addAll(kind.identityFields)
            left.properties().forEach { names.add(it.key) }
            right.properties().forEach { names.add(it.key) }
            for (name in names) {
                val before = raw.size
                walk("/" + escape(name), left.get(name), right.get(name), raw)
                val identity = name in kind.identityFields
                for (index in before until raw.size) {
                    val item = raw[index]
                    if (item.kind == null) raw[index] = item.copy(kind = if (identity) DifferenceClass.IDENTITY else DifferenceClass.CONTENT)
                }
            }
        } else {
            walk("", left, right, raw)
            for (index in raw.indices) if (raw[index].kind == null) raw[index] = raw[index].copy(kind = DifferenceClass.CONTENT)
        }
        return SemanticResult(raw.map { SemanticDifference(it.path, it.kind!!, it.left, it.right) })
    }

    /** kind null means "a value difference, class decided by the caller from the top-level member". */
    private data class Raw(val path: String, val kind: DifferenceClass?, val left: String?, val right: String?)

    private fun escape(name: String): String = name.replace("~", "~0").replace("/", "~1")

    private fun walk(path: String, a: JsonNode?, b: JsonNode?, out: MutableList<Raw>) {
        val left = if (a == null || a.isMissingNode) null else a
        val right = if (b == null || b.isMissingNode) null else b
        when {
            left == null && right == null -> Unit
            left == null || right == null -> out.add(Raw(path, null, left?.toString(), right?.toString()))
            left.isNumber && right.isNumber -> {
                val x = left.decimalValue()
                val y = right.decimalValue()
                if (x.compareTo(y) != 0) out.add(Raw(path, null, left.toString(), right.toString()))
                else if (x.scale() != y.scale()) out.add(Raw(path, DifferenceClass.SPELLING, left.toString(), right.toString()))
            }
            left.isObject && right.isObject -> {
                val names = linkedSetOf<String>()
                left.properties().forEach { names.add(it.key) }
                right.properties().forEach { names.add(it.key) }
                for (name in names) walk("$path/${escape(name)}", left.get(name), right.get(name), out)
            }
            left.isArray && right.isArray -> {
                for (index in 0 until maxOf(left.size(), right.size())) {
                    walk("$path/$index", if (index < left.size()) left.get(index) else null, if (index < right.size()) right.get(index) else null, out)
                }
            }
            left.nodeType != right.nodeType -> out.add(Raw(path, null, left.toString(), right.toString()))
            left != right -> out.add(Raw(path, null, left.toString(), right.toString()))
        }
    }
}
