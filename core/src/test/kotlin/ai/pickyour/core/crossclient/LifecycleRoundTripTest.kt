package ai.pickyour.core.crossclient

import ai.pickyour.core.drafts.DraftContent
import ai.pickyour.core.drafts.DraftProjectionArtifact
import ai.pickyour.core.drafts.DraftProjectionCreation
import ai.pickyour.core.drafts.DraftProjectionPreparation
import ai.pickyour.core.drafts.DraftSave
import ai.pickyour.core.drafts.DraftSelections
import ai.pickyour.core.drafts.DraftSnapshotArchival
import ai.pickyour.core.drafts.DraftSnapshotIdentity
import ai.pickyour.core.drafts.DraftSnapshotInputs
import ai.pickyour.core.drafts.LocalDraftStore
import ai.pickyour.core.drafts.LocalSnapshotArchive
import ai.pickyour.core.drafts.ProjectionArtifactKind
import ai.pickyour.core.drafts.ProjectionFixtures
import ai.pickyour.core.drafts.RetainedDraftSnapshot
import ai.pickyour.core.drafts.SnapshotArchiveLoad
import ai.pickyour.core.drafts.SnapshotArchiveRead
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.DecimalNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path

/**
 * One draft carried through review, create, archive and read, using the frozen examples with distinct
 * in-memory revisions (catalog 3, graph 7, pricebook 5, build 19) so that a pin read from the wrong
 * document is visible. Local JVM behaviour only; no device, service or second client is involved.
 */
class LifecycleRoundTripTest {
    @TempDir lateinit var root: Path
    private fun directory(name: String) = root.resolve(name).also { Files.createDirectories(it) }

    private class Run(val variant: ScenarioVariant, val candidate: ByteArray, val archive: LocalSnapshotArchive,
        val entryKey: ai.pickyour.core.drafts.SnapshotArchiveKey, val draftContent: ai.pickyour.core.drafts.DraftContent)

    // The fixture documents are serialised with the test's own mapper; the candidate and retained builds are read with the product's reader.
    private fun artifact(node: ObjectNode, counter: String): DraftProjectionArtifact {
        val bytes = ScenarioFixtures.mapper.writeValueAsBytes(node)
        val version = if (counter == "version") node[counter].textValue() else node[counter].bigIntegerValue().toString()
        return DraftProjectionArtifact(node["id"].textValue(), version, ProjectionFixtures.hash(bytes), bytes)
    }

    /** The scenario pins as the retained snapshot reports them; built only from the snapshot, never from the variant. */
    private fun pinsOf(snapshot: RetainedDraftSnapshot): ScenarioPins {
        fun pin(kind: ProjectionArtifactKind) = snapshot.pins.single { it.kind == kind }
        return ScenarioPins(
            catalogId = pin(ProjectionArtifactKind.CATALOG).id,
            catalogRevision = BigInteger(pin(ProjectionArtifactKind.CATALOG).version),
            rulesetId = pin(ProjectionArtifactKind.RULESET).id,
            rulesetVersion = pin(ProjectionArtifactKind.RULESET).version,
            graphId = pin(ProjectionArtifactKind.GRAPH).id,
            graphRevision = BigInteger(pin(ProjectionArtifactKind.GRAPH).version),
            pricebookId = pin(ProjectionArtifactKind.PRICEBOOK).id,
            pricebookRevision = BigInteger(pin(ProjectionArtifactKind.PRICEBOOK).version),
            buildId = snapshot.identity.id,
            buildRevision = snapshot.identity.revision,
        )
    }

