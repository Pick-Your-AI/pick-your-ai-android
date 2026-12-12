package ai.pickyour.core.crossclient

import ai.pickyour.core.drafts.DraftContent
import ai.pickyour.core.drafts.DraftLoad
import ai.pickyour.core.drafts.DraftProjectionArtifact
import ai.pickyour.core.drafts.DraftProjectionCreation
import ai.pickyour.core.drafts.DraftProjectionPreparation
import ai.pickyour.core.drafts.DraftProjectionProblem
import ai.pickyour.core.drafts.DraftSave
import ai.pickyour.core.drafts.DraftSnapshotIdentity
import ai.pickyour.core.drafts.DraftSnapshotInputs
import ai.pickyour.core.drafts.LocalDraftStore
import ai.pickyour.core.drafts.ProjectionArtifactKind
import ai.pickyour.core.drafts.ProjectionArtifactPin
import ai.pickyour.core.drafts.ProjectionFixtures
import ai.pickyour.core.drafts.SnapshotArchiveKey
import ai.pickyour.core.drafts.SnapshotBundleCodec
import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import ai.pickyour.core.importing.JsonRejection
import ai.pickyour.core.preview.PreviewDraftContext
import ai.pickyour.core.preview.PreviewDraftFields
import ai.pickyour.core.preview.PreviewDraftId
import ai.pickyour.core.preview.PreviewDraftLibrary
import ai.pickyour.core.preview.PreviewDraftLoad
import ai.pickyour.core.preview.PreviewDraftSave
import ai.pickyour.core.preview.PreviewLibraryCreate
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

// ScenarioFixtures and ScenarioVariant are declared in ScenarioPins.kt, in this package.
/**
 * Local halves of view, duplicate, export and import: none of them may change the source revision.
 * JVM only, frozen v1 examples and in-memory distinct-revision variants; no Android, web or server run
 * is claimed. PROVISIONAL (question Q2 on issue #70): the mapping of these operations to view, fork, export and import is
 * the current-operations reading and waits for an owner ruling.
 */
class SourceRevisionImmutabilityTest {
    @TempDir lateinit var root: Path

    /**
     * PROVISIONAL (question Q2 on issue #70): view is load, revision and the snapshot review.
     * Three saved revisions; reading them leaves every stored file and the current token as they were.
     */
    @Test fun viewingADraftNeverChangesAnyStoredByte() {
        val directory = Files.createDirectory(root.resolve("view"))
        val store = LocalDraftStore(directory)
        val content = ProjectionFixtures.content(allKinds = true)
        val first = (store.save(null, content, mapOf("note" to "one")) as DraftSave.Saved).draft
        val second = (store.save(first.version, content, mapOf("note" to "two")) as DraftSave.Saved).draft
        val third = (store.save(second.version, content, mapOf("note" to "three")) as DraftSave.Saved).draft
        assertEquals(listOf(0L, 1L, 2L), listOf(first, second, third).map { it.version.number },
            "expected three saved revisions numbered 0, 1 and 2")

        val before = ScenarioFixtures.directoryHashes(directory)
        assertTrue(before.size >= 4, "expected the store directory to hold files to compare, found ${before.size}")
        val token = (store.load() as DraftLoad.Available).draft.version
        assertEquals(2L, token.number, "expected the current token to be revision 2")
        assertEquals(third.version.hash, token.hash, "expected the current token to be the third save")

        val current = store.load() as DraftLoad.Available
        assertEquals(2L, current.draft.version.number, "expected load to return revision 2")
        val old = store.revision(first.version.hash) as DraftLoad.Available
        assertEquals(0L, old.draft.version.number, "expected revision(hash of the first) to return revision 0")
        val withheld = store.prepareSnapshotCandidate(token, DraftSnapshotInputs(2))
        assertEquals(listOf(DraftProjectionProblem.UNSUPPORTED_PROFILE),
            (withheld as DraftProjectionPreparation.Withheld).findings.map { it.problem },
            "expected the withheld review to name only the unsupported profile")
        val ready = store.prepareSnapshotCandidate(token, ProjectionFixtures.inputs())
        assertTrue(ready is DraftProjectionPreparation.Review, "expected a ready review for the complete inputs")

        assertEquals(before, ScenarioFixtures.directoryHashes(directory),
            "expected the hash of every file under the store directory to be identical after viewing")
        val after = (store.load() as DraftLoad.Available).draft.version
        assertEquals(token.hash, after.hash, "expected the current token hash to be unchanged")
        assertEquals(token.number, after.number, "expected the current token number to be unchanged")
    }

