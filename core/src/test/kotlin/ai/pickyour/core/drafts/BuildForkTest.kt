package ai.pickyour.core.drafts

import ai.pickyour.core.contracts.ContractDecimal
import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import ai.pickyour.core.importing.JsonRejection
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.math.BigInteger
import java.security.MessageDigest

/** JVM checks of the prepare-only fork layer on the synthetic frozen Build example; nothing here is a real share or a device result. */
class BuildForkTest {
    private val mapper = ObjectMapper()
    private val catalog = HeldArtifact.catalogSnapshot("catalog.fixture.1")
    private val ruleset = HeldArtifact.ruleset("rules.fixture.1", "1.0.0")
    private val graph = HeldArtifact.dependencyGraph("dependencies.core.1", BigInteger.ONE)
    private val pricebook = HeldArtifact.pricebook("prices.fixture.1")
    private val pins = setOf(catalog, ruleset, graph, pricebook)
    private fun codeOf(block: () -> Unit): String? = try { block(); null } catch (e: IllegalArgumentException) { e.message }
    private fun example(): ByteArray = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/build.json")).use { it.readBytes() }
    private fun tree(): ObjectNode = mapper.readTree(example()) as ObjectNode
    /** Same numeric node types as the reader the selections come from, so JSON trees compare equal. */
    private fun parsed(): ObjectNode = (BoundedJsonReader().read(example().inputStream()) as JsonInputResult.Parsed).value
    private fun encode(node: ObjectNode): ByteArray = mapper.writeValueAsBytes(node)
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun ready(result: BuildForkResult): BuildForkResult.Ready = result as? BuildForkResult.Ready ?: fail("expected Ready but got $result")
    private fun paths(result: BuildForkResult.Ready, kind: BuildForkNoteKind) = result.notes.filter { it.kind == kind }.map { it.path }
    private fun prepare(bytes: ByteArray, context: BuildForkContext = BuildForkContext(retainedArtifacts = pins)) = ready(BuildFork().prepare(bytes, context))

    private val declared = mapOf(
        BuildForkLock.CATALOG_SNAPSHOT_ID to "catalog.fixture.1", BuildForkLock.RULESET_ID to "rules.fixture.1",
        BuildForkLock.RULESET_VERSION to "1.0.0", BuildForkLock.DEPENDENCY_GRAPH_ID to "dependencies.core.1",
        BuildForkLock.DEPENDENCY_GRAPH_REVISION to "1", BuildForkLock.PRICEBOOK_ID to "prices.fixture.1",
    )

    @Test fun `forking the same bytes twice gives distinct identities and equal lineage`() {
        val source = example()
        val before = sha(source)
        val a = prepare(source)
        val b = prepare(source)
        assertNotEquals(a.newId, b.newId)
        assertTrue(a.newId.startsWith("draft-") && b.newId.startsWith("draft-"))
        for (fork in listOf(a, b)) {
            assertEquals("build.fixture.1", fork.lineage.sourceBuildId)
            assertEquals(BigInteger.ONE, fork.lineage.sourceRevision)
            assertEquals(before, fork.lineage.sourceContentSha256)
        }
        assertNotSame(a.content, b.content)
        assertEquals(a.content.workload, b.content.workload)
        assertEquals(a.content.components, b.content.components)
        assertEquals("us-east-fixture", a.content.workload.region)
        assertEquals("us-east-fixture", b.content.workload.region)
        assertEquals(before, sha(source))
    }

    @Test fun `identity comes from the injected source`() {
        val fork = BuildFork(newId = { "draft-fixed" })
        assertEquals("draft-fixed", ready(fork.prepare(example())).newId)
        assertEquals("draft-fixed", ready(fork.prepare(example())).newId)
    }

    @Test fun `lineage records the exact received bytes and the non secret share identity`() {
        val pretty = example()
        val compact = encode(tree())
        assertNotEquals(sha(pretty), sha(compact))
        assertEquals(sha(pretty), prepare(pretty).lineage.sourceContentSha256)
        assertEquals(sha(compact), prepare(compact).lineage.sourceContentSha256)
        assertNull(prepare(pretty).lineage.shareId)
        assertEquals("share-abc", prepare(pretty, BuildForkContext(retainedArtifacts = pins, shareId = "share-abc")).lineage.shareId)
        assertThrows(IllegalArgumentException::class.java) { BuildForkContext(shareId = " ") }
    }

