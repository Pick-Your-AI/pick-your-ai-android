package ai.pickyour.core.contracts

import ai.pickyour.core.importing.JsonRejection
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.security.MessageDigest

class FrozenApiBoundaryTest {
    private val boundary = FrozenApiBoundary()
    private val mapper = ObjectMapper()

    private fun resource(path: String): ByteArray = requireNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() }
    private fun example(document: FrozenDocument): ObjectNode =
        mapper.readTree(resource("/contracts/v1/examples/${exampleNames.getValue(document)}.json")) as ObjectNode
    private fun registry(): ObjectNode = mapper.readTree(resource("/contracts/v1/schemas/component-registry.json")) as ObjectNode
    private fun respond(operation: FrozenApiOperation, status: Int, body: Any) =
        boundary.admitResponse(operation, status, bytes(body).inputStream())
    private fun request(operation: FrozenApiOperation, body: Any) = boundary.admitRequest(operation, bytes(body).inputStream())
    private fun bytes(body: Any): ByteArray = when (body) {
        is ByteArray -> body
        is String -> body.toByteArray()
        else -> mapper.writeValueAsBytes(body)
    }
    private fun options(): ObjectNode = mapper.readTree("""{"build_id":"build.fixture.1","build_revision":3,"kind":"model",
        "options":[{"catalog_item_id":"model.fixture.a","catalog_item_version":"1.0.0","verdict":"compatible","rule_ids":[]},
        {"catalog_item_id":"model.fixture.b","catalog_item_version":"2.1.0","verdict":"unknown","rule_ids":["r.2","r.1"]}]}""")
        as ObjectNode

    @Test fun `frozen OpenAPI bytes are the pinned import and the operation table matches them exactly`() {
        val source = frozenOpenApi()
        val digest = MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) }
        assertEquals("6a08d7230c23576889167da6cff48d95093da9dc04d4bfa6ece443ff35089a79", digest)
        val declared = frozenOperations(source.toString(Charsets.UTF_8))
        val table = FrozenApiOperation.entries.associate { operation ->
            operation.operationId to listOf(operation.method, operation.path, requestTarget(operation.request),
                operation.responses.entries.joinToString(",") { (status, body) -> "$status=${responseTarget(body)}" })
        }
        assertEquals(14, declared.size)
        assertEquals(declared, table)
        assertEquals(FrozenApiOperation.entries.size, FrozenApiOperation.entries.map { it.operationId }.toSet().size)
    }

    @Test fun `each inline schema transcription equals its block in the pinned frozen OpenAPI`() {
        val spec = YAMLMapper().readTree(frozenOpenApi())
        fun operation(operationId: String) = spec["paths"].properties().asSequence()
            .flatMap { (_, item) -> item.properties().asSequence().map { it.value } }
            .single { it["operationId"]?.asText() == operationId }
        val json = "application/json"
        val expected = mapOf(
            "Error" to spec["components"]["schemas"]["Error"],
            "listComponentKinds 200" to operation("listComponentKinds")["responses"]["200"]["content"][json]["schema"],
            "listCompatibleOptions 200" to operation("listCompatibleOptions")["responses"]["200"]["content"][json]["schema"],
            "evaluateBuild request" to operation("evaluateBuild")["requestBody"]["content"][json]["schema"],
            "estimateCost request" to operation("estimateCost")["requestBody"]["content"][json]["schema"],
        )
        val transcribed = mapOf(
            "Error" to FrozenApiBoundary.ERROR_SCHEMA,
            "listComponentKinds 200" to FrozenApiBoundary.COMPONENT_KINDS_SCHEMA,
            "listCompatibleOptions 200" to FrozenApiBoundary.COMPATIBLE_OPTIONS_SCHEMA,
            "evaluateBuild request" to FrozenApiBoundary.EVALUATE_REQUEST_SCHEMA,
            "estimateCost request" to FrozenApiBoundary.ESTIMATE_COST_REQUEST_SCHEMA,
        )
        expected.forEach { (name, block) ->
            assertNotNull(block, name)
            assertEquals(block, mapper.readTree(transcribed.getValue(name)), name)
        }
    }

    @Test fun `every declared document response admits its frozen example and keeps exact values`() {
        FrozenApiOperation.entries.forEach { operation ->
            operation.responses.forEach { (status, body) ->
                if (body !is FrozenApiResponseBody.Document) return@forEach
                val input = example(body.document)
                val result = respond(operation, status, input)
                assertTrue(result is FrozenApiAdmission.Document, operation.operationId)
                assertEquals(status, (result as FrozenApiAdmission.Document).status)
                assertEquals(body.document, result.document)
                val decoded = mapper.readTree(result.json)
                assertEquals(input, decoded)
                assertFalse(result.toString().contains(input["id"].textValue()))
            }
        }
        val wide = example(FrozenDocument.BUILD).put("revision", BigInteger("9".repeat(40)))
        val admitted = respond(FrozenApiOperation.READ_BUILD, 200, wide) as FrozenApiAdmission.Document
        assertEquals(BigInteger("9".repeat(40)), mapper.readTree(admitted.json)["revision"].bigIntegerValue())
    }

    @TestFactory fun `document responses distinguish unsupported versions from schema and kind failures`(): List<DynamicTest> =
        FrozenApiOperation.entries.flatMap { operation ->
            operation.responses.filterValues { it is FrozenApiResponseBody.Document }.map { (status, body) ->
                val document = (body as FrozenApiResponseBody.Document).document
                DynamicTest.dynamicTest("${operation.operationId} $status") {
                    listOf("2.0.0", "1.0.1", "1.0.0 ", "", "v1").forEach { version ->
                        assertEquals(FrozenApiAdmission.UnsupportedVersion,
                            respond(operation, status, example(document).put("schema_version", version)), version)
                    }
                    assertEquals(FrozenApiAdmission.SchemaMismatch, respond(operation, status, example(document).apply {
                        remove("schema_version")
                    }))
                    assertEquals(FrozenApiAdmission.SchemaMismatch,
                        respond(operation, status, example(document).put("schema_version", 1)))
                    assertEquals(FrozenApiAdmission.SchemaMismatch,
                        respond(operation, status, example(document).putNull("schema_version")))
                    assertEquals(FrozenApiAdmission.SchemaMismatch,
                        respond(operation, status, example(document).put("unexpected_field", true)))
                }
            }
        }

    @Test fun `unknown enums kinds and binary money are rejected at the response boundary`() {
        val build = example(FrozenDocument.BUILD).put("lifecycle", "secret-backend-text")
        assertEquals(FrozenApiAdmission.SchemaMismatch, respond(FrozenApiOperation.READ_BUILD, 200, build))
        val catalog = example(FrozenDocument.CATALOG)
        (catalog["items"][0] as ObjectNode).put("kind", "future_kind")
        assertEquals(FrozenApiAdmission.SchemaMismatch, respond(FrozenApiOperation.READ_CATALOG_SNAPSHOT, 200, catalog))
        val prices = example(FrozenDocument.PRICEBOOK)
        (prices["rates"][0]["unit_price"] as ObjectNode).put("amount", 0.8)
        assertEquals(FrozenApiAdmission.SchemaMismatch, respond(FrozenApiOperation.READ_PRICEBOOK, 200, prices))
        val prices2 = example(FrozenDocument.PRICEBOOK)
        (prices2["rates"][0]["unit_price"] as ObjectNode).put("amount", "0.80")
        val admitted = respond(FrozenApiOperation.READ_PRICEBOOK, 200, prices2) as FrozenApiAdmission.Document
        assertEquals("0.80", mapper.readTree(admitted.json)["rates"][0]["unit_price"]["amount"].textValue())
    }

    @Test fun `undeclared statuses are classified without reading the body`() {
        val untouched = object : InputStream() {
            var reads = 0
            override fun read(): Int { reads++; throw IOException("synthetic-private-body") }
        }
        FrozenApiOperation.entries.forEach { operation ->
            listOf(100, 201, 204, 302, 400, 401, 403, 404, 409, 422, 429, 500, 503).filter { it !in operation.responses }
                .forEach { status ->
                    assertEquals(FrozenApiAdmission.UndeclaredStatus(status), boundary.admitResponse(operation, status, untouched))
                }
        }
        assertEquals(0, untouched.reads)
        // The frozen API declares no 404 for list operations and no 409 for creation.
        assertEquals(FrozenApiAdmission.UndeclaredStatus(404), respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 404, "{}"))
        assertEquals(FrozenApiAdmission.UndeclaredStatus(409), respond(FrozenApiOperation.CREATE_BUILD, 409, "{}"))
    }

    @Test fun `declared error responses admit only the closed frozen Error object`() {
        FrozenApiOperation.entries.forEach { operation ->
            operation.responses.filterValues { it == FrozenApiResponseBody.Error }.keys.forEach { status ->
                val minimal = respond(operation, status, """{"code":"not_found","message":"No such build."}""")
                    as FrozenApiAdmission.ErrorResponse
                assertEquals(status, minimal.status)
                assertEquals("not_found", minimal.error.code)
                assertEquals("No such build.", minimal.error.message)
                assertNull(minimal.error.correlationId)
                assertNull(minimal.error.fieldPath)
                val full = respond(operation, status,
                    """{"code":"invalid","message":"","correlation_id":"corr-1","field_path":"/selections/0"}""")
                    as FrozenApiAdmission.ErrorResponse
                assertEquals("", full.error.message)
                assertEquals("corr-1", full.error.correlationId)
                assertEquals("/selections/0", full.error.fieldPath)
                assertFalse(full.toString().contains("corr-1"))
                listOf("""{"code":"x"}""", """{"message":"x"}""", """{"code":1,"message":"x"}""",
                    """{"code":"x","message":"x","retry_after":5}""", """{"code":"x","message":"x","field_path":null}""",
                    """{"code":"x","message":null}""").forEach { body ->
                    assertEquals(FrozenApiAdmission.SchemaMismatch, respond(operation, status, body), body)
                }
            }
        }
        // A success status never accepts an Error object in place of its document.
        assertEquals(FrozenApiAdmission.SchemaMismatch,
            respond(FrozenApiOperation.READ_BUILD, 200, """{"code":"x","message":"y"}"""))
    }

    @Test fun `component kinds must name exactly the pinned canonical registry`() {
        val admitted = respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, registry()) as FrozenApiAdmission.ComponentKinds
        assertEquals(29, admitted.kinds.size)
        assertEquals(registry()["kinds"].fieldNames().asSequence().toList(), admitted.kinds)
        assertEquals("1.0.0", admitted.schemaVersion)
        assertThrows(UnsupportedOperationException::class.java) { (admitted.kinds as MutableList<String>).add("x") }

        val extra = registry().also { (it["kinds"] as ObjectNode).putObject("future_kind") }
        assertEquals(FrozenApiAdmission.NonCanonicalKind, respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, extra))
        val missing = registry().also { (it["kinds"] as ObjectNode).remove("model") }
        assertEquals(FrozenApiAdmission.NonCanonicalKind, respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, missing))
        val renamed = registry().also {
            val kinds = it["kinds"] as ObjectNode
            kinds.set<ObjectNode>("Model", kinds.remove("model"))
        }
        assertEquals(FrozenApiAdmission.NonCanonicalKind, respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, renamed))

        assertEquals(FrozenApiAdmission.UnsupportedVersion,
            respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, registry().put("schema_version", "2.0.0")))
        assertEquals(FrozenApiAdmission.SchemaMismatch,
            respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, registry().apply { remove("schema_version") }))
        assertEquals(FrozenApiAdmission.SchemaMismatch,
            respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, registry().apply { remove("kinds") }))
        assertEquals(FrozenApiAdmission.SchemaMismatch,
            respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, registry().also { (it["kinds"] as ObjectNode).put("model", "x") }))
        // The inline schema leaves other top-level members open, as the frozen OpenAPI does.
        assertTrue(respond(FrozenApiOperation.LIST_COMPONENT_KINDS, 200, registry().put("description", "x"))
            is FrozenApiAdmission.ComponentKinds)
    }

    @Test fun `compatible options keep closed verdicts canonical kinds and exact revisions`() {
        val admitted = respond(FrozenApiOperation.LIST_COMPATIBLE_OPTIONS, 200, options()) as FrozenApiAdmission.CompatibleOptions
        val response = admitted.response
        assertEquals("build.fixture.1", response.buildId)
        assertEquals(BigInteger.valueOf(3), response.buildRevision)
        assertEquals("model", response.kind)
        assertEquals(listOf(FrozenCompatibilityVerdict.COMPATIBLE, FrozenCompatibilityVerdict.UNKNOWN), response.options.map { it.verdict })
        assertEquals(listOf("r.2", "r.1"), response.options[1].ruleIds)
        assertEquals(options(), mapper.readTree(response.json))
        assertThrows(UnsupportedOperationException::class.java) { (response.options as MutableList<FrozenCompatibleOption>).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (response.options[1].ruleIds as MutableList<String>).clear() }
        assertFalse(admitted.toString().contains("model.fixture"))
        assertEquals(FrozenCompatibilityVerdict.entries.map { it.encoded }, listOf("compatible", "incompatible", "unknown"))

        FrozenApiBoundary.canonicalKinds.forEach { kind ->
            assertTrue(respond(FrozenApiOperation.LIST_COMPATIBLE_OPTIONS, 200, options().put("kind", kind))
                is FrozenApiAdmission.CompatibleOptions, kind)
        }
        listOf("future_kind", "Model", "", "model ").forEach { kind ->
            assertEquals(FrozenApiAdmission.NonCanonicalKind,
                respond(FrozenApiOperation.LIST_COMPATIBLE_OPTIONS, 200, options().put("kind", kind)), kind)
        }
        val wide = respond(FrozenApiOperation.LIST_COMPATIBLE_OPTIONS, 200,
            options().toString().replace("\"build_revision\":3", "\"build_revision\":1${"0".repeat(30)}"))
            as FrozenApiAdmission.CompatibleOptions
        assertEquals(BigInteger.TEN.pow(30), wide.response.buildRevision)
        val exponent = respond(FrozenApiOperation.LIST_COMPATIBLE_OPTIONS, 200,
            options().toString().replace("\"build_revision\":3", "\"build_revision\":3.0e1")) as FrozenApiAdmission.CompatibleOptions
        assertEquals(BigInteger.valueOf(30), exponent.response.buildRevision)

        val mismatches = listOf<(ObjectNode) -> Unit>(
            { (it["options"][0] as ObjectNode).put("verdict", "maybe") },
            { (it["options"][0] as ObjectNode).put("verdict", "Compatible") },
            { (it["options"][0] as ObjectNode).put("score", 1) },
            { (it["options"][0] as ObjectNode).remove("rule_ids") },
            { ((it["options"][0] as ObjectNode)["rule_ids"] as ArrayNode).add(7) },
            { it.put("build_revision", 1.5) },
            { it.put("build_revision", "3") },
            { it.put("schema_version", "1.0.0") },
            { it.remove("options") },
            { it.putNull("kind") },
        )
        mismatches.forEachIndexed { index, mutate ->
            assertEquals(FrozenApiAdmission.SchemaMismatch,
                respond(FrozenApiOperation.LIST_COMPATIBLE_OPTIONS, 200, options().also(mutate)), "case $index")
        }
    }

    @Test fun `outbound request bodies are checked against the frozen declaration before transport`() {
        val withBodies = FrozenApiOperation.entries.filter { it.request != null }
        assertEquals(listOf("createBuild", "replaceBuildIfRevisionMatches", "evaluateBuild", "publishResourceEstimate",
            "estimateCost", "recordQualityEvaluationRun", "proposeDeployment"), withBodies.map { it.operationId })
        FrozenApiOperation.entries.filter { it.request == null }.forEach { operation ->
            assertEquals(FrozenApiRequestAdmission.NoRequestBody, boundary.admitRequest(operation, ByteArrayInputStream(ByteArray(0))))
        }
        withBodies.forEach { operation ->
            val body = operation.request
            if (body !is FrozenApiRequestBody.Document) return@forEach
            val input = example(body.document)
            val valid = request(operation, input)
            assertTrue(valid is FrozenApiRequestAdmission.Valid, operation.operationId)
            assertEquals(input, mapper.readTree((valid as FrozenApiRequestAdmission.Valid).json))
            assertEquals(FrozenApiRequestAdmission.UnsupportedVersion, request(operation, example(body.document).put("schema_version", "2.0.0")))
            assertEquals(FrozenApiRequestAdmission.SchemaMismatch, request(operation, example(body.document).put("extra", 1)))
            assertEquals(FrozenApiRequestAdmission.SchemaMismatch, request(operation, example(body.document).apply { remove("schema_version") }))
        }

        val evaluate = FrozenApiOperation.EVALUATE_BUILD
        listOf("""{"build_revision":1}""", """{"build_revision":2,"resource_estimate_id":"re.1","cost_estimate_id":""}""",
            """{"build_revision":1${"0".repeat(40)}}""", """{"build_revision":1.0}""").forEach { body ->
            assertTrue(request(evaluate, body) is FrozenApiRequestAdmission.Valid, body)
        }
        listOf("""{}""", """{"build_revision":0}""", """{"build_revision":-1}""", """{"build_revision":1.5}""",
            """{"build_revision":"1"}""", """{"build_revision":1,"extra":true}""", """{"build_revision":1,"cost_estimate_id":null}""")
            .forEach { body -> assertEquals(FrozenApiRequestAdmission.SchemaMismatch, request(evaluate, body), body) }
        val wide = request(evaluate, """{"build_revision":1${"0".repeat(40)}}""") as FrozenApiRequestAdmission.Valid
        assertEquals(BigInteger.TEN.pow(40), mapper.readTree(wide.json)["build_revision"].bigIntegerValue())

        val cost = FrozenApiOperation.ESTIMATE_COST
        assertTrue(request(cost, """{"build_revision":1,"pricebook_id":"prices.fixture.1","period_days":30}""")
            is FrozenApiRequestAdmission.Valid)
        listOf("""{"build_revision":1,"pricebook_id":"p"}""", """{"build_revision":1,"pricebook_id":"p","period_days":0}""",
            """{"build_revision":1,"pricebook_id":"p","period_days":30.5}""",
            """{"build_revision":1,"pricebook_id":1,"period_days":30}""",
            """{"build_revision":1,"pricebook_id":"p","period_days":30,"currency":"USD"}""")
            .forEach { body -> assertEquals(FrozenApiRequestAdmission.SchemaMismatch, request(cost, body), body) }
    }

    @Test fun `strict syntax failures keep sanitized reasons for requests and every declared response`() {
        val cases = listOf(
            "{\"code\":\"a\",\"code\":\"b\",\"message\":\"m\"}" to JsonRejection.INVALID_JSON,
            "{\"code\":\"a\",\"message\":\"m\"}{}" to JsonRejection.TRAILING_CONTENT,
            "[]" to JsonRejection.UNSUPPORTED_ROOT,
            "" to JsonRejection.INVALID_JSON,
            "{\"code\":\"a\",\"message\":\"m\"" to JsonRejection.INVALID_JSON,
            "{\"x\":" + "[".repeat(32) + "0" + "]".repeat(32) + "}" to JsonRejection.LIMIT_EXCEEDED,
        )
        FrozenApiOperation.entries.forEach { operation ->
            operation.responses.keys.forEach { status ->
                cases.forEach { (body, reason) ->
                    assertEquals(FrozenApiAdmission.InvalidInput(reason), respond(operation, status, body), "${operation.operationId} $status")
                }
                assertEquals(FrozenApiAdmission.InvalidInput(JsonRejection.INVALID_UTF8),
                    respond(operation, status, byteArrayOf(0x7b, 0xc3.toByte(), 0x28, 0x7d)))
            }
            if (operation.request != null) cases.forEach { (body, reason) ->
                assertEquals(FrozenApiRequestAdmission.InvalidInput(reason), request(operation, body))
            }
        }
        val oversized = ByteArray(1_048_577) { 0x20 }
        assertEquals(FrozenApiAdmission.InvalidInput(JsonRejection.LIMIT_EXCEEDED), respond(FrozenApiOperation.READ_BUILD, 200, oversized))
    }

    @Test fun `caller keeps stream ownership on success and every failure class`() {
        class Tracked(bytes: ByteArray) : ByteArrayInputStream(bytes) {
            var closed = false
            override fun close() { closed = true; super.close() }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int = super.read(bytes, offset, minOf(1, length))
        }
        listOf(bytes(example(FrozenDocument.BUILD)), "{}".toByteArray(), "{".toByteArray(),
            bytes(example(FrozenDocument.BUILD).put("schema_version", "9.9.9"))).forEach { input ->
            val response = Tracked(input)
            boundary.admitResponse(FrozenApiOperation.READ_BUILD, 200, response)
            assertFalse(response.closed)
            val outbound = Tracked(input)
            boundary.admitRequest(FrozenApiOperation.CREATE_BUILD, outbound)
            assertFalse(outbound.closed)
        }
        val broken = object : InputStream() {
            var closed = false
            override fun read(): Int = throw IOException("synthetic-private-body")
            override fun close() { closed = true }
        }
        val result = boundary.admitResponse(FrozenApiOperation.READ_BUILD, 200, broken)
        assertEquals(FrozenApiAdmission.InvalidInput(JsonRejection.IO_FAILURE), result)
        assertEquals(FrozenApiRequestAdmission.InvalidInput(JsonRejection.IO_FAILURE),
            boundary.admitRequest(FrozenApiOperation.CREATE_BUILD, broken))
        assertFalse(broken.closed)
        assertFalse(result.toString().contains("synthetic-private-body"))
    }

    @Test fun `canonical kinds are the 29 frozen registry entries and the table cannot be mutated`() {
        assertEquals(registry()["kinds"].fieldNames().asSequence().toList(), FrozenApiBoundary.canonicalKinds.toList())
        assertEquals(29, FrozenApiBoundary.canonicalKinds.size)
        assertThrows(UnsupportedOperationException::class.java) {
            (FrozenApiOperation.READ_BUILD.responses as MutableMap<Int, FrozenApiResponseBody>).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (FrozenApiBoundary.canonicalKinds as MutableSet<String>).add("future_kind")
        }
    }

    private companion object {
        /**
         * The build's resource copy rules are pinned by the delivery ledger, so read the imported file from the
         * checkout itself. Gradle runs tests from the core project directory, below the repository root.
         */
        fun frozenOpenApi(): ByteArray {
            var directory: File? = File(System.getProperty("user.dir")).absoluteFile
            while (directory != null) {
                val candidate = File(directory, "contracts/v1/api/openapi.yaml")
                if (candidate.isFile) return candidate.readBytes()
                directory = directory.parentFile
            }
            error("Frozen OpenAPI import not found above the test working directory")
        }

        val exampleNames = mapOf(
            FrozenDocument.BUILD to "build", FrozenDocument.CATALOG to "catalog", FrozenDocument.COST_ESTIMATE to "cost-estimate",
            FrozenDocument.DEPENDENCY_GRAPH to "dependency-graph", FrozenDocument.DEPLOYMENT_MANIFEST to "deployment-manifest",
            FrozenDocument.EVALUATION_REPORT to "evaluation-report", FrozenDocument.PRICEBOOK to "pricebook",
            FrozenDocument.QUALITY_EVALUATION_RUN to "quality-evaluation-run",
            FrozenDocument.RESOURCE_ESTIMATE to "resource-estimate", FrozenDocument.RULESET to "ruleset",
        )

        fun requestTarget(body: FrozenApiRequestBody?): String = when (body) {
            null -> "none"
            is FrozenApiRequestBody.Document -> "doc:${body.document.schemaName}"
            FrozenApiRequestBody.Evaluate -> "inline:evaluateBuild"
            FrozenApiRequestBody.EstimateCost -> "inline:estimateCost"
        }

        fun responseTarget(body: FrozenApiResponseBody): String = when (body) {
            is FrozenApiResponseBody.Document -> "doc:${body.document.schemaName}"
            FrozenApiResponseBody.Error -> "error"
            FrozenApiResponseBody.ComponentKinds -> "inline:listComponentKinds"
            FrozenApiResponseBody.CompatibleOptions -> "inline:listCompatibleOptions"
        }

        /**
         * Reads the fixed indentation of the pinned frozen file only. Its bytes are hash-pinned above, so this is a
         * transcription check of that one document, not a general OpenAPI parser.
         */
        fun frozenOperations(yaml: String): Map<String, List<String>> {
            val result = linkedMapOf<String, List<String>>()
            var path = ""
            var method = ""
            var operationId = ""
            var request = "none"
            var responses = mutableListOf<String>()
            var section = ""
            var status = ""
            var pendingRequestSchema = false
            fun flush() {
                if (operationId.isNotEmpty()) result[operationId] = listOf(method, path, request, responses.joinToString(","))
                operationId = ""; request = "none"; responses = mutableListOf(); section = ""; status = ""
            }
            fun target(line: String): String? {
                Regex("""\${'$'}ref: '\.\./schemas/([a-z-]+)\.schema\.json'""").find(line)?.let { return "doc:${it.groupValues[1]}" }
                if (Regex("""\${'$'}ref: '#/components/responses/(NotFound|Invalid|Conflict)'""").containsMatchIn(line)) return "error"
                if (line.trim() == "schema:") return "inline:$operationId"
                return null
            }
            for (line in yaml.lines()) {
                if (line == "components:") { flush(); break }
                Regex("""^  (/\S+):$""").find(line)?.let { flush(); path = it.groupValues[1]; return@let }
                Regex("""^    (get|put|post):$""").find(line)?.let { flush(); method = it.groupValues[1].uppercase() }
                Regex("""^      operationId: (\w+)$""").find(line)?.let { operationId = it.groupValues[1] }
                if (line == "      requestBody:") { section = "request"; pendingRequestSchema = true; continue }
                if (line == "      responses:") { section = "responses"; continue }
                if (section == "request" && pendingRequestSchema) {
                    target(line)?.let { request = it; pendingRequestSchema = false }
                }
                if (section == "responses") {
                    val code = Regex("""^        '(\d{3})':(.*)$""").find(line)
                    if (code != null) {
                        status = code.groupValues[1]
                        target(code.groupValues[2])?.let { responses += "$status=$it"; status = "" }
                    } else if (status.isNotEmpty()) {
                        target(line)?.let { responses += "$status=$it"; status = "" }
                    }
                }
            }
            return result
        }
    }
}