    /**
     * PROVISIONAL (question Q2 on issue #70): fork is the preview library's duplicate.
     * The copy gets a new directory id and records where it came from; the source directory never changes.
     */
    @Test fun duplicateCreatesNewIdentityAndLeavesSourceDirectoryByteIdentical() {
        val library = PreviewDraftLibrary(root)
        val sourceDirectory = Files.createDirectory(root.resolve("guest-draft"))
        val seeded = LocalDraftStore(sourceDirectory).save(null, ProjectionFixtures.content(),
            mapOf("preview.format" to "1", "preview.title" to "old", "private.other" to "retained"))
        assertTrue(seeded is DraftSave.Saved, "expected the source draft to be saved")
        val adapter = library.open(PreviewDraftId("guest-draft"))
        val loaded = (adapter.load() as PreviewDraftLoad.Available).record
        val pinned = (adapter.save(loaded, PreviewDraftFields("saved", "id", "version", "a".repeat(64)))
            as PreviewDraftSave.Saved).record

        val before = ScenarioFixtures.directoryHashes(sourceDirectory)
        assertTrue(before.size >= 3, "expected the source directory to hold files to compare, found ${before.size}")
        val sourceState = (LocalDraftStore(sourceDirectory).load() as DraftLoad.Available).draft
        assertEquals(1L, sourceState.version.number, "expected the source to be at revision 1")
        assertEquals(pinned.draft.version.hash, sourceState.version.hash, "expected the record to match the stored head")

        val copy = library.duplicate(pinned) as PreviewLibraryCreate.Saved
        assertNotEquals(PreviewDraftId("guest-draft"), copy.id, "expected the copy to get a new directory id")
        assertTrue(Files.isDirectory(root.resolve(copy.id.value)), "expected the copy to have its own directory")
        assertEquals(0L, copy.record.revision, "expected the copy to start at its own revision 0")
        assertEquals(before, ScenarioFixtures.directoryHashes(sourceDirectory),
            "expected the source directory to be byte identical after the duplicate")

        val copyMetadata = copy.record.draft.metadata
        assertEquals(sourceDirectory.fileName.toString(), copyMetadata["preview.duplicateSourceId"],
            "expected the copy to record the source id")
        assertEquals(sourceState.version.number.toString(), copyMetadata["preview.duplicateSourceRevision"],
            "expected the copy to record the source revision")
        assertEquals(sourceState.version.hash.hex, copyMetadata["preview.duplicateSourceHash"],
            "expected the copy to record the source hash")

        val copyContent = copy.record.draft.content
        val same = SemanticComparison.compare(ScenarioKind.BUILD, view(sourceState.content), view(copyContent))
        assertEquals(emptyList<SemanticDifference>(), same.differences,
            "expected the copy content to equal the source content under the shared comparison")

        val copyDirectory = root.resolve(copy.id.value)
        val copyBefore = ScenarioFixtures.directoryHashes(copyDirectory)
        val edited = library.open(copy.id).save(copy.record, PreviewDraftFields("edited copy"),
            PreviewDraftContext("changed objective", "changed context")) as PreviewDraftSave.Saved
        assertEquals(1L, edited.record.revision, "expected the edit to be the copy's revision 1")
        assertNotEquals(copyBefore, ScenarioFixtures.directoryHashes(copyDirectory),
            "expected the edit to write into the copy directory")
        assertEquals(before, ScenarioFixtures.directoryHashes(sourceDirectory),
            "expected the source directory to be byte identical after the copy was edited and saved")
        val changed = SemanticComparison.compare(ScenarioKind.BUILD, view(sourceState.content), view(edited.record.draft.content))
        assertEquals(listOf("/context", "/objective"), changed.differences.map { it.path }.sorted(),
            "expected the shared comparison to report the two edited members and nothing else")
        assertEquals(sourceState.version.hash, (LocalDraftStore(sourceDirectory).load() as DraftLoad.Available).draft.version.hash,
            "expected the source head to be unchanged")
    }

