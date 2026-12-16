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
 * parser text.
 */
object FrozenDocumentSources {
    fun catalogSnapshot(opener: DocumentStreamOpener): AnalysisSource<FrozenCatalogSnapshot> {
        val decoder = FrozenCatalogDecoder()
        return source(opener) { input ->
            when (val result = decoder.decodeSnapshot(input)) {
                is FrozenCatalogDecoding.Decoded -> result.value
                else -> rejected()
            }
        }
    }

    fun buildSnapshot(opener: DocumentStreamOpener): AnalysisSource<FrozenBuildSnapshot> {
        val decoder = FrozenBuildSnapshotDecoder()
        return source(opener) { input ->
            when (val result = decoder.decode(input)) {
                is FrozenBuildDecoding.Decoded -> result.build
                else -> rejected()
            }
        }
    }

    fun evaluationReport(opener: DocumentStreamOpener): AnalysisSource<FrozenEvaluationReport> {
        val decoder = FrozenEvaluationReportDecoder()
        return source(opener) { input ->
            when (val result = decoder.decode(input)) {
                is FrozenEvaluationReportDecoding.Decoded -> result.report
                else -> rejected()
            }
        }
    }

    private fun <R> source(opener: DocumentStreamOpener, decode: (InputStream) -> R): AnalysisSource<R> =
        AnalysisSource { identity, cancellation ->
            cancellation.throwIfCancelled()
            val report = opener.open(identity, cancellation).use(decode)
            cancellation.throwIfCancelled()
            report
        }

    private fun rejected(): Nothing = throw ClassifiedFailureException(AnalysisFailure.INVALID_INPUT)
}
