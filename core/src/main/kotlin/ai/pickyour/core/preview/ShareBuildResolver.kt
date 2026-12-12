package ai.pickyour.core.preview

import ai.pickyour.core.contracts.FrozenBuildDecoding
import ai.pickyour.core.contracts.FrozenBuildLocks
import ai.pickyour.core.contracts.FrozenBuildSnapshotDecoder
import java.io.InputStream
import java.math.BigInteger

class ResolvedBuildIdentities internal constructor(
    val buildId: String,
    val buildRevision: BigInteger,
    val locks: FrozenBuildLocks,
) {
    override fun toString(): String = "ResolvedBuildIdentities"
}

sealed interface ShareBuildResolution {
    data class Resolved(val identities: ResolvedBuildIdentities) : ShareBuildResolution
    data class Rejected(val reason: ShareRefusal) : ShareBuildResolution
}

class ShareBuildResolver {
    fun resolve(input: InputStream): ShareBuildResolution {
        val decoder = FrozenBuildSnapshotDecoder()
        return when (val result = decoder.decode(input)) {
            is FrozenBuildDecoding.Decoded -> ShareBuildResolution.Resolved(
                ResolvedBuildIdentities(result.build.id, result.build.revision, result.build.locks),
            )
            is FrozenBuildDecoding.InvalidInput -> ShareBuildResolution.Rejected(ShareRefusal.INVALID_INPUT)
            FrozenBuildDecoding.UnsupportedVersion -> ShareBuildResolution.Rejected(ShareRefusal.UNSUPPORTED_VERSION)
            FrozenBuildDecoding.SchemaMismatch -> ShareBuildResolution.Rejected(ShareRefusal.SCHEMA_MISMATCH)
        }
    }
}
