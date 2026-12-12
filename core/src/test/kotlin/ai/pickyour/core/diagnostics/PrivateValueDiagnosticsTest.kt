package ai.pickyour.core.diagnostics

import ai.pickyour.core.drafts.BuildForkNote
import ai.pickyour.core.drafts.BuildForkNoteKind
import ai.pickyour.core.evidence.answers.Cd1Finding
import ai.pickyour.core.evidence.answers.Cd1Outcome
import ai.pickyour.core.evidence.answers.Cd1Position
import ai.pickyour.core.evidence.answers.Cd1Severity
import ai.pickyour.core.evidence.answers.Cd1State
import ai.pickyour.core.preview.PreviewDraftRestoration
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Field
import java.lang.reflect.Modifier

private const val MARKER = "seeded-marker-7f3a9c"

private val textTypes: List<Class<*>> =
    listOf(String::class.java, ByteArray::class.java, Collection::class.java, Map::class.java, JsonNode::class.java)

/** The one guard every test uses: a string form that contains the seeded marker is a leak. */
private fun leaks(instance: Any): Boolean = instance.toString().contains(MARKER)

private fun assertHidesMarker(name: String, instance: Any) {
    assertTrue(instance.toString().isNotEmpty(), "$name string form is empty")
    assertFalse(leaks(instance), "$name string form leaked the seeded marker")
}

private fun seededAnswerNode(): JsonNode = ObjectMapper().createObjectNode().put("answer", MARKER)

/** Cd1AnswerIndex.Record is private and nested, so it is built by reflection. */
private fun seededRecord(): Any {
    val ctor = Class.forName("ai.pickyour.core.evidence.answers.Cd1AnswerIndex\$Record").declaredConstructors.single()
    ctor.setAccessible(true)
    return ctor.newInstance(MARKER, Cd1State.PROVIDED, seededAnswerNode(), MARKER, true)
}

private fun seededFinding(): Cd1Finding = Cd1Finding(
    ruleId = MARKER,
    severity = Cd1Severity.INFO,
    outcome = Cd1Outcome.FAIL,
    reason = MARKER,
    position = Cd1Position.ASSERTION,
    answerState = Cd1State.PROVIDED,
    sourcePath = MARKER,
    presetSource = MARKER,
    assumption = true,
)

/** GuidanceSelection is private to its file, so it is built by reflection. */
private fun seededGuidanceSelection(): Any {
    val ctor = Class.forName("ai.pickyour.core.evaluation.GuidanceSelection").declaredConstructors.single()
    ctor.setAccessible(true)
    return ctor.newInstance(MARKER, MARKER, MARKER, true)
}

private fun seededBuildForkNote(): BuildForkNote = BuildForkNote(BuildForkNoteKind.UNAVAILABLE, MARKER)

private fun seededRestoration(): PreviewDraftRestoration = PreviewDraftRestoration(MARKER, true)

private fun seededCases(): List<Pair<String, Any>> = listOf(
    "Cd1AnswerIndex.Record" to seededRecord(),
    "Cd1Finding" to seededFinding(),
    "GuidanceSelection" to seededGuidanceSelection(),
    "BuildForkNote" to seededBuildForkNote(),
    "PreviewDraftRestoration" to seededRestoration(),
)

private fun instanceFields(value: Any): List<Field> =
    value.javaClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }

/** True when a text, byte, json, map or collection value carries the marker; ai.pickyour objects are walked. */
private fun carriesMarker(value: Any?, depth: Int = 0): Boolean {
    if (value == null || depth > 6) return false
    return when (value) {
        is String -> value.contains(MARKER)
        is ByteArray -> String(value, Charsets.UTF_8).contains(MARKER)
        is JsonNode -> value.toString().contains(MARKER)
        is Map<*, *> -> value.entries.any { carriesMarker(it.key, depth + 1) || carriesMarker(it.value, depth + 1) }
        is Collection<*> -> value.any { carriesMarker(it, depth + 1) }
        else -> value.javaClass.name.startsWith("ai.pickyour.") &&
            instanceFields(value).any { f -> f.setAccessible(true); carriesMarker(f.get(value), depth + 1) }
    }
}