    @Test fun `an unsupported invalid or oversized source is refused and mints no identity`() {
        val text = example().toString(Charsets.UTF_8)
        val unsupported = tree().apply { put("schema_version", "2.0.0") }
        val mismatch = tree().apply { remove("locks") }
        val cases = listOf(
            encode(unsupported) to BuildForkResult.UnsupportedVersion,
            encode(mismatch) to BuildForkResult.SchemaMismatch,
            "{\"schema_version\":\"1.0.0\",\"schema_version\":\"2.0.0\"}".toByteArray() to BuildForkResult.InvalidInput(JsonRejection.INVALID_JSON),
            (text + "{}").toByteArray() to BuildForkResult.InvalidInput(JsonRejection.TRAILING_CONTENT),
            "[]".toByteArray() to BuildForkResult.InvalidInput(JsonRejection.UNSUPPORTED_ROOT),
            text.replace("\"revision\": 1", "\"revision\": 1e10001").toByteArray() to BuildForkResult.InvalidInput(JsonRejection.LIMIT_EXCEEDED),
            ByteArray(1_048_577) { 32 } to BuildForkResult.InvalidInput(JsonRejection.LIMIT_EXCEEDED),
        )
        var minted = 0
        val fork = BuildFork(newId = { minted++; "draft-x" })
        cases.forEachIndexed { index, (bytes, expected) -> assertEquals(expected, fork.prepare(bytes), "case $index") }
        assertEquals(0, minted)
    }

    @Test fun `valid frozen content the draft limits cannot hold is refused with the draft reason code`() {
        val build = tree()
        val selections = build["selections"] as ArrayNode
        val copy = selections.first { it["id"].textValue() == "sel_model" }.deepCopy<ObjectNode>().put("id", "sel_model_dup")
        selections.add(copy)
        assertEquals(BuildForkResult.NotRepresentable("DUPLICATE_KIND_ROLE"), BuildFork().prepare(encode(build)))
    }

    @Test fun `every declared field is carried exactly and nothing is invented`() {
        val result = prepare(example())
        val original = parsed()
        val workload = result.content.workload
        assertEquals("FICTIONAL Full-Stack AI Build", result.suggestedTitle)
        assertEquals("us-east-fixture", workload.region)
        assertEquals("USD", workload.currency)
        assertEquals(ContractDecimal.parse("1000.00"), workload.monthlyBudgetAmount)
        assertEquals(BigInteger("200"), workload.requestsPerDay)
        assertEquals(BigInteger("700"), workload.avgInputTokens)
        assertEquals(BigInteger("400"), workload.avgOutputTokens)
        assertEquals(BigInteger("2"), workload.maxConcurrency)
        assertEquals(BigInteger("6000"), workload.maxLatencyMs)
        assertEquals(DraftDataClassification.INTERNAL, workload.dataClassification)
        assertEquals(original["selections"].toList(), result.content.components.selections.map { it.toJson() })
        assertEquals(original["links"].toList(), result.content.components.links.map { it.toJson() })
        assertNull(result.content.objective)
        assertNull(result.content.context)
        assertNull(result.content.primaryModel)
        assertEquals(emptyList<String>(), paths(result, BuildForkNoteKind.MISSING))
        assertEquals(listOf("owner_ref", "lifecycle", "created_at", "updated_at", "policy"),
            paths(result, BuildForkNoteKind.NOT_CARRIED))
    }

    @Test fun `an absent optional field stays unanswered and is explained`() {
        val build = tree()
        (build["objectives"] as ObjectNode).remove(listOf("monthly_budget_amount", "requests_per_day", "max_latency_ms"))
        build.remove("policy")
        val result = prepare(encode(build))
        assertNull(result.content.workload.monthlyBudgetAmount)
        assertNull(result.content.workload.requestsPerDay)
        assertNull(result.content.workload.maxLatencyMs)
        assertEquals(BigInteger("700"), result.content.workload.avgInputTokens)
        assertEquals(listOf("objectives.monthly_budget_amount", "objectives.requests_per_day", "objectives.max_latency_ms"),
            paths(result, BuildForkNoteKind.MISSING))
        assertEquals(listOf("owner_ref", "lifecycle", "created_at", "updated_at"),
            paths(result, BuildForkNoteKind.NOT_CARRIED))
    }