    /**
     * PROVISIONAL (question Q2 on issue #70): export is the snapshot bundle encode, and its decode reads it back.
     * Build revision 19, catalog 3, graph 7, pricebook 5 come from the in-memory distinct variant.
     */
    @Test fun exportedBundleDecodesToTheSameBuildAndPins() {
        val variant = ScenarioFixtures.distinct()
        val scenario = variant.pins
        assertEquals(BigInteger.valueOf(19), scenario.buildRevision, "expected the distinct variant to carry build revision 19")
        val directory = Files.createDirectory(root.resolve("export"))
        val store = LocalDraftStore(directory)
        val source = (store.save(null, ProjectionFixtures.content(), mapOf("opaque" to "retain only")) as DraftSave.Saved).draft
        val identity = DraftSnapshotIdentity(scenario.buildId, scenario.buildRevision, "Export name", "export.owner",
            Instant.parse("2026-10-17T10:00:00Z"), Instant.parse("2026-10-18T10:00:00Z"))
        val inputs = DraftSnapshotInputs(1, identity, artifact(variant, ScenarioKind.CATALOG), artifact(variant, ScenarioKind.RULESET),
            artifact(variant, ScenarioKind.GRAPH), artifact(variant, ScenarioKind.PRICEBOOK))
        val review = store.prepareSnapshotCandidate(source.version, inputs) as DraftProjectionPreparation.Review
        val candidate = (store.createSnapshotCandidate(review, review.acknowledgeRetainedOnly(review.retainedOnlyPaths.toSet()))
            as DraftProjectionCreation.Created).candidate

        val bundle = SnapshotBundleCodec.encode(candidate)
        val decoded = SnapshotBundleCodec.decode(bundle)
        assertEquals(SnapshotArchiveKey(scenario.buildId, BigInteger.valueOf(19)), decoded.entry.key,
            "expected the entry key to be the build id and revision 19")
        assertEquals(emptyList<String>(), pinsOf(candidate.pins, SnapshotArchiveKey(candidate.identity.id, candidate.identity.revision)).diff(scenario),
            "expected the candidate pins to equal the scenario pins")
        assertEquals(emptyList<String>(), pinsOf(decoded.pins, decoded.entry.key).diff(scenario),
            "expected the decoded pins to equal the scenario pins")

        val candidateBuild = ScenarioFixtures.read(candidate.bytes())
        val decodedBuild = ScenarioFixtures.read(decoded.bytes())
        assertEquals(emptyList<SemanticDifference>(), SemanticComparison.compare(ScenarioKind.BUILD, candidateBuild, decodedBuild).differences,
            "expected the decoded build bytes to have zero differences against the candidate build bytes")
        assertEquals(scenario.buildRevision, decodedBuild["revision"].bigIntegerValue(), "expected build revision 19 in the decoded build")
        assertEquals(scenario.rulesetVersion, decodedBuild["locks"]["ruleset_version"].textValue(), "expected the decoded ruleset lock")
        assertEquals(scenario.graphRevision, decodedBuild["locks"]["dependency_graph_revision"].bigIntegerValue(),
            "expected the decoded graph revision lock to be 7")
        val tampered = decodedBuild.deepCopy().put("name", "tampered name")
        assertEquals(listOf("/name"), SemanticComparison.compare(ScenarioKind.BUILD, candidateBuild, tampered).differences.map { it.path },
            "expected the comparison to report a changed build name")

        val expectedBuild = candidate.bytes().copyOf()
        val expectedSource = candidate.sourceBytes().copyOf()
        val expectedArtifacts = ProjectionArtifactKind.entries.associateWith { candidate.artifactBytes(it)!!.copyOf() }
        val expectedDecodedBuild = decoded.bytes().copyOf()
        candidate.bytes().fill(0)
        candidate.sourceBytes().fill(0)
        ProjectionArtifactKind.entries.forEach { candidate.artifactBytes(it)!!.fill(0) }
        decoded.bytes().fill(0)
        decoded.sourceBytes().fill(0)
        ProjectionArtifactKind.entries.forEach { decoded.artifactBytes(it)!!.fill(0) }
        assertArrayEquals(expectedBuild, candidate.bytes(), "expected overwriting the returned candidate build to change nothing")
        assertArrayEquals(expectedSource, candidate.sourceBytes(), "expected overwriting the returned candidate source to change nothing")
        for ((kind, expected) in expectedArtifacts) {
            assertArrayEquals(expected, candidate.artifactBytes(kind), "expected overwriting the candidate $kind bytes to change nothing")
            assertArrayEquals(expected, decoded.artifactBytes(kind), "expected overwriting the decoded $kind bytes to change nothing")
        }
        assertArrayEquals(expectedDecodedBuild, decoded.bytes(), "expected overwriting the returned decoded build to change nothing")
        assertArrayEquals(expectedSource, decoded.sourceBytes(), "expected overwriting the returned decoded source to change nothing")
        assertArrayEquals(bundle, SnapshotBundleCodec.encode(candidate), "expected a second export to give the same bundle bytes")
    }

