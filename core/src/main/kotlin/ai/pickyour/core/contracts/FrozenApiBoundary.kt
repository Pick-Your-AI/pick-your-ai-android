package ai.pickyour.core.contracts

import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult
import ai.pickyour.core.importing.JsonRejection
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.io.InputStream
import java.math.BigInteger
import java.util.Collections

/** The declared JSON body of one frozen v1 API response. */
sealed interface FrozenApiResponseBody {
    /** A complete document governed by one bundled frozen schema. */
    data class Document(val document: FrozenDocument) : FrozenApiResponseBody
    /** `components/schemas/Error`, used by every declared 404, 409 and 422 response. */
    data object Error : FrozenApiResponseBody
    /** The inline `listComponentKinds` 200 object. */
    data object ComponentKinds : FrozenApiResponseBody
    /** The inline `listCompatibleOptions` 200 object. */
    data object CompatibleOptions : FrozenApiResponseBody
}

/** The declared JSON request body of one frozen v1 API operation. */
sealed interface FrozenApiRequestBody {
    data class Document(val document: FrozenDocument) : FrozenApiRequestBody
    /** The inline `evaluateBuild` request object. */
    data object Evaluate : FrozenApiRequestBody
    /** The inline `estimateCost` request object. */
    data object EstimateCost : FrozenApiRequestBody
}

/**
 * Exactly the fourteen operations of the frozen `contracts/v1/api/openapi.yaml`, with their declared JSON
 * request bodies and response statuses. This is a client admission table, not a route, origin, credential,
 * timeout, retry or authority decision. Paths are relative to the frozen `/v1` server value.
 */
enum class FrozenApiOperation(
    val operationId: String,
    val method: String,
    val path: String,
    val request: FrozenApiRequestBody?,
    responses: Map<Int, FrozenApiResponseBody>,
) {
    LIST_COMPONENT_KINDS("listComponentKinds", "GET", "/component-kinds", null,
        mapOf(200 to FrozenApiResponseBody.ComponentKinds)),
    READ_CATALOG_SNAPSHOT("readCatalogSnapshot", "GET", "/catalog/snapshots/{snapshot_id}", null,
        read(FrozenDocument.CATALOG)),
    READ_DEPENDENCY_GRAPH("readDependencyGraph", "GET", "/dependencies/{dependency_id}", null,
        read(FrozenDocument.DEPENDENCY_GRAPH)),
    READ_RULESET("readRuleset", "GET", "/rulesets/{ruleset_id}", null, read(FrozenDocument.RULESET)),
    READ_PRICEBOOK("readPricebook", "GET", "/pricebooks/{pricebook_id}", null, read(FrozenDocument.PRICEBOOK)),
    CREATE_BUILD("createBuild", "POST", "/builds", FrozenApiRequestBody.Document(FrozenDocument.BUILD),
        created(FrozenDocument.BUILD)),
    READ_BUILD("readBuild", "GET", "/builds/{build_id}", null, read(FrozenDocument.BUILD)),
    REPLACE_BUILD_IF_REVISION_MATCHES("replaceBuildIfRevisionMatches", "PUT", "/builds/{build_id}",
        FrozenApiRequestBody.Document(FrozenDocument.BUILD),
        mapOf(200 to document(FrozenDocument.BUILD), 409 to FrozenApiResponseBody.Error, 422 to FrozenApiResponseBody.Error)),
    EVALUATE_BUILD("evaluateBuild", "POST", "/builds/{build_id}/evaluate", FrozenApiRequestBody.Evaluate,
        mapOf(200 to document(FrozenDocument.EVALUATION_REPORT), 409 to FrozenApiResponseBody.Error,
            422 to FrozenApiResponseBody.Error)),
    PUBLISH_RESOURCE_ESTIMATE("publishResourceEstimate", "POST", "/builds/{build_id}/resource-estimates",
        FrozenApiRequestBody.Document(FrozenDocument.RESOURCE_ESTIMATE), created(FrozenDocument.RESOURCE_ESTIMATE)),
    ESTIMATE_COST("estimateCost", "POST", "/builds/{build_id}/estimate-cost", FrozenApiRequestBody.EstimateCost,
        mapOf(200 to document(FrozenDocument.COST_ESTIMATE), 422 to FrozenApiResponseBody.Error)),
    RECORD_QUALITY_EVALUATION_RUN("recordQualityEvaluationRun", "POST", "/builds/{build_id}/quality-runs",
        FrozenApiRequestBody.Document(FrozenDocument.QUALITY_EVALUATION_RUN),
        created(FrozenDocument.QUALITY_EVALUATION_RUN)),
    LIST_COMPATIBLE_OPTIONS("listCompatibleOptions", "GET", "/builds/{build_id}/compatible-options", null,
        mapOf(200 to FrozenApiResponseBody.CompatibleOptions)),
    PROPOSE_DEPLOYMENT("proposeDeployment", "POST", "/builds/{build_id}/deployment-proposals",
        FrozenApiRequestBody.Document(FrozenDocument.DEPLOYMENT_MANIFEST), created(FrozenDocument.DEPLOYMENT_MANIFEST)),
    ;

    /** Declared status codes in frozen order; every other status is undeclared for this client. */
    val responses: Map<Int, FrozenApiResponseBody> = Collections.unmodifiableMap(LinkedHashMap(responses))
}

