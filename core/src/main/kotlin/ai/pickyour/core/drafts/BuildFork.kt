package ai.pickyour.core.drafts

import ai.pickyour.core.contracts.ContractDecimal
import ai.pickyour.core.contracts.ContractRejected
import ai.pickyour.core.contracts.FrozenBuildDecoding
import ai.pickyour.core.contracts.FrozenBuildSnapshot
import ai.pickyour.core.contracts.FrozenBuildSnapshotDecoder
import ai.pickyour.core.importing.JsonRejection
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import java.math.BigInteger
import java.security.MessageDigest
import java.util.UUID

/*
 * Preparation of a local fork from a received frozen v1 Build document (Android #123, local fork only).
 *
 * PROVISIONAL: every default marked "provisional" below (a fresh `draft-<UUID>` identity, the lineage
 * values, retaining every declared lock) stands until the maintainers answer the open design questions
 * D1 (identity), D2 (lineage fields) and D3 (permitted lock metadata). This file only COMPUTES a prepared
 * fork and returns it. It writes nothing to disk, defines no stored key name, opens no library and
 * touches no library file; persistence, entry points and account continuity are not here.
 */

/** The six lock declarations of a frozen Build. Provisional (D3): which of them a fork keeps is the caller's policy input. */
enum class BuildForkLock(val path: String) {
    CATALOG_SNAPSHOT_ID("locks.catalog_snapshot_id"),
    RULESET_ID("locks.ruleset_id"),
    RULESET_VERSION("locks.ruleset_version"),
    DEPENDENCY_GRAPH_ID("locks.dependency_graph_id"),
    DEPENDENCY_GRAPH_REVISION("locks.dependency_graph_revision"),
    PRICEBOOK_ID("locks.pricebook_id"),
}

/** Why an item is explained rather than silently carried. */
enum class BuildForkNoteKind {
    /** Absent in the source document; stays unanswered in the prepared draft, never defaulted. */
    MISSING,
    /** The caller says the share policy withheld it; any value in the bytes is ignored. */
    REDACTED,
    /** A pinned artifact the caller does not hold at the pinned id and version; the declared pin is kept, nothing is substituted. */
    UNAVAILABLE,
    /** Present in the source but not carried into the draft (no draft field, or not permitted by the lock policy). */
    NOT_CARRIED,
    /** A link dropped only because one of its endpoint selections was withheld; the link itself was not withheld. */
    DROPPED_WITH_SELECTION,
    /** After withholding, fewer selections remain than the two a frozen Build requires; not yet a representable Build. */
    BELOW_MINIMUM,
}

data class BuildForkNote(val kind: BuildForkNoteKind, val path: String) {
    // Printing must not disclose private draft or saved content.
    override fun toString(): String = "BuildForkNote"
}

/** The four pinned artifact kinds a Build lock can name. A held artifact is matched by kind as well as id. */
enum class BuildForkArtifact { CATALOG_SNAPSHOT, RULESET, DEPENDENCY_GRAPH, PRICEBOOK }

/**
 * A pinned artifact the receiving side holds. [version] is the ruleset version for [BuildForkArtifact.RULESET] and the
 * revision as decimal text for [BuildForkArtifact.DEPENDENCY_GRAPH], and must be absent for the other two kinds, whose pins
 * carry none. Held means kind, id and version are all equal; versions are compared as exact text, never interpreted.
 */
data class HeldArtifact(val kind: BuildForkArtifact, val id: String, val version: String? = null) {
    init {
        require(id.isNotBlank()) { "INVALID_HELD_ARTIFACT_ID" }
        val versioned = kind == BuildForkArtifact.RULESET || kind == BuildForkArtifact.DEPENDENCY_GRAPH
        require(!versioned || version != null) { "HELD_ARTIFACT_VERSION_REQUIRED" }
        require(versioned || version == null) { "HELD_ARTIFACT_VERSION_NOT_APPLICABLE" }
        require(version == null || version.isNotBlank()) { "HELD_ARTIFACT_VERSION_REQUIRED" }
    }
    override fun toString() = "HeldArtifact"

