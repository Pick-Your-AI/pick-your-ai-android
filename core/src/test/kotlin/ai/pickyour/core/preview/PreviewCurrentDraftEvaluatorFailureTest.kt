package ai.pickyour.core.preview

import ai.pickyour.core.drafts.LocalDraftStore
import ai.pickyour.core.evaluation.DraftCurrentEvaluation
import ai.pickyour.core.evaluation.DraftCurrentEvaluator
import ai.pickyour.core.evaluation.DraftCurrentInputs
import ai.pickyour.core.evaluation.DraftCurrentOutcome
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** An evaluator that fails is withheld as a failure, never shown as a current result. */
class PreviewCurrentDraftEvaluatorFailureTest {
    @TempDir lateinit var root: Path
    private var serial = 0
    private var calls = 0

    private fun fixture(name: String) = requireNotNull(
        javaClass.getResourceAsStream("/contracts/v1/examples/$name.json")
    ).use { it.readBytes() }

    private fun inputs() = requireNotNull(
        DraftCurrentInputs.read(fixture("catalog"), fixture("dependency-graph"), fixture("ruleset"))
    )

    private class Store(val adapter: PreviewDraftPersistence)

    private fun store(): Store {
        val local = LocalDraftStore(Files.createDirectory(root.resolve("draft-${serial++}")))
        val adapter = PreviewDraftPersistence(local)
        val saved = adapter.save(null, PreviewDraftFields("private synthetic draft"))
        assertTrue(saved is PreviewDraftSave.Saved)
        return Store(adapter)
    }

    private fun load(s: Store) = (s.adapter.load() as PreviewDraftLoad.Available).record

    private fun files() = Files.walk(root).use { paths ->
        paths.filter(Files::isRegularFile).toList().associate {
            root.relativize(it).toString() to Files.readAllBytes(it).toList()
        }
    }

    /** Throws on the first call only, then behaves like the real evaluator. */
    private fun failFirst(request: DraftCurrentEvaluation): DraftCurrentOutcome {
        calls++
        if (calls == 1) throw IllegalStateException("injected evaluator failure")
        return DraftCurrentEvaluator().evaluate(request)
    }

    @Test fun `an evaluator that throws is withheld as execution failed and never published`() {
        val s = store(); val record = load(s); val pins = inputs(); val owner = Any()
        val session = PreviewCurrentDraftAnalysis { failFirst(it) }
        val attempt = requireNotNull(session.update(record, pins, true, owner))
        assertTrue(session.state is PreviewCurrentDraftState.Rechecking)
        val before = files()
        session.execute(attempt, s.adapter::load)
        assertTrue(session.state is PreviewCurrentDraftState.Unavailable)
        val failed = session.state as PreviewCurrentDraftState.Unavailable
        assertEquals(PreviewCurrentUnavailable.EXECUTION_FAILED, failed.reason)
        assertNotNull(failed.recheck)
        assertEquals(1, calls)
        session.execute(attempt, s.adapter::load)
        assertEquals(1, calls)
        assertSame(failed, session.state)
        assertNull(session.update(record, pins, true, owner))
        assertSame(failed, session.state)
        assertEquals(before, files())
    }

    @Test fun `a fresh attempt after an evaluator failure recovers to a current result`() {
        val s = store(); val record = load(s); val pins = inputs(); val owner = Any()
        val session = PreviewCurrentDraftAnalysis { failFirst(it) }
        val first = requireNotNull(session.update(record, pins, true, owner))
        session.execute(first, s.adapter::load)
        val failed = session.state as PreviewCurrentDraftState.Unavailable
        assertEquals(PreviewCurrentUnavailable.EXECUTION_FAILED, failed.reason)
        session.invalidate(PreviewCurrentUnavailable.STORAGE_UNCONFIRMED)
        val second = requireNotNull(session.update(record, pins, true, owner))
        assertNotSame(first, second)
        session.execute(second, s.adapter::load)
        val current = session.state as PreviewCurrentDraftState.Current
        assertSame(second.request, current.request)
        assertNotSame(first.request, current.request)
        assertEquals(2, calls)
    }
}
