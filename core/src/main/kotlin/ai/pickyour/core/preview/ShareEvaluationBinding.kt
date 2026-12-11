package ai.pickyour.core.preview

import ai.pickyour.core.contracts.FrozenEvaluationReport
import ai.pickyour.core.contracts.FrozenEvaluationReportDecoding
import ai.pickyour.core.contracts.FrozenEvaluationReportDecoder
import java.io.InputStream
import java.math.BigInteger

class HistoricalEvaluation internal constructor(
    val report: FrozenEvaluationReport,
    val buildId: String,
    val buildRevision: BigInteger,
) {
    override fun toString(): String = "HistoricalEvaluation"
}

class RequestedReevaluation internal constructor(
    val buildId: String,
    val buildRevision: BigInteger,
    val requestedAt: String,
) {
    override fun toString(): String = "RequestedReevaluation"
}

sealed interface ShareEvaluation {
    data class Historical(val value: HistoricalEvaluation) : ShareEvaluation
    data class Requested(val value: RequestedReevaluation) : ShareEvaluation
}

sealed interface ShareEvaluationResolution {
    data class Bound(val evaluation: ShareEvaluation.Historical) : ShareEvaluationResolution
    data class Rejected(val reason: ShareRefusal) : ShareEvaluationResolution
}

class ShareEvaluationBinding {
    fun bind(build: ResolvedBuildIdentities, reportInput: InputStream?): ShareEvaluationResolution {
        if (reportInput == null) return ShareEvaluationResolution.Rejected(ShareRefusal.REPORT_MISSING)
        val decoder = FrozenEvaluationReportDecoder()
        val report = when (val result = decoder.decode(reportInput)) {
            is FrozenEvaluationReportDecoding.Decoded -> result.report
            is FrozenEvaluationReportDecoding.InvalidInput ->
                return ShareEvaluationResolution.Rejected(ShareRefusal.INVALID_INPUT)
            FrozenEvaluationReportDecoding.UnsupportedVersion ->
                return ShareEvaluationResolution.Rejected(ShareRefusal.UNSUPPORTED_VERSION)
            FrozenEvaluationReportDecoding.SchemaMismatch ->
                return ShareEvaluationResolution.Rejected(ShareRefusal.SCHEMA_MISMATCH)
        }
        if (report.buildId != build.buildId || report.buildRevision != build.buildRevision)
            return ShareEvaluationResolution.Rejected(ShareRefusal.BUILD_MISMATCH)
        if (report.catalogSnapshotId != build.locks.catalogSnapshotId ||
            report.rulesetId != build.locks.rulesetId ||
            report.rulesetVersion != build.locks.rulesetVersion ||
            report.dependencyGraphId != build.locks.dependencyGraphId ||
            report.dependencyGraphRevision != build.locks.dependencyGraphRevision)
            return ShareEvaluationResolution.Rejected(ShareRefusal.LOCK_MISMATCH)
        return ShareEvaluationResolution.Bound(ShareEvaluation.Historical(HistoricalEvaluation(report, build.buildId, build.buildRevision)))
    }

    fun requested(build: ResolvedBuildIdentities, requestedAt: String): ShareEvaluation.Requested =
        ShareEvaluation.Requested(RequestedReevaluation(build.buildId, build.buildRevision, requestedAt))
}