    @Test fun `a field the share policy withheld is ignored even when the bytes carry a value`() {
        val context = BuildForkContext(retainedArtifacts = pins, redactedPaths = setOf("objectives.monthly_budget_amount", "objectives.region"))
        val result = prepare(example(), context)
        assertNull(result.content.workload.monthlyBudgetAmount)
        assertNull(result.content.workload.region)
        assertEquals("USD", result.content.workload.currency)
        assertEquals(listOf("objectives.region", "objectives.monthly_budget_amount"), paths(result, BuildForkNoteKind.REDACTED))
        assertEquals(emptyList<String>(), paths(result, BuildForkNoteKind.MISSING))
    }

    @Test fun `a withheld selection is dropped together with its links and the rest stays valid`() {
        val original = tree()
        val context = BuildForkContext(retainedArtifacts = pins, redactedPaths = setOf("selections.sel_model_provider"))
        val result = prepare(example(), context)
        val touching = original["links"].filter { it["from_selection_id"].textValue() == "sel_model_provider" || it["to_selection_id"].textValue() == "sel_model_provider" }
        assertTrue(touching.isNotEmpty())
        assertEquals(original["selections"].size() - 1, result.content.components.selections.size)
        assertEquals(original["links"].size() - touching.size, result.content.components.links.size)
        assertTrue(result.content.components.selections.none { it.id == "sel_model_provider" })
        assertEquals(listOf("selections.sel_model_provider"), paths(result, BuildForkNoteKind.REDACTED))
        assertEquals(touching.map { "links." + it["id"].textValue() }, paths(result, BuildForkNoteKind.DROPPED_WITH_SELECTION))
        assertEquals(emptyList<String>(), paths(result, BuildForkNoteKind.BELOW_MINIMUM))
        assertThrows(IllegalArgumentException::class.java) { BuildForkContext(redactedPaths = setOf("owner_ref")) }
    }

    @Test fun `a lock whose artifact is not held is explained and its declared pin is kept`() {
        val partial = prepare(example(), BuildForkContext(retainedArtifacts = pins - catalog))
        assertEquals(listOf("locks.catalog_snapshot_id"), paths(partial, BuildForkNoteKind.UNAVAILABLE))
        assertEquals("catalog.fixture.1", partial.retainedLocks[BuildForkLock.CATALOG_SNAPSHOT_ID])
        assertEquals(emptyList<String>(), paths(prepare(example()), BuildForkNoteKind.UNAVAILABLE))
        val none = prepare(example(), BuildForkContext())
        assertEquals(listOf("locks.catalog_snapshot_id", "locks.ruleset_id", "locks.dependency_graph_id", "locks.pricebook_id"),
            paths(none, BuildForkNoteKind.UNAVAILABLE))
        assertEquals(declared, none.retainedLocks)
    }

    @Test fun `artifacts held for someone else change nothing about the fork`() {
        val own = prepare(example(), BuildForkContext(retainedArtifacts = pins))
        val crowded = prepare(example(), BuildForkContext(retainedArtifacts = pins + setOf(HeldArtifact.catalogSnapshot("catalog.other-user.9"), HeldArtifact.ruleset("rules.other-user.9", "1.0.0"))))
        assertEquals(own.notes, crowded.notes)
        assertEquals(own.retainedLocks, crowded.retainedLocks)
        assertEquals(own.content.workload, crowded.content.workload)
        assertEquals(own.content.components, crowded.content.components)
        val foreign = prepare(example(), BuildForkContext(retainedArtifacts = setOf(HeldArtifact.catalogSnapshot("catalog.other-user.9"))))
        assertEquals("catalog.fixture.1", foreign.retainedLocks[BuildForkLock.CATALOG_SNAPSHOT_ID])
        assertEquals(4, paths(foreign, BuildForkNoteKind.UNAVAILABLE).size)
    }