/** Every top-level field of a text, byte, json, collection or map type must carry the marker, so a new unseeded field fails. */
private fun assertEverySeededField(name: String, instance: Any) {
    val fields = instanceFields(instance)
    assertTrue(fields.isNotEmpty(), "$name has no fields to check")
    for (field in fields) {
        if (textTypes.none { it.isAssignableFrom(field.type) }) continue
        field.setAccessible(true)
        assertTrue(carriesMarker(field.get(instance)), "$name.${field.name} carried no seeded marker")
    }
}

/** Calls the generated copy through reflection, with the same values the instance was built from. */
private fun copyOf(instance: Any, vararg args: Any?): Any {
    val copy = instance.javaClass.methods.single { it.name == "copy" }
    copy.setAccessible(true)
    return copy.invoke(instance, *args)!!
}

private fun field(instance: Any, name: String): Any? {
    val f = instance.javaClass.getDeclaredField(name)
    f.setAccessible(true)
    return f.get(instance)
}

private fun assertValueSemantics(name: String, first: Any, second: Any, copy: Any) {
    assertEquals(first, second, "$name equality changed for equal construction")
    assertEquals(first.hashCode(), second.hashCode(), "$name hashCode changed for equal construction")
    assertEquals(first, copy, "$name copy changed equality")
    assertEquals(first.hashCode(), copy.hashCode(), "$name copy changed hashCode")
}

class PrivateValueDiagnosticsTest {
    @Test
    fun `Cd1AnswerIndex Record default string hides the seeded marker`() {
        assertHidesMarker("Cd1AnswerIndex.Record", seededRecord())
    }

    @Test
    fun `Cd1Finding default string hides the seeded marker`() {
        assertHidesMarker("Cd1Finding", seededFinding())
    }

    @Test
    fun `GuidanceSelection default string hides the seeded marker`() {
        assertHidesMarker("GuidanceSelection", seededGuidanceSelection())
    }

    @Test
    fun `BuildForkNote default string hides the seeded marker`() {
        assertHidesMarker("BuildForkNote", seededBuildForkNote())
    }

    @Test
    fun `PreviewDraftRestoration default string hides the seeded marker`() {
        assertHidesMarker("PreviewDraftRestoration", seededRestoration())
    }

    @Test
    fun `every seeded case carries the marker in every text byte json and collection field`() {
        for ((name, instance) in seededCases()) assertEverySeededField(name, instance)
    }

    @Test
    fun `firing control a generated string form is flagged and an overridden one is not`() {
        data class Leaky(val text: String)
        data class Redacted(val text: String) {
            override fun toString() = "Redacted"
        }
        assertTrue(leaks(Leaky(MARKER)), "control: a generated string form must be flagged")
        assertFalse(leaks(Redacted(MARKER)), "control: an overridden string form must not be flagged")
    }

    @Test
    fun `redacted types keep equality hash code and accessors`() {
        val record = seededRecord()
        assertValueSemantics("Cd1AnswerIndex.Record", record, seededRecord(),
            copyOf(record, MARKER, Cd1State.PROVIDED, seededAnswerNode(), MARKER, true))
        assertEquals(MARKER, field(record, "path"))

        val finding = seededFinding()
        assertValueSemantics("Cd1Finding", finding, seededFinding(),
            copyOf(finding, MARKER, Cd1Severity.INFO, Cd1Outcome.FAIL, MARKER, Cd1Position.ASSERTION,
                Cd1State.PROVIDED, MARKER, MARKER, true))
        assertEquals(MARKER, finding.sourcePath)

        val selection = seededGuidanceSelection()
        assertValueSemantics("GuidanceSelection", selection, seededGuidanceSelection(),
            copyOf(selection, MARKER, MARKER, MARKER, true))
        assertEquals(MARKER, field(selection, "id"))

        val note = seededBuildForkNote()
        assertValueSemantics("BuildForkNote", note, seededBuildForkNote(),
            copyOf(note, BuildForkNoteKind.UNAVAILABLE, MARKER))
        assertEquals(MARKER, note.path)

        val restoration = seededRestoration()
        assertValueSemantics("PreviewDraftRestoration", restoration, seededRestoration(),
            copyOf(restoration, MARKER, true))
        assertEquals(MARKER, restoration.baselineIdentity)
    }
}