// Top-level, not companion: enum entries are constructed before an enum's companion object exists.
private fun document(document: FrozenDocument) = FrozenApiResponseBody.Document(document)
private fun read(document: FrozenDocument) = mapOf(200 to document(document), 404 to FrozenApiResponseBody.Error)
private fun created(document: FrozenDocument) = mapOf(201 to document(document), 422 to FrozenApiResponseBody.Error)

/** A closed frozen `Error` object. Its strings are server text, not user copy or a retry policy. */
class FrozenApiError(val code: String, val message: String, val correlationId: String?, val fieldPath: String?) {
    override fun toString(): String = "FrozenApiError"
}

enum class FrozenCompatibilityVerdict(val encoded: String) { COMPATIBLE("compatible"), INCOMPATIBLE("incompatible"), UNKNOWN("unknown") }

class FrozenCompatibleOption(
    val catalogItemId: String,
    val catalogItemVersion: String,
    val verdict: FrozenCompatibilityVerdict,
    ruleIds: List<String>,
) {
    val ruleIds: List<String> = Collections.unmodifiableList(ruleIds.toList())
    override fun toString(): String = "FrozenCompatibleOption"
}

/** A recorded ranking response. Admission does not make an option selectable or the build current. */
class FrozenCompatibleOptions(
    val buildId: String,
    val buildRevision: BigInteger,
    val kind: String,
    options: List<FrozenCompatibleOption>,
    val json: String,
) {
    val options: List<FrozenCompatibleOption> = Collections.unmodifiableList(options.toList())
    override fun toString(): String = "FrozenCompatibleOptions"
}

sealed interface FrozenApiAdmission {
    /** Fixed-schema, frozen-v1 document; decode [json] with that document's typed decoder when needed. */
    data class Document(val status: Int, val document: FrozenDocument, val json: String) : FrozenApiAdmission {
        override fun toString(): String = "FrozenApiAdmission.Document($status, $document)"
    }
    data class ErrorResponse(val status: Int, val error: FrozenApiError) : FrozenApiAdmission
    /** Every canonical registry kind is present and no other kind is. Metadata stays recorded JSON. */
    data class ComponentKinds(val status: Int, val schemaVersion: String, val kinds: List<String>, val json: String) :
        FrozenApiAdmission {
        override fun toString(): String = "FrozenApiAdmission.ComponentKinds($status)"
    }
    data class CompatibleOptions(val status: Int, val response: FrozenCompatibleOptions) : FrozenApiAdmission
    /** The operation declares no response for this status. The body was not read. */
    data class UndeclaredStatus(val status: Int) : FrozenApiAdmission
    data class InvalidInput(val reason: JsonRejection) : FrozenApiAdmission
    /** A present textual version other than the supported frozen `1.0.0`. */
    data object UnsupportedVersion : FrozenApiAdmission
    data object SchemaMismatch : FrozenApiAdmission
    /** Schema-valid shape naming a kind outside, or omitting a kind from, the pinned canonical registry. */
    data object NonCanonicalKind : FrozenApiAdmission
}

sealed interface FrozenApiRequestAdmission {
    data class Valid(val json: String) : FrozenApiRequestAdmission {
        override fun toString(): String = "FrozenApiRequestAdmission.Valid"
    }
    /** The frozen operation declares no request body. */
    data object NoRequestBody : FrozenApiRequestAdmission
    data class InvalidInput(val reason: JsonRejection) : FrozenApiRequestAdmission
    data object UnsupportedVersion : FrozenApiRequestAdmission
    data object SchemaMismatch : FrozenApiRequestAdmission
}