    @Test fun `permitted lock metadata is reproduced exactly and the policy limits it`() {
        assertEquals(declared, prepare(example()).retainedLocks)
        val subset = prepare(example(), BuildForkContext(retainedArtifacts = pins,
            permittedLocks = setOf(BuildForkLock.CATALOG_SNAPSHOT_ID, BuildForkLock.RULESET_VERSION)))
        assertEquals(mapOf(BuildForkLock.CATALOG_SNAPSHOT_ID to "catalog.fixture.1", BuildForkLock.RULESET_VERSION to "1.0.0"), subset.retainedLocks)
        assertEquals(listOf("locks.ruleset_id", "locks.dependency_graph_id", "locks.dependency_graph_revision", "locks.pricebook_id"),
            paths(subset, BuildForkNoteKind.NOT_CARRIED).filter { it.startsWith("locks.") })
        assertEquals(emptyMap<BuildForkLock, String>(), prepare(example(), BuildForkContext(retainedArtifacts = pins, permittedLocks = emptySet())).retainedLocks)
        val build = tree()
        (build["locks"] as ObjectNode).remove("pricebook_id")
        val unpriced = prepare(encode(build))
        assertEquals(declared - BuildForkLock.PRICEBOOK_ID, unpriced.retainedLocks)
        assertFalse(unpriced.retainedLocks.containsKey(BuildForkLock.PRICEBOOK_ID))
        assertEquals(listOf("locks.pricebook_id"), paths(unpriced, BuildForkNoteKind.MISSING))
        assertEquals(emptyList<String>(), paths(unpriced, BuildForkNoteKind.UNAVAILABLE))
    }

    @Test fun `a declared field the draft has no room for is explained and never quoted`() {
        val result = prepare(example())
        assertEquals(listOf("owner_ref", "lifecycle", "created_at", "updated_at", "policy"),
            paths(result, BuildForkNoteKind.NOT_CARRIED))
        // A note carries the path only: the owner reference, the lifecycle word and both timestamps stay in the
        // source document and never travel into the note list.
        val listed = result.notes.joinToString(" ") { it.path + it.kind.name }
        assertFalse(listed.contains("team.fixture"), "the note list quoted the owner reference")
        assertFalse(listed.contains("2026-10-16"), "the note list quoted a timestamp")
    }
    @Test fun `a lock outside the permitted set carries exactly one note and it is not carried`() {
        val result = prepare(example(), BuildForkContext(permittedLocks = setOf(BuildForkLock.CATALOG_SNAPSHOT_ID, BuildForkLock.RULESET_VERSION)))
        val byPath = result.notes.filter { it.path.startsWith("locks.") }.groupBy({ it.path }, { it.kind })
        assertEquals(mapOf(
            "locks.catalog_snapshot_id" to listOf(BuildForkNoteKind.UNAVAILABLE),
            "locks.ruleset_id" to listOf(BuildForkNoteKind.NOT_CARRIED),
            "locks.dependency_graph_id" to listOf(BuildForkNoteKind.NOT_CARRIED),
            "locks.dependency_graph_revision" to listOf(BuildForkNoteKind.NOT_CARRIED),
            "locks.pricebook_id" to listOf(BuildForkNoteKind.NOT_CARRIED),
        ), byPath)
        assertEquals(setOf(BuildForkLock.CATALOG_SNAPSHOT_ID, BuildForkLock.RULESET_VERSION), result.retainedLocks.keys)
    }

    @Test fun `a ruleset held at another version is not held`() {
        val drifted = (pins - ruleset) + HeldArtifact.ruleset("rules.fixture.1", "0.9.0")
        val result = prepare(example(), BuildForkContext(retainedArtifacts = drifted))
        assertEquals(listOf("locks.ruleset_id"), paths(result, BuildForkNoteKind.UNAVAILABLE))
        assertEquals("rules.fixture.1", result.retainedLocks[BuildForkLock.RULESET_ID])
        assertEquals("1.0.0", result.retainedLocks[BuildForkLock.RULESET_VERSION])
    }

    @Test fun `a dependency graph held at another revision is not held`() {
        val drifted = (pins - graph) + HeldArtifact.dependencyGraph("dependencies.core.1", BigInteger.TWO)
        val result = prepare(example(), BuildForkContext(retainedArtifacts = drifted))
        assertEquals(listOf("locks.dependency_graph_id"), paths(result, BuildForkNoteKind.UNAVAILABLE))
        assertEquals("1", result.retainedLocks[BuildForkLock.DEPENDENCY_GRAPH_REVISION])
    }

    @Test fun `an id held under the wrong kind is not held`() {
        val asPricebook = (pins - catalog) + HeldArtifact.pricebook("catalog.fixture.1")
        assertEquals(listOf("locks.catalog_snapshot_id"), paths(prepare(example(), BuildForkContext(retainedArtifacts = asPricebook)), BuildForkNoteKind.UNAVAILABLE))
        val asCatalog = (pins - pricebook) + HeldArtifact.catalogSnapshot("prices.fixture.1")
        assertEquals(listOf("locks.pricebook_id"), paths(prepare(example(), BuildForkContext(retainedArtifacts = asCatalog)), BuildForkNoteKind.UNAVAILABLE))
    }