    /**
     * PROVISIONAL (question Q2 on issue #70): import is the bounded JSON reader.
     * The input array is never altered, a second read gives the same document, a repeated key is refused.
     */
    @Test fun importingBytesNeverAltersTheInputAndRejectsDuplicateKeys() {
        val bytes = javaClass.getResourceAsStream("/contracts/v1/examples/build.json")!!.use { it.readBytes() }
        val copy = bytes.copyOf()
        val first = BoundedJsonReader().read(bytes.inputStream()) as JsonInputResult.Parsed
        assertArrayEquals(copy, bytes, "expected the input array to equal the copy taken before the first read")
        val second = BoundedJsonReader().read(bytes.inputStream()) as JsonInputResult.Parsed
        assertArrayEquals(copy, bytes, "expected the input array to equal the copy taken before the second read")
        assertEquals(13, first.value.size(), "expected the build example to have 13 top-level members")
        assertEquals(emptyList<SemanticDifference>(), SemanticComparison.compare(ScenarioKind.BUILD, first.value, second.value).differences,
            "expected two reads of the same bytes to give zero differences")

        val text = String(bytes, Charsets.UTF_8)
        val body = text.substring(text.indexOf('{') + 1)
        val fresh = ("{\"zz_extra\":\"x\"," + body).toByteArray(Charsets.UTF_8)
        assertTrue(BoundedJsonReader().read(fresh.inputStream()) is JsonInputResult.Parsed,
            "expected the build with one extra new member to be read, so the rejection below is about the repeat")
        val repeated = ("{\"id\":\"repeated\"," + body).toByteArray(Charsets.UTF_8)
        val repeatedCopy = repeated.copyOf()
        assertEquals(JsonInputResult.Rejected(JsonRejection.INVALID_JSON), BoundedJsonReader().read(repeated.inputStream()),
            "expected a build with a repeated id member to be rejected as invalid json")
        assertArrayEquals(repeatedCopy, repeated, "expected the rejected input array to be unchanged")
        val nested = "{\"a\":{\"b\":1,\"b\":2}}".toByteArray(Charsets.UTF_8)
        assertEquals(JsonInputResult.Rejected(JsonRejection.INVALID_JSON), BoundedJsonReader().read(nested.inputStream()),
            "expected a repeated member inside a nested object to be rejected as invalid json")
    }

    private fun artifact(variant: ScenarioVariant, kind: ScenarioKind): DraftProjectionArtifact =
        ProjectionFixtures.artifact(kind.resourceName, variant.document(kind))

    private fun pinsOf(pins: List<ProjectionArtifactPin>, key: SnapshotArchiveKey): ScenarioPins {
        fun pin(kind: ProjectionArtifactKind) = pins.single { it.kind == kind }
        return ScenarioPins(
            catalogId = pin(ProjectionArtifactKind.CATALOG).id, catalogRevision = BigInteger(pin(ProjectionArtifactKind.CATALOG).version),
            rulesetId = pin(ProjectionArtifactKind.RULESET).id, rulesetVersion = pin(ProjectionArtifactKind.RULESET).version,
            graphId = pin(ProjectionArtifactKind.GRAPH).id, graphRevision = BigInteger(pin(ProjectionArtifactKind.GRAPH).version),
            pricebookId = pin(ProjectionArtifactKind.PRICEBOOK).id, pricebookRevision = BigInteger(pin(ProjectionArtifactKind.PRICEBOOK).version),
            buildId = key.id, buildRevision = key.revision,
        )
    }

    /** A JSON view of the editable content, so the shared comparison can name what differs. Unset members read "unset". */
    private fun view(content: DraftContent): ObjectNode {
        val node = ScenarioFixtures.mapper.createObjectNode()
        val workload = content.workload
        node.put("objective", content.objective ?: "unset")
        node.put("context", content.context ?: "unset")
        node.put("primary_model", content.primaryModel ?: "unset")
        node.put("region", workload.region ?: "unset")
        node.put("currency", workload.currency ?: "unset")
        node.put("monthly_budget_amount", workload.monthlyBudgetAmount?.encoded ?: "unset")
        node.put("requests_per_day", workload.requestsPerDay?.toString() ?: "unset")
        val selections = node.putArray("selections")
        content.components.selections.forEach { selections.add(it.toJson()) }
        val links = node.putArray("links")
        content.components.links.forEach { links.add(it.toJson()) }
        return node
    }
}