/**
 * Client-side admission of frozen v1 API bodies: status declaration, bounded strict UTF-8 JSON, explicit
 * unsupported-version results, fixed bundled or inline schemas and the pinned canonical kind registry.
 *
 * No transport, URL, header, ETag, If-Match, Idempotency-Key, credential, retry, cache, storage or UI state is
 * accessed or decided here. Input streams remain caller-owned; perform stream work off the UI thread and supply
 * timeout/cancellation in the transport. Results and models omit recorded values from default formatting.
 */
class FrozenApiBoundary {
    private val reader = BoundedJsonReader()
    private val validator = FrozenSchemaValidator()
    private val errorSchema = validator.fixedInlineSchema(ERROR_SCHEMA)
    private val componentKindsSchema = validator.fixedInlineSchema(COMPONENT_KINDS_SCHEMA)
    private val compatibleOptionsSchema = validator.fixedInlineSchema(COMPATIBLE_OPTIONS_SCHEMA)
    private val evaluateSchema = validator.fixedInlineSchema(EVALUATE_REQUEST_SCHEMA)
    private val estimateCostSchema = validator.fixedInlineSchema(ESTIMATE_COST_REQUEST_SCHEMA)

    fun admitResponse(operation: FrozenApiOperation, status: Int, body: InputStream): FrozenApiAdmission {
        val declared = operation.responses[status] ?: return FrozenApiAdmission.UndeclaredStatus(status)
        val parsed = when (val result = reader.read(body)) {
            is JsonInputResult.Rejected -> return FrozenApiAdmission.InvalidInput(result.reason)
            is JsonInputResult.Parsed -> result.value
        }
        return when (declared) {
            is FrozenApiResponseBody.Document -> document(status, declared.document, parsed)
            FrozenApiResponseBody.Error -> error(status, parsed)
            FrozenApiResponseBody.ComponentKinds -> componentKinds(status, parsed)
            FrozenApiResponseBody.CompatibleOptions -> compatibleOptions(status, parsed)
        }
    }

    /** Checks an outbound body before any transport sees it. Admission grants no write authority. */
    fun admitRequest(operation: FrozenApiOperation, body: InputStream): FrozenApiRequestAdmission {
        val declared = operation.request ?: return FrozenApiRequestAdmission.NoRequestBody
        val parsed = when (val result = reader.read(body)) {
            is JsonInputResult.Rejected -> return FrozenApiRequestAdmission.InvalidInput(result.reason)
            is JsonInputResult.Parsed -> result.value
        }
        val valid = when (declared) {
            is FrozenApiRequestBody.Document -> {
                if (unsupportedVersion(parsed)) return FrozenApiRequestAdmission.UnsupportedVersion
                validator.validateParsed(declared.document, parsed) == FrozenValidation.Valid
            }
            FrozenApiRequestBody.Evaluate -> evaluateSchema.validate(parsed).isEmpty()
            FrozenApiRequestBody.EstimateCost -> estimateCostSchema.validate(parsed).isEmpty()
        }
        return if (valid) FrozenApiRequestAdmission.Valid(parsed.toString()) else FrozenApiRequestAdmission.SchemaMismatch
    }

    private fun document(status: Int, document: FrozenDocument, parsed: ObjectNode): FrozenApiAdmission {
        if (unsupportedVersion(parsed)) return FrozenApiAdmission.UnsupportedVersion
        return when (validator.validateParsed(document, parsed)) {
            FrozenValidation.Valid -> FrozenApiAdmission.Document(status, document, parsed.toString())
            else -> FrozenApiAdmission.SchemaMismatch
        }
    }

    private fun error(status: Int, parsed: ObjectNode): FrozenApiAdmission {
        if (errorSchema.validate(parsed).isNotEmpty()) return FrozenApiAdmission.SchemaMismatch
        return FrozenApiAdmission.ErrorResponse(status, FrozenApiError(parsed["code"].textValue(),
            parsed["message"].textValue(), parsed.get("correlation_id")?.textValue(), parsed.get("field_path")?.textValue()))
    }

