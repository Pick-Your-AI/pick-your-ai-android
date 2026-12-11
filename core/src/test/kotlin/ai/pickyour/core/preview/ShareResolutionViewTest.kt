package ai.pickyour.core.preview

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ShareResolutionViewTest {

    private val sweptClasses: List<Class<*>> = listOf(
        ShareRefusal::class.java,
        ResolvedBuildIdentities::class.java,
        ShareBuildResolution::class.java,
        ShareBuildResolver::class.java,
        HistoricalEvaluation::class.java,
        RequestedReevaluation::class.java,
        ShareEvaluation::class.java,
        ShareEvaluationResolution::class.java,
        ShareEvaluationBinding::class.java,
        ShareResolutionView::class.java,
    )

    private val excludedTypeNames: Set<String> = setOf(
        "ai.pickyour.core.cache.VerifiedArtifactCache",
        "ai.pickyour.core.drafts.LocalSnapshotArchive",
        "ai.pickyour.core.drafts.LocalDraftStore",
        "ai.pickyour.core.preview.PreviewDraftPersistence",
        "ai.pickyour.core.preview.PreviewDraftLibrary",
        "ai.pickyour.core.preview.PreviewActiveDraftStore",
        "ai.pickyour.core.preview.PreviewCatalogRetention",
        "java.io.OutputStream",
        "java.io.Writer",
        "java.nio.channels.FileChannel",
        "java.nio.file.Path",
        "java.io.File",
    )

    private val writerSimpleNames: Set<String> = excludedTypeNames
        .filter { it.startsWith("ai.pickyour.") }
        .mapTo(mutableSetOf()) { it.substringAfterLast('.') }

    private val pathOrFileNames: Set<String> = setOf("java.nio.file.Path", "java.io.File")

    private fun simpleName(type: Class<*>): String = type.name.substringAfterLast('.')

    private fun record(findings: MutableList<String>, owner: Class<*>, member: String, type: Class<*>, pathOrFileOnly: Boolean) {
        val name = type.name
        if (excludedTypeNames.contains(name) || (!pathOrFileOnly && writerSimpleNames.contains(simpleName(type)))) {
            findings += "$owner $member is $name"
        }
        if (pathOrFileOnly && pathOrFileNames.contains(name)) {
            findings += "$owner $member is $name"
        }
    }

    @Test fun `no public function or constructor of the new share classes takes a writer type`() {
        val findings = mutableListOf<String>()
        for (owner in sweptClasses) {
            for (method in owner.methods) {
                for ((index, parameter) in method.parameters.withIndex()) {
                    record(findings, owner, "method ${method.name} parameter ${index}", parameter.type, pathOrFileOnly = true)
                }
                record(findings, owner, "method ${method.name} return", method.returnType, pathOrFileOnly = false)
            }
            for (constructor in owner.constructors) {
                for ((index, parameter) in constructor.parameters.withIndex()) {
                    record(findings, owner, "constructor parameter ${index}", parameter.type, pathOrFileOnly = true)
                }
            }
            for (field in owner.declaredFields) {
                record(findings, owner, "field ${field.name}", field.type, pathOrFileOnly = false)
            }
        }
        assertTrue(findings.isEmpty(), "public surface of the swept share classes reaches an excluded type: ${findings.joinToString("; ")}")
    }

    @Test fun `the three share service classes declare no instance fields`() {
        val serviceClasses = listOf(ShareResolutionView::class.java, ShareBuildResolver::class.java, ShareEvaluationBinding::class.java)
        for (owner in serviceClasses) {
            val fields = owner.declaredFields
            assertTrue(fields.isEmpty(), "${owner.name} declares fields: ${fields.joinToString { it.name }}")
        }
    }
}