    companion object {
        fun catalogSnapshot(id: String) = HeldArtifact(BuildForkArtifact.CATALOG_SNAPSHOT, id)
        fun ruleset(id: String, version: String) = HeldArtifact(BuildForkArtifact.RULESET, id, version)
        fun dependencyGraph(id: String, revision: BigInteger) = HeldArtifact(BuildForkArtifact.DEPENDENCY_GRAPH, id, revision.toString())
        fun pricebook(id: String) = HeldArtifact(BuildForkArtifact.PRICEBOOK, id)
    }
}

/**
 * What the caller knows about the receiving side. Nothing here is fetched or verified by [BuildFork].
 * [retainedArtifacts] holds the pinned artifacts held locally, each by kind, id and (where the pin has one) version. [permittedLocks] is provisional (D3): all six by default.
 * [redactedPaths] comes from the share policy: `objectives.<field>` or `selections.<id>`.
 * [shareId] is a non-secret share identity for lineage (provisional, D2). It is refused when it has the shape of a link
 * (a character outside letters, digits, dot, underscore and hyphen) or of a token (longer than 64 characters, or three
 * dot-separated segments of ten or more URL-safe characters). This is a shape check only: it cannot prove an identifier
 * is not secret, so the caller remains responsible for passing a public identity.
 */
class BuildForkContext(
    val retainedArtifacts: Set<HeldArtifact> = emptySet(),
    val permittedLocks: Set<BuildForkLock> = BuildForkLock.entries.toSet(),
    val redactedPaths: Set<String> = emptySet(),
    val shareId: String? = null,
) {
    init {
        require(shareId == null || shareId.isNotBlank()) { "INVALID_SHARE_ID" }
        require(shareId == null || LINK_SAFE.matches(shareId)) { "SHARE_ID_LINK_SHAPE" }
        require(shareId == null || (shareId.length <= MAX_SHARE_ID && !JWT_SHAPE.matches(shareId))) { "SHARE_ID_TOKEN_SHAPE" }
        require(redactedPaths.all { it in OBJECTIVE_PATHS || (it.startsWith(SELECTION_PREFIX) && it.length > SELECTION_PREFIX.length) }) {
            "UNKNOWN_REDACTED_PATH"
        }
    }
    override fun toString() = "BuildForkContext"

    companion object {
        internal const val SELECTION_PREFIX = "selections."
        private const val MAX_SHARE_ID = 64
        private val LINK_SAFE = Regex("^[A-Za-z0-9._-]*$")
        private val JWT_SHAPE = Regex("^[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}$")
        internal val OBJECTIVE_PATHS = setOf(
            "objectives.region", "objectives.currency", "objectives.monthly_budget_amount", "objectives.requests_per_day",
            "objectives.avg_input_tokens", "objectives.avg_output_tokens", "objectives.max_concurrency",
            "objectives.max_latency_ms", "objectives.data_classification",
        )
    }
}

/** Facts about the source, as values only. Provisional (D2): which facts and what they are stored as is undecided. */
class BuildForkLineage(
    val sourceBuildId: String,
    val sourceRevision: BigInteger,
    /** Lower-case hex SHA-256 of the exact source bytes received, not of a re-encoding. */
    val sourceContentSha256: String,
    val shareId: String?,
) {
    override fun toString() = "BuildForkLineage"
}

sealed interface BuildForkResult {
    /**
     * [newId] is provisional (D1): by default `draft-<UUID>` like a library duplicate. [content] carries only what the
     * source states. [retainedLocks] holds the declared values the policy permits, exactly as declared.
     */
    class Ready(
        val newId: String,
        val content: DraftContent,
        val lineage: BuildForkLineage,
        val retainedLocks: Map<BuildForkLock, String>,
        val notes: List<BuildForkNote>,
        val suggestedTitle: String,
    ) : BuildForkResult {
        override fun toString() = "BuildForkResult.Ready"
    }

