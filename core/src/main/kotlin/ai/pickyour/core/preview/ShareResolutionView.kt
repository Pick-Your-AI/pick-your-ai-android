package ai.pickyour.core.preview

import java.io.InputStream

/**
 * Resolves a frozen build snapshot and binds a frozen evaluation report to it, writing nothing.
 *
 * A view takes no writer, no store, no `Path` and no `File`: its only inputs are the two byte
 * streams, so it cannot reach a draft store, a snapshot archive or an artifact cache by
 * construction. The no-write property is proved by reflection over the public surface, and that
 * proof has two stated limits. Reflection sees method parameters, return types, constructor
 * parameters and declared field types; it cannot see a write through a static field or a global,
 * and it cannot see a writer reached through a generic type parameter after erasure, because
 * `getMethods()` yields erased types.
 */
class ShareResolutionView {
    fun resolve(buildInput: InputStream): ShareBuildResolution {
        return ShareBuildResolver().resolve(buildInput)
    }

    fun resolveWithReport(buildInput: InputStream, reportInput: InputStream?): ShareEvaluationResolution {
        return when (val resolution = ShareBuildResolver().resolve(buildInput)) {
            is ShareBuildResolution.Resolved ->
                ShareEvaluationBinding().bind(resolution.identities, reportInput)
            is ShareBuildResolution.Rejected ->
                ShareEvaluationResolution.Rejected(resolution.reason)
        }
    }
}
