package ai.pickyour.core.analysis

import ai.pickyour.core.contracts.FrozenBuildDecoding
import ai.pickyour.core.contracts.FrozenBuildSnapshot
import ai.pickyour.core.contracts.FrozenBuildSnapshotDecoder
import ai.pickyour.core.contracts.FrozenCatalogDecoder
import ai.pickyour.core.contracts.FrozenCatalogDecoding
import ai.pickyour.core.contracts.FrozenCatalogSnapshot
import ai.pickyour.core.contracts.FrozenEvaluationReport
import ai.pickyour.core.contracts.FrozenEvaluationReportDecoder
import ai.pickyour.core.contracts.FrozenEvaluationReportDecoding
import ai.pickyour.core.importing.JsonRejection
import java.io.IOException
import java.io.InputStream

/**
 * Opens the bytes for one attempt: a packaged preview asset, an app-private file or a transport
 * response body. It runs on the worker. The source closes the stream on every outcome, and an
 * opener may register [AnalysisCancellation.onCancel] to abort a blocking read.
 */
fun interface DocumentStreamOpener {
    fun open(identity: AnalysisIdentity, cancellation: AnalysisCancellation): InputStream
}

/**
 * Catalog, Build and evaluation-report adapters that delegate to the existing strict frozen-v1
 * decoders. Preview, local and remote variants differ only in their opener and [AdapterKind];
 * none adds a parallel reader, compatibility rule or schema. Every rejected document, whether
 * malformed, unsupported or a schema mismatch, crosses the boundary as INVALID_INPUT with no
 * parser text. A stream that fails while it is being read is not a document problem: it is
 * rethrown as a text-free IOException so [AnalysisFailureBoundary] reports the adapter as
 * unavailable. The shared reader drops the original exception, so a mid-read timeout is
 * reported as unavailable, not TIMED_OUT.
 */
object FrozenDocumentSources {
    fun catalogSnapshot(opener: DocumentStreamOpener): AnalysisSource<FrozenCatalogSnapshot> {
        // Built on the first load (the worker): the validator loads and compiles every schema.
        val decoder by lazy { FrozenCatalogDecoder() }
        return source(opener) { input ->
            when (val result = decoder.decodeSnapshot(input)) {
                is FrozenCatalogDecoding.Decoded -> result.value
                is FrozenCatalogDecoding.InvalidInput -> rejected(result.reason)
                else -> rejected(null)
            }
        }
    }

    fun buildSnapshot(opener: DocumentStreamOpener): AnalysisSource<FrozenBuildSnapshot> {
        // Built on the first load (the worker): the validator loads and compiles every schema.
        val decoder by lazy { FrozenBuildSnapshotDecoder() }
        return source(opener) { input ->
            when (val result = decoder.decode(input)) {
                is FrozenBuildDecoding.Decoded -> result.build
                is FrozenBuildDecoding.InvalidInput -> rejected(result.reason)
                else -> rejected(null)
            }
        }
    }

    fun evaluationReport(opener: DocumentStreamOpener): AnalysisSource<FrozenEvaluationReport> {
        // Built on the first load (the worker): the validator loads and compiles every schema.
        val decoder by lazy { FrozenEvaluationReportDecoder() }
        return source(opener) { input ->
            when (val result = decoder.decode(input)) {
                is FrozenEvaluationReportDecoding.Decoded -> result.report
                is FrozenEvaluationReportDecoding.InvalidInput -> rejected(result.reason)
                else -> rejected(null)
            }
        }
    }

    private fun <R> source(opener: DocumentStreamOpener, decode: (InputStream) -> R): AnalysisSource<R> =
        AnalysisSource { identity, cancellation ->
            cancellation.throwIfCancelled()
            val report = try {
                opener.open(identity, cancellation).use(decode)
            } catch (error: IOException) {
                // A stream closed by a cancel hook is cancellation, not an outage.
                cancellation.throwIfCancelled()
                throw error
            }
            cancellation.throwIfCancelled()
            report
        }

    private fun rejected(reason: JsonRejection?): Nothing =
        if (reason == JsonRejection.IO_FAILURE) throw IOException()
        else throw ClassifiedFailureException(AnalysisFailure.INVALID_INPUT)
}
