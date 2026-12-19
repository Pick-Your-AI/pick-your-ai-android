package ai.pickyour.core.preview

import ai.pickyour.core.cache.VerifiedArtifactCache
import ai.pickyour.core.drafts.LocalDraftStore
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executor

/**
 * Reopen keeps history, report side. Issue #55 catalog maintenance: when a draft
 * is reopened and a new analysis is dispatched, the last successful report must stay explicitly
 * stale (never silently presented as current). Through PreviewDraftAnalysis.snapshot() the stale
 * report is the last successful report while it is not the current result (PreviewDraftAnalysis.kt:95-96).
 * The harness mirrors PreviewDraftAnalysisTest's proven construction. No production code is changed.
 */
class CatalogMaintenanceReopenStaleFixtureTest {
    @TempDir lateinit var root: Path
    private val inputs = PreviewAnalysisInputs("catalog-v1:hash", "graph-v1:hash", "rules-v1:hash", "prices-v1:hash")
    private fun harness(name: String = "draft") = Harness(Files.createDirectory(root.resolve(name)))

    private class Queue : Executor {
        val tasks = mutableListOf<Runnable>()
        override fun execute(command: Runnable) { tasks.add(command) }
        fun run(index: Int = 0) { tasks.removeAt(index).run() }
    }
    private class Call(val request: PreviewAnalysisRequest, val complete: (PreviewAnalysisCompletion<String>) -> Unit) {
        fun succeed(value: String, identity: PreviewAnalysisIdentity = request.identity) =
            complete(PreviewAnalysisCompletion.Succeeded(identity, value))
    }
    private class Harness(val directory: Path) {
        val persistence = PreviewDraftPersistence(LocalDraftStore(directory) { path ->
            VerifiedArtifactCache(path, LocalDraftStore.MAX_BYTES)
        })
        val worker = Queue()
        val delivery = Queue()
        val calls = mutableListOf<Call>()
        val session = PreviewDraftAnalysis(persistence, worker, delivery, PreviewAnalysisEvaluator<String> { request, complete ->
            Call(request, complete).also(calls::add)
            PreviewAnalysisCancellation { }
        })
        fun seed(title: String = "saved"): PreviewStoredDraft =
            (persistence.save(null, PreviewDraftFields(title)) as PreviewDraftSave.Saved).record
        fun open(): PreviewAnalysisSaved {
            assertTrue(session.load())
            worker.run(); delivery.run()
            return binding()
        }
        fun binding() = (session.snapshot().storage as PreviewAnalysisStorage.Saved).binding
        fun analyze(binding: PreviewAnalysisSaved, value: PreviewAnalysisInputs): Call {
            assertTrue(session.setQualifiedInputs(binding, value))
            worker.run()
            return calls.last()
        }
        fun current(): PreviewAnalysisReport<String> =
            (session.snapshot().evaluation as PreviewAnalysisEvaluation.Current).report
    }

    @Test
    fun `the last report stays explicitly stale while a new analysis is pending`() {
        val h = harness(); h.seed()
        val binding = h.open()
        val call = h.analyze(binding, inputs)
        call.succeed("price snapshot"); h.delivery.run()
        val staleReport = h.current()
        // While it is the current result, it is not stale.
        assertNull(h.session.snapshot().stale)
        // Reopen the same draft: a fresh load of the saved record, then a new analysis with changed inputs.
        val reopened = h.open()
        h.analyze(reopened, inputs.copy(resourceEvidence = "estimator-v1:artifact-a"))
        assertSame(staleReport, h.session.snapshot().stale)
        assertFalse(h.session.snapshot().evaluation is PreviewAnalysisEvaluation.Current, "the old result is no longer current")
    }
}