    private fun run(content: DraftContent = ProjectionFixtures.content(allKinds = true)): Run {
        val variant = ScenarioFixtures.distinct()
        val pins = variant.pins
        val store = LocalDraftStore(directory("source"))
        val saved = (store.save(null, content, mapOf("opaque" to "retain only")) as DraftSave.Saved).draft
        val base = ProjectionFixtures.identity(pins.buildId)
        val identity = DraftSnapshotIdentity(pins.buildId, pins.buildRevision, base.name, base.ownerRef, base.createdAt, base.updatedAt)
        val inputs = DraftSnapshotInputs(1, identity, artifact(variant.catalog, "revision"), artifact(variant.ruleset, "version"),
            artifact(variant.graph, "revision"), artifact(variant.pricebook, "revision"))
        val review = store.prepareSnapshotCandidate(saved.version, inputs) as DraftProjectionPreparation.Review
        val acknowledgment = review.acknowledgeRetainedOnly(review.retainedOnlyPaths.toSet())
        val candidate = (store.createSnapshotCandidate(review, acknowledgment) as DraftProjectionCreation.Created).candidate
        val archive = LocalSnapshotArchive(directory("archive"))
        val empty = (archive.load() as SnapshotArchiveLoad.Available).state
        val archived = store.archiveSnapshotCandidate(review, acknowledgment, archive, empty.version) as DraftSnapshotArchival.Archived
        assertFalse(archived.alreadyPresent, "the first archive of the scenario is new")
        return Run(variant, candidate.bytes(), archive, archived.entry.key, content)
    }

    private fun read(run: Run): RetainedDraftSnapshot =
        (LocalSnapshotArchive(directory("archive")).read(run.entryKey) as SnapshotArchiveRead.Available).snapshot

    private fun parse(bytes: ByteArray): ObjectNode = ScenarioFixtures.read(bytes)

    private fun settingOf(build: ObjectNode, kind: String, field: String): BigDecimal =
        build["selections"].first { it["kind"].textValue() == kind }["settings"][field].decimalValue()

    /**
     * The retained build equals the candidate build under the shared comparison, the retained pins equal
     * the scenario pins, and the workload members survive. A control proves the comparison can see a change.
     */
    @Test fun lifecycleRoundTripPreservesIdentityVersionsWorkloadAndPricebook() {
        val run = run()
        val retained = read(run)

        val candidateBuild = parse(run.candidate)
        val retainedBuild = parse(retained.bytes())
        val same = SemanticComparison.compare(ScenarioKind.BUILD, candidateBuild, retainedBuild)
        assertEquals(0, same.identity.size, "no identity difference between candidate build and retained build")
        assertEquals(0, same.content.size, "no content difference between candidate build and retained build")
        assertEquals(0, same.spelling.size, "no spelling difference between candidate build and retained build")
        assertTrue(same.isIdentical, "the retained build is identical to the candidate build")
        val changed = retainedBuild.deepCopy().put("revision", 20)
        val control = SemanticComparison.compare(ScenarioKind.BUILD, candidateBuild, changed)
        assertTrue(control.identity.isNotEmpty(), "control: a changed build revision must be an identity difference")

        val pins = pinsOf(retained)
        assertEquals(emptyList<String>(), run.variant.pins.diff(pins), "retained pins must equal the scenario pins, property by property")
        assertEquals("catalog.fixture.1", pins.catalogId, "catalog id")
        assertEquals(BigInteger.valueOf(3), pins.catalogRevision, "catalog revision")
        assertEquals("rules.fixture.1", pins.rulesetId, "ruleset id")
        assertEquals("1.0.0", pins.rulesetVersion, "ruleset version")
        assertEquals("dependencies.core.1", pins.graphId, "graph id")
        assertEquals(BigInteger.valueOf(7), pins.graphRevision, "graph revision")
        assertEquals("prices.fixture.1", pins.pricebookId, "pricebook id")
        assertEquals(BigInteger.valueOf(5), pins.pricebookRevision, "pricebook revision")
        assertEquals("build.fixture.1", pins.buildId, "build id")
        assertEquals(BigInteger.valueOf(19), pins.buildRevision, "build revision")

        for (pair in listOf(ProjectionArtifactKind.CATALOG to run.variant.catalog, ProjectionArtifactKind.RULESET to run.variant.ruleset,
            ProjectionArtifactKind.GRAPH to run.variant.graph, ProjectionArtifactKind.PRICEBOOK to run.variant.pricebook)) {
            assertArrayEquals(ScenarioFixtures.mapper.writeValueAsBytes(pair.second), retained.artifactBytes(pair.first),
                "the retained " + pair.first.name + " bytes are the pinned document bytes")
            assertEquals(ProjectionFixtures.hash(retained.artifactBytes(pair.first)!!), retained.pins.single { it.kind == pair.first }.hash,
                "the " + pair.first.name + " pin hash is the hash of its retained bytes")
        }

        val locks = retainedBuild["locks"]
        assertEquals("catalog.fixture.1", locks["catalog_snapshot_id"].textValue(), "build lock catalog id")
        assertEquals("rules.fixture.1", locks["ruleset_id"].textValue(), "build lock ruleset id")
        assertEquals("1.0.0", locks["ruleset_version"].textValue(), "build lock ruleset version")
        assertEquals("dependencies.core.1", locks["dependency_graph_id"].textValue(), "build lock graph id")
        assertEquals(BigInteger.valueOf(7), locks["dependency_graph_revision"].bigIntegerValue(), "build lock graph revision")
        assertEquals("prices.fixture.1", locks["pricebook_id"].textValue(), "build lock pricebook id")
        assertEquals(BigInteger.valueOf(19), retainedBuild["revision"].bigIntegerValue(), "retained build revision")

        val workload = run.draftContent.workload
        val objectives = retainedBuild["objectives"]
        assertEquals("us-east-fixture", objectives["region"].textValue(), "region from the frozen example")
        assertEquals(workload.region, objectives["region"].textValue(), "region equals the draft's")
        assertEquals("USD", objectives["currency"].textValue(), "currency from the frozen example")
        assertEquals(workload.currency, objectives["currency"].textValue(), "currency equals the draft's")
        assertEquals("1000.00", objectives["monthly_budget_amount"].textValue(), "budget amount is a JSON string and is kept byte for byte")
        assertEquals(workload.monthlyBudgetAmount!!.encoded, objectives["monthly_budget_amount"].textValue(), "budget equals the draft's")
        assertEquals(BigInteger.valueOf(200), objectives["requests_per_day"].bigIntegerValue(), "requests per day from the frozen example")
        assertEquals(workload.requestsPerDay, objectives["requests_per_day"].bigIntegerValue(), "requests per day equals the draft's")
    }