    sealed interface Refused : BuildForkResult
    data object UnsupportedVersion : Refused
    data object SchemaMismatch : Refused
    data class InvalidInput(val reason: JsonRejection) : Refused
    /** Valid frozen content that the local draft limits cannot hold; [code] is the draft layer's own reason code. */
    data class NotRepresentable(val code: String) : Refused
}

class BuildFork(
    private val newId: () -> String = { "draft-${UUID.randomUUID()}" },
    private val decoder: FrozenBuildSnapshotDecoder = FrozenBuildSnapshotDecoder(),
) {
    /** Never mutates [source] and keeps no reference to it. */
    fun prepare(source: ByteArray, context: BuildForkContext = BuildForkContext()): BuildForkResult {
        val bytes = source.copyOf()
        val build = when (val decoded = decoder.decode(bytes.inputStream())) {
            is FrozenBuildDecoding.Decoded -> decoded.build
            FrozenBuildDecoding.UnsupportedVersion -> return BuildForkResult.UnsupportedVersion
            FrozenBuildDecoding.SchemaMismatch -> return BuildForkResult.SchemaMismatch
            is FrozenBuildDecoding.InvalidInput -> return BuildForkResult.InvalidInput(decoded.reason)
        }
        val notes = ArrayList<BuildForkNote>()
        return try {
            val workload = workload(build, context, notes)
            val components = components(build, context, notes)
            val locks = locks(build, context, notes)
            // The draft has no room for these, so they are reported rather than dropped in silence.
            // A note carries the path only, never the value it refers to.
            notes += BuildForkNote(BuildForkNoteKind.NOT_CARRIED, "owner_ref")
            notes += BuildForkNote(BuildForkNoteKind.NOT_CARRIED, "lifecycle")
            notes += BuildForkNote(BuildForkNoteKind.NOT_CARRIED, "created_at")
            notes += BuildForkNote(BuildForkNoteKind.NOT_CARRIED, "updated_at")
            if (build.policy != null) notes += BuildForkNote(BuildForkNoteKind.NOT_CARRIED, "policy")
            if (build.extensions != null) notes += BuildForkNote(BuildForkNoteKind.NOT_CARRIED, "extensions")
            BuildForkResult.Ready(
                newId = newId(),
                content = DraftContent(workload = workload, components = components),
                lineage = BuildForkLineage(build.id, build.revision, sha256(bytes), context.shareId),
                retainedLocks = locks,
                notes = notes.toList(),
                suggestedTitle = build.name,
            )
        } catch (rejected: ContractRejected) {
            BuildForkResult.NotRepresentable(rejected.problem.name)
        } catch (invalid: IllegalArgumentException) {
            BuildForkResult.NotRepresentable(invalid.message ?: "NOT_REPRESENTABLE")
        }
    }

    private fun workload(build: FrozenBuildSnapshot, context: BuildForkContext, notes: MutableList<BuildForkNote>): DraftWorkload {
        val o = build.objectives
        fun <T> field(name: String, value: T?, declaredOptional: Boolean): T? {
            val path = "objectives.$name"
            if (path in context.redactedPaths) { notes += BuildForkNote(BuildForkNoteKind.REDACTED, path); return null }
            if (value == null && declaredOptional) notes += BuildForkNote(BuildForkNoteKind.MISSING, path)
            return value
        }
        return DraftWorkload(
            region = field("region", o.region, false),
            currency = field("currency", o.currency, false),
            monthlyBudgetAmount = field("monthly_budget_amount", o.monthlyBudgetAmount, true)?.let { ContractDecimal.parse(it) },
            requestsPerDay = field("requests_per_day", o.requestsPerDay, true),
            avgInputTokens = field("avg_input_tokens", o.averageInputTokens, true),
            avgOutputTokens = field("avg_output_tokens", o.averageOutputTokens, true),
            maxConcurrency = field("max_concurrency", o.maximumConcurrency, true),
            maxLatencyMs = field("max_latency_ms", o.maximumLatencyMs, true),
            dataClassification = field("data_classification", o.dataClassification, false)
                ?.let { classification ->
                    // The two enums carry the same values today; if they ever part, this is a refusal and not a crash.
                    // The message is the reason code prepare() turns into NotRepresentable, the same way the draft
                    // layer's own require() codes arrive.
                    DraftDataClassification.entries.firstOrNull { it.encoded == classification.encoded }
                        ?: throw IllegalArgumentException("UNKNOWN_DATA_CLASSIFICATION")
                },
        )
    }

    private fun components(build: FrozenBuildSnapshot, context: BuildForkContext, notes: MutableList<BuildForkNote>): DraftSelections {
        val withheld = build.selections.map { it.id }
            .filter { (BuildForkContext.SELECTION_PREFIX + it) in context.redactedPaths }.toSet()
        withheld.forEach { notes += BuildForkNote(BuildForkNoteKind.REDACTED, BuildForkContext.SELECTION_PREFIX + it) }
        val selections = build.selections.filter { it.id !in withheld }.map { LocalSelection.fromJson(it.toJson()) }
        val links = build.links.filter { link ->
            val kept = link.fromSelectionId !in withheld && link.toSelectionId !in withheld
            if (!kept) notes += BuildForkNote(BuildForkNoteKind.DROPPED_WITH_SELECTION, "links.${link.id}")
            kept
        }.map { link ->
            val node = JsonNodeFactory.instance.objectNode()
            node.put("id", link.id).put("from_selection_id", link.fromSelectionId)
                .put("to_selection_id", link.toSelectionId).put("relation", link.relation.encoded)
            if (link.required != null) node.put("required", link.required)
            LocalSelectionLink.fromJson(node)
        }
        if (selections.size < MIN_SELECTIONS) notes += BuildForkNote(BuildForkNoteKind.BELOW_MINIMUM, "selections")
        return DraftSelections(selections, links)
    }

    private fun locks(build: FrozenBuildSnapshot, context: BuildForkContext, notes: MutableList<BuildForkNote>): Map<BuildForkLock, String> {
        val l = build.locks
        val declared: Map<BuildForkLock, String?> = linkedMapOf(
            BuildForkLock.CATALOG_SNAPSHOT_ID to l.catalogSnapshotId,
            BuildForkLock.RULESET_ID to l.rulesetId,
            BuildForkLock.RULESET_VERSION to l.rulesetVersion,
            BuildForkLock.DEPENDENCY_GRAPH_ID to l.dependencyGraphId,
            BuildForkLock.DEPENDENCY_GRAPH_REVISION to l.dependencyGraphRevision.toString(),
            BuildForkLock.PRICEBOOK_ID to l.pricebookId,
        )
        val held: Map<BuildForkLock, HeldArtifact?> = mapOf(
            BuildForkLock.CATALOG_SNAPSHOT_ID to HeldArtifact(BuildForkArtifact.CATALOG_SNAPSHOT, l.catalogSnapshotId),
            BuildForkLock.RULESET_ID to HeldArtifact(BuildForkArtifact.RULESET, l.rulesetId, l.rulesetVersion),
            BuildForkLock.DEPENDENCY_GRAPH_ID to HeldArtifact(BuildForkArtifact.DEPENDENCY_GRAPH, l.dependencyGraphId, l.dependencyGraphRevision.toString()),
            BuildForkLock.PRICEBOOK_ID to l.pricebookId?.let { HeldArtifact(BuildForkArtifact.PRICEBOOK, it) },
        )
        val kept = linkedMapOf<BuildForkLock, String>()
        // One note at most per lock: absent, else not permitted, else kept (and flagged when the pinned artifact is not held).
        for ((lock, value) in declared) {
            if (value == null) { notes += BuildForkNote(BuildForkNoteKind.MISSING, lock.path); continue }
            if (lock !in context.permittedLocks) { notes += BuildForkNote(BuildForkNoteKind.NOT_CARRIED, lock.path); continue }
            kept[lock] = value
            val pin = held[lock]
            if (pin != null && pin !in context.retainedArtifacts) notes += BuildForkNote(BuildForkNoteKind.UNAVAILABLE, lock.path)
        }
        return kept
    }

    private companion object { const val MIN_SELECTIONS = 2 }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