    @Test fun `each of the four pinned artifacts is matched exactly and on its own`() {
        val lockOf = mapOf(catalog to "locks.catalog_snapshot_id", ruleset to "locks.ruleset_id",
            graph to "locks.dependency_graph_id", pricebook to "locks.pricebook_id")
        assertEquals(emptyList<String>(), paths(prepare(example()), BuildForkNoteKind.UNAVAILABLE))
        lockOf.forEach { (artifact, path) ->
            val result = prepare(example(), BuildForkContext(retainedArtifacts = pins - artifact))
            assertEquals(listOf(path), paths(result, BuildForkNoteKind.UNAVAILABLE), "without $path")
        }
    }

    @Test fun `a held artifact states its kind id and version consistently`() {
        assertEquals("INVALID_HELD_ARTIFACT_ID", codeOf { HeldArtifact.catalogSnapshot(" ") })
        assertEquals("HELD_ARTIFACT_VERSION_REQUIRED", codeOf { HeldArtifact(BuildForkArtifact.RULESET, "rules.fixture.1") })
        assertEquals("HELD_ARTIFACT_VERSION_REQUIRED", codeOf { HeldArtifact(BuildForkArtifact.DEPENDENCY_GRAPH, "dependencies.core.1") })
        assertEquals("HELD_ARTIFACT_VERSION_REQUIRED", codeOf { HeldArtifact.ruleset("rules.fixture.1", " ") })
        assertEquals("HELD_ARTIFACT_VERSION_NOT_APPLICABLE", codeOf { HeldArtifact(BuildForkArtifact.CATALOG_SNAPSHOT, "catalog.fixture.1", "1") })
        assertEquals("HELD_ARTIFACT_VERSION_NOT_APPLICABLE", codeOf { HeldArtifact(BuildForkArtifact.PRICEBOOK, "prices.fixture.1", "1") })
        assertEquals(HeldArtifact(BuildForkArtifact.DEPENDENCY_GRAPH, "dependencies.core.1", "1"), graph)
    }

    @Test fun `withholding down to fewer than two selections is named`() {
        val ids = tree()["selections"].map { it["id"].textValue() }
        fun withhold(keep: Int) = prepare(example(), BuildForkContext(retainedArtifacts = pins,
            redactedPaths = ids.drop(keep).map { "selections.$it" }.toSet()))
        assertEquals(listOf("selections"), paths(withhold(1), BuildForkNoteKind.BELOW_MINIMUM))
        assertEquals(1, withhold(1).content.components.selections.size)
        assertEquals(emptyList<String>(), paths(withhold(2), BuildForkNoteKind.BELOW_MINIMUM))
        assertEquals(emptyList<String>(), paths(prepare(example()), BuildForkNoteKind.BELOW_MINIMUM))
    }

    @Test fun `a share identity that looks like a link or a token is refused`() {
        listOf("share-abc", "123e4567-e89b-12d3-a456-426614174000", "v1.2.3", "a".repeat(64)).forEach {
            assertNull(codeOf { BuildForkContext(shareId = it) }, it)
        }
        listOf("https://example.test/s/abc", "abc?t=1", "a b", "abc@example", "ab#cd", "a=b", "urn:share:1").forEach {
            assertEquals("SHARE_ID_LINK_SHAPE", codeOf { BuildForkContext(shareId = it) }, it)
        }
        listOf("a".repeat(65), "aaaaaaaaaa.bbbbbbbbbb.cccccccccc").forEach {
            assertEquals("SHARE_ID_TOKEN_SHAPE", codeOf { BuildForkContext(shareId = it) }, it)
        }
        assertEquals("INVALID_SHARE_ID", codeOf { BuildForkContext(shareId = " ") })
    }

    @Test fun `the source bytes are never changed and no reference to them is kept`() {
        val source = example()
        val snapshot = source.copyOf()
        val result = prepare(source)
        assertArrayEquals(snapshot, source)
        source[0] = 32
        assertEquals(sha(snapshot), result.lineage.sourceContentSha256)
        assertEquals("us-east-fixture", result.content.workload.region)
    }
}