    private fun componentKinds(status: Int, parsed: ObjectNode): FrozenApiAdmission {
        // Only a present textual version is a version result; absence or another type is a shape failure.
        if (unsupportedVersion(parsed)) return FrozenApiAdmission.UnsupportedVersion
        if (componentKindsSchema.validate(parsed).isNotEmpty()) return FrozenApiAdmission.SchemaMismatch
        val kinds = parsed["kinds"].fieldNames().asSequence().toList()
        if (kinds.toSet() != canonicalKinds) return FrozenApiAdmission.NonCanonicalKind
        return FrozenApiAdmission.ComponentKinds(status, parsed["schema_version"].textValue(),
            Collections.unmodifiableList(kinds), parsed.toString())
    }

    private fun compatibleOptions(status: Int, parsed: ObjectNode): FrozenApiAdmission {
        if (compatibleOptionsSchema.validate(parsed).isNotEmpty()) return FrozenApiAdmission.SchemaMismatch
        val kind = parsed["kind"].textValue()
        if (kind !in canonicalKinds) return FrozenApiAdmission.NonCanonicalKind
        val revision = try {
            parsed["build_revision"].decimalValue().toBigIntegerExact()
        } catch (_: ArithmeticException) {
            return FrozenApiAdmission.SchemaMismatch
        }
        val options = parsed["options"].map { option ->
            FrozenCompatibleOption(option["catalog_item_id"].textValue(), option["catalog_item_version"].textValue(),
                FrozenCompatibilityVerdict.entries.first { it.encoded == option["verdict"].textValue() },
                option["rule_ids"].map(JsonNode::textValue))
        }
        return FrozenApiAdmission.CompatibleOptions(status,
            FrozenCompatibleOptions(parsed["build_id"].textValue(), revision, kind, options, parsed.toString()))
    }

    private fun unsupportedVersion(parsed: ObjectNode): Boolean =
        parsed.path("schema_version").isTextual && parsed.path("schema_version").textValue() != SUPPORTED_VERSION

    internal companion object {
        const val SUPPORTED_VERSION = "1.0.0"

        /** The 29 kinds of the bundled, unchanged frozen registry, in registry order. */
        val canonicalKinds: Set<String> by lazy {
            val stream = checkNotNull(FrozenApiBoundary::class.java.getResourceAsStream(
                "/contracts/v1/schemas/component-registry.json")) { "Frozen registry resource missing" }
            val root = stream.use { ObjectMapper().readTree(it) }
            Collections.unmodifiableSet(LinkedHashSet(root["kinds"].fieldNames().asSequence().toList()))
        }

        // JSON transcriptions of the frozen OpenAPI inline schemas. FrozenApiBoundaryTest pins the source bytes and
        // checks that each constant equals its block in that file.
        const val ERROR_SCHEMA = """{"type":"object","additionalProperties":false,"required":["code","message"],
            "properties":{"code":{"type":"string"},"message":{"type":"string"},
            "correlation_id":{"type":"string"},"field_path":{"type":"string"}}}"""
        const val COMPONENT_KINDS_SCHEMA = """{"type":"object","required":["schema_version","kinds"],
            "properties":{"schema_version":{"type":"string"},
            "kinds":{"type":"object","additionalProperties":{"type":"object"}}}}"""
        const val COMPATIBLE_OPTIONS_SCHEMA = """{"type":"object","additionalProperties":false,
            "required":["build_id","build_revision","kind","options"],
            "properties":{"build_id":{"type":"string"},"build_revision":{"type":"integer"},"kind":{"type":"string"},
            "options":{"type":"array","items":{"type":"object","additionalProperties":false,
            "required":["catalog_item_id","catalog_item_version","verdict","rule_ids"],
            "properties":{"catalog_item_id":{"type":"string"},"catalog_item_version":{"type":"string"},
            "verdict":{"type":"string","enum":["compatible","incompatible","unknown"]},
            "rule_ids":{"type":"array","items":{"type":"string"}}}}}}}"""
        const val EVALUATE_REQUEST_SCHEMA = """{"type":"object","additionalProperties":false,"required":["build_revision"],
            "properties":{"build_revision":{"type":"integer","minimum":1},"resource_estimate_id":{"type":"string"},
            "cost_estimate_id":{"type":"string"}}}"""
        const val ESTIMATE_COST_REQUEST_SCHEMA = """{"type":"object","additionalProperties":false,
            "required":["build_revision","pricebook_id","period_days"],
            "properties":{"build_revision":{"type":"integer","minimum":1},"pricebook_id":{"type":"string"},
            "period_days":{"type":"integer","minimum":1}}}"""
    }
}