    /**
     * The product's own write, archive and read keep the scale of two decimal settings that the frozen schema allows (a model temperature and a monitoring sample rate):
     * a model temperature and a monitoring sample rate are plain JSON numbers there, so 0.40 and 0.10 come back with
     * their trailing zero. This is a local JVM check of that path only; it says nothing about another reader or a service.
     */
    @Test fun trailingZeroDecimalNumbersSurviveTheArchiveRoundTrip() {
        val base = ProjectionFixtures.content(allKinds = true)
        val selections = base.components.selections.map { selection ->
            when (selection.kind) {
                "model" -> selection.configured(selection.settings.also { it.set<JsonNode>("temperature", DecimalNode.valueOf(BigDecimal("0.40"))) })
                "monitoring_stack" -> selection.configured(selection.settings.also { it.set<JsonNode>("sample_rate", DecimalNode.valueOf(BigDecimal("0.10"))) })
                else -> selection
            }
        }
        val content = ProjectionFixtures.content(allKinds = true, components = DraftSelections(selections, base.components.links))
        val run = run(content)
        val retained = read(run)
        val candidateBuild = parse(run.candidate)
        val retainedBuild = parse(retained.bytes())
        assertEquals(BigDecimal("0.40"), settingOf(candidateBuild, "model", "temperature"), "the candidate keeps the scale of temperature")
        assertEquals(BigDecimal("0.40"), settingOf(retainedBuild, "model", "temperature"), "the retained build keeps the scale of temperature")
        assertEquals(BigDecimal("0.10"), settingOf(candidateBuild, "monitoring_stack", "sample_rate"), "the candidate keeps the scale of sample_rate")
        assertEquals(BigDecimal("0.10"), settingOf(retainedBuild, "monitoring_stack", "sample_rate"), "the retained build keeps the scale of sample_rate")
        val same = SemanticComparison.compare(ScenarioKind.BUILD, candidateBuild, retainedBuild)
        assertEquals(0, same.identity.size, "no identity difference between candidate build and retained build")
        assertEquals(0, same.content.size, "no content difference between candidate build and retained build")
        assertEquals(0, same.spelling.size, "no spelling difference between candidate build and retained build")
        assertTrue(same.isIdentical, "the retained build is identical to the candidate build")
        val changed = retainedBuild.deepCopy()
        val model = changed["selections"].first { it["kind"].textValue() == "model" }["settings"] as ObjectNode
        model.set<JsonNode>("temperature", DecimalNode.valueOf(BigDecimal("0.4")))
        val control = SemanticComparison.compare(ScenarioKind.BUILD, candidateBuild, changed)
        assertEquals(1, control.spelling.size, "control: a scale-only change of temperature is one spelling difference")
        assertEquals(0, control.content.size, "control: a scale-only change of temperature is no content difference")
        assertEquals(0, control.identity.size, "control: a scale-only change of temperature is no identity difference")
        assertTrue(control.spelling.single().path.endsWith("/settings/temperature"), "control: the spelling difference sits at temperature")
    }

