package ai.pickyour.core.preview

import ai.pickyour.core.drafts.*
import ai.pickyour.core.importing.JsonInputLimits
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Synthetic envelope-bound replacements; no URI or credential reference is accessed. */
class PreviewTypedFieldBudgetTest {
    private val mapper = ObjectMapper()
    private val limits = JsonInputLimits()

    private fun value(field: String, size: Int): String {
        val prefix = when (field) {
            "credential_ref", "account_ref" -> "secret://fixture/"
            "weights_uri", "api_base_url" -> "urn:fixture:"
            else -> "synthetic-"
        }
        return prefix + "a".repeat(size - prefix.length)
    }

    private fun source(kind: String, first: String, second: String): LocalSelection {
        val settings = mapper.createObjectNode().put(first, value(first, 500)).put(second, value(second, 6_000))
        if (kind == "model") settings.put("precision", "fp16")
        if (kind == "hosting_platform") settings.put("network_isolation", "private")
        val node = SelectionFixtures.node(kind, "sel_budget", "retained", false).put("notes", "synthetic retained notes")
        node.set<JsonNode>("settings", settings)
        val padding = node.putObject("extensions").putObject("x_budget").putArray("padding")
        repeat(63) { padding.add("p".repeat(limits.maxStringLength)) }
        padding.add("")
        val remaining = limits.maxBytes - 128 - mapper.writeValueAsBytes(node).size
        check(remaining in 1..limits.maxStringLength)
        padding.set(padding.size() - 1, mapper.nodeFactory.textNode("p".repeat(remaining)))
        assertEquals(limits.maxBytes - 128, mapper.writeValueAsBytes(node).size)
        return LocalSelection.fromJson(node)
    }

    private fun prepare(source: LocalSelection, settings: ObjectNode): PreviewSelectionPreparation = when (source.kind) {
        "model" -> PreviewModelSettings.configure(source, PreviewModelSettings.initial(source).copy(
            credentialRef = settings.get("credential_ref")?.textValue(),
            weightsUri = settings.get("weights_uri")?.textValue())).preparation
        "model_provider" -> PreviewModelProviderSettings.configure(source, PreviewModelProviderInput(
            region = settings.get("region")?.textValue(), credentialRef = settings.get("credential_ref")?.textValue(),
            apiBaseUrl = settings.get("api_base_url")?.textValue())).preparation
        "hosting_platform" -> PreviewHostingPlatformSettings.configure(source, PreviewHostingPlatformInput(
            region = settings.get("region")?.textValue(), accountRef = settings.get("account_ref")?.textValue(),
            networkIsolation = settings.get("network_isolation")?.textValue())).preparation
        else -> error("Unexpected synthetic editor")
    }

    private fun replacements(kind: String, pairs: List<Pair<String, String>>) {
        for ((left, right) in pairs) for ((growing, shrinking) in listOf(left to right, right to left)) {
            for (retainedSize in listOf<Int?>(null, 500)) {
                val source = source(kind, growing, shrinking)
                val snapshot = source.toJson()
                val settingsSnapshot = source.settings
                val desired = source.settings.put(growing, value(growing, 6_000))
                if (retainedSize == null) desired.remove(shrinking) else desired.put(shrinking, value(shrinking, retainedSize))
                val expected = LocalSelection.fromJson(snapshot.deepCopy().also { it.set<JsonNode>("settings", desired) })
                assertTrue(PreviewSelectionForms.configure(source, desired.toString()) is PreviewSelectionPreparation.Ready)
                val prepared = prepare(source, desired)
                assertTrue(prepared is PreviewSelectionPreparation.Ready, "$kind $growing replacing $shrinking ($retainedSize)")
                val before = DraftContent("retained title", components = DraftSelections(listOf(source)))
                val changed = DraftSelectionCommands.apply(before, (prepared as PreviewSelectionPreparation.Ready).command)
                assertTrue(changed is SelectionEdit.Ready)
                assertEquals(expected, (changed as SelectionEdit.Ready).content.components.selections.single())
                assertEquals(snapshot, source.toJson())
                assertEquals(settingsSnapshot, source.settings)
                assertEquals(source, before.components.selections.single())
            }
        }
    }

    private fun oversized(kind: String, first: String, second: String) {
        val source = source(kind, first, second)
        val snapshot = source.toJson()
        val desired = source.settings.put(first, value(first, 6_000))
        assertTrue(desired.toString().length < PreviewSelectionForms.MAX_SETTINGS_TEXT)
        assertThrows(IllegalArgumentException::class.java) {
            LocalSelection.fromJson(snapshot.deepCopy().also { it.set<JsonNode>("settings", desired) })
        }
        assertSame(PreviewSelectionPreparation.Invalid, PreviewSelectionForms.configure(source, desired.toString()))
        assertSame(PreviewSelectionPreparation.Invalid, prepare(source, desired))
        assertEquals(snapshot, source.toJson())
    }

    @Test fun modelReplacementsValidateTheRequestedSelectionInBothDirections() =
        replacements("model", listOf("credential_ref" to "weights_uri"))

    @Test fun providerReplacementsValidateEveryTextPairInBothDirections() =
        replacements("model_provider", listOf("region" to "credential_ref", "region" to "api_base_url", "credential_ref" to "api_base_url"))

    @Test fun hostingReplacementsValidateTheRequestedSelectionInBothDirections() =
        replacements("hosting_platform", listOf("region" to "account_ref"))

    @Test fun modelStillRejectsAnOversizedFinalSelection() = oversized("model", "credential_ref", "weights_uri")
    @Test fun providerStillRejectsAnOversizedFinalSelection() = oversized("model_provider", "region", "api_base_url")
    @Test fun hostingStillRejectsAnOversizedFinalSelection() = oversized("hosting_platform", "region", "account_ref")
}