    /**
     * After archiving, a newer catalog revision exists in memory only. The retained catalog keeps its
     * original revision and bytes; the comparison and the pins both show the two states apart. The
     * archive's pins and bytes are then read again and come back unchanged; this does not claim the
     * archive reacted to the newer revision (it is never told about it). It does not say which state
     * is correct, only that they are distinguishable.
     */
    @Test fun archivedPinsStayWhileTheCurrentCatalogRevisionDiffers() {
        val run = run()
        val retained = read(run)
        val retainedCatalog = parse(retained.artifactBytes(ProjectionArtifactKind.CATALOG)!!)
        val retainedPins = pinsOf(retained)

        val unchanged = SemanticComparison.compare(ScenarioKind.CATALOG, run.variant.catalog, retainedCatalog)
        assertTrue(unchanged.isIdentical, "control: before a catalog update the current catalog equals the retained one")

        val current = run.variant.deepCopy()
        current.catalog.put("revision", 4)
        val result = SemanticComparison.compare(ScenarioKind.CATALOG, current.catalog, retainedCatalog)
        assertEquals(1, result.differences.size, "exactly one difference between the current and the retained catalog")
        assertEquals(1, result.identity.size, "the difference is an identity difference")
        assertEquals(0, result.content.size, "no content difference")
        assertEquals(0, result.spelling.size, "no spelling difference")
        assertEquals("/revision", result.identity.single().path, "the identity difference is at revision")
        assertEquals(DifferenceClass.IDENTITY, result.differences.single().kind, "its class is identity")
        assertEquals(listOf("catalogRevision"), current.pins.diff(retainedPins), "the pins differ in the catalog revision only")
        assertEquals(BigInteger.valueOf(4), current.pins.catalogRevision, "the current catalog revision is 4")

        val again = read(run)
        assertEquals(BigInteger.valueOf(3), pinsOf(again).catalogRevision, "control: the archive still reports catalog revision 3")
        assertEquals(emptyList<String>(), run.variant.pins.diff(pinsOf(again)), "control: the archive still returns every original pin")
        assertArrayEquals(ScenarioFixtures.mapper.writeValueAsBytes(run.variant.catalog), again.artifactBytes(ProjectionArtifactKind.CATALOG),
            "control: the archive still returns the original catalog bytes")
        assertNotEquals(ScenarioFixtures.mapper.writeValueAsBytes(current.catalog).toList(),
            again.artifactBytes(ProjectionArtifactKind.CATALOG)!!.toList(), "control: the current catalog bytes are not the retained bytes")
        assertArrayEquals(run.candidate, again.bytes(), "control: the retained build bytes are unchanged")
    }
}
