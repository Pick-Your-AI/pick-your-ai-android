package ai.pickyour.core.analysis

import ai.pickyour.core.analysis.AnalysisRecoveryAction.*
import ai.pickyour.core.analysis.AnalysisRecoveryReason.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AnalysisRecoveryTest {
    private val identity = AnalysisIdentity("draft", 4, "catalog-v1", "graph-v1", "rules-v1", "prices-v1")

    private fun failedWith(failure: AnalysisFailure): Pair<AnalysisCoordinator<String>, AnalysisState<String>> {
        val coordinator = AnalysisCoordinator<String>()
        val ticket = coordinator.start(identity)
        assertTrue(coordinator.fail(ticket, failure))
        return coordinator to coordinator.snapshot()
    }

    @Test
    fun `every typed failure maps to a usable action or a named missing requirement`() {
        val expected = mapOf(
            AnalysisFailure.OFFLINE to Triple(OFFLINE, listOf(RETRY, GO_BACK), null),
            AnalysisFailure.TIMED_OUT to Triple(TIMED_OUT, listOf(RETRY, GO_BACK), null),
            AnalysisFailure.STORAGE_UNAVAILABLE to Triple(STORAGE_UNAVAILABLE, listOf(RETRY, GO_BACK), null),
            AnalysisFailure.SERVICE_UNAVAILABLE to Triple(SERVER_FAILURE, listOf(RETRY, GO_BACK), null),
            AnalysisFailure.UNAUTHORIZED to Triple(PERMISSION_DENIED, listOf(GO_BACK), AnalysisMissingRequirement.ACCESS),
            AnalysisFailure.NOT_FOUND to Triple(UNAVAILABLE_VERSION, listOf(GO_BACK), AnalysisMissingRequirement.PUBLISHED_VERSION),
            AnalysisFailure.INVALID_INPUT to Triple(INVALID_INPUT, listOf(EDIT_INPUT, GO_BACK), AnalysisMissingRequirement.VALID_INPUT),
        )
        assertEquals(AnalysisFailure.entries.toSet(), expected.keys, "A new failure needs its own recovery row")
        for ((failure, row) in expected) {
            val recovery = analysisRecovery(failedWith(failure).second)!!
            assertEquals(row.first, recovery.reason, "$failure")
            assertEquals(row.second, recovery.actions, "$failure")
            assertEquals(row.third, recovery.missing, "$failure")
            assertSame(identity, recovery.attempt, "$failure keeps the exact attempted inputs")
        }
    }

    @Test
    fun `loading always offers a way out instead of an indefinite spinner`() {
        val coordinator = AnalysisCoordinator<String>()
        coordinator.start(identity)
        val recovery = analysisRecovery(coordinator.snapshot())!!
        assertEquals(LOADING, recovery.reason)
        assertEquals(listOf(CANCEL, GO_BACK), recovery.actions)
        assertFalse(RETRY in recovery.actions, "A second request cannot start while one is pending")
    }

    @Test
    fun `no draft not started cancelled and succeeded states are distinct`() {
        val coordinator = AnalysisCoordinator<String>()
        val none = analysisRecovery(coordinator.snapshot())!!
        assertEquals(NO_DRAFT, none.reason)
        assertEquals(listOf(GO_BACK), none.actions)
        assertEquals(AnalysisMissingRequirement.DRAFT, none.missing)
        assertNull(none.attempt)

        coordinator.bind(identity)
        val idle = analysisRecovery(coordinator.snapshot())!!
        assertEquals(NOT_STARTED, idle.reason)
        assertEquals(listOf(RETRY), idle.actions)

        val ticket = coordinator.start(identity)
        assertTrue(coordinator.cancel(ticket))
        val cancelled = analysisRecovery(coordinator.snapshot())!!
        assertEquals(CANCELLED, cancelled.reason)
        assertEquals(listOf(RETRY, GO_BACK), cancelled.actions)

        val next = coordinator.start(identity)
        assertTrue(coordinator.succeed(next, "report"))
        assertNull(analysisRecovery(coordinator.snapshot()))
    }

    @Test
    fun `retry repeats the exact inputs with a fresh ticket and never newer sources`() {
        val (coordinator, shown) = failedWith(AnalysisFailure.OFFLINE)
        val failedTicket = (shown as AnalysisState.Failed).ticket
        val retry = coordinator.retryFrom(shown)!!
        assertTrue(retry.sequence > failedTicket.sequence)
        assertSame(identity, retry.identity)
        assertEquals(AnalysisState.Pending(retry), coordinator.snapshot())
        assertFalse(coordinator.succeed(failedTicket, "late old report"))
    }

    @Test
    fun `double tap and stale screens start exactly one retry`() {
        val (coordinator, shown) = failedWith(AnalysisFailure.SERVICE_UNAVAILABLE)
        val first = coordinator.retryFrom(shown)
        assertNotNull(first)
        assertNull(coordinator.retryFrom(shown), "The same shown failure cannot start a second request")
        assertTrue(coordinator.fail(first!!, AnalysisFailure.SERVICE_UNAVAILABLE))
        assertNull(coordinator.retryFrom(shown), "An older screen cannot retry a newer failure")
        assertNotNull(coordinator.retryFrom(coordinator.snapshot()))
    }

    @Test
    fun `retry is refused where repeating cannot help`() {
        for (failure in listOf(AnalysisFailure.UNAUTHORIZED, AnalysisFailure.NOT_FOUND, AnalysisFailure.INVALID_INPUT)) {
            val (coordinator, shown) = failedWith(failure)
            assertNull(coordinator.retryFrom(shown), "$failure")
            assertSame(shown, coordinator.snapshot(), "$failure leaves the visible state unchanged")
        }
        val coordinator = AnalysisCoordinator<String>()
        assertNull(coordinator.retryFrom(coordinator.snapshot()), "No draft has nothing to retry")
        val ticket = coordinator.start(identity)
        assertNull(coordinator.retryFrom(coordinator.snapshot()), "Pending cannot be retried")
        assertTrue(coordinator.succeed(ticket, "report"))
        assertNull(coordinator.retryFrom(coordinator.snapshot()), "A report needs no retry")
    }

    @Test
    fun `changed inputs make an old failure screen unable to retry the old inputs`() {
        val (coordinator, shown) = failedWith(AnalysisFailure.TIMED_OUT)
        assertTrue(coordinator.bind(identity.copy(revision = 5)))
        assertNull(coordinator.retryFrom(shown))
        val idle = coordinator.snapshot()
        val retry = coordinator.retryFrom(idle)!!
        assertEquals(5, retry.identity.revision)
    }

    @Test
    fun `cancel from a stale pending screen cannot cancel the newer attempt`() {
        val coordinator = AnalysisCoordinator<String>()
        coordinator.start(identity)
        val oldShown = coordinator.snapshot()
        val newer = coordinator.start(identity)
        assertFalse(coordinator.cancelFrom(oldShown))
        assertEquals(AnalysisState.Pending(newer), coordinator.snapshot())
        assertTrue(coordinator.cancelFrom(coordinator.snapshot()))
        assertEquals(AnalysisState.Cancelled(newer), coordinator.snapshot())
        assertFalse(coordinator.cancelFrom(coordinator.snapshot()), "Only a pending screen can cancel")
    }

    @Test
    fun `concurrent retries from one failure start one request`() {
        val (coordinator, shown) = failedWith(AnalysisFailure.OFFLINE)
        val pool = Executors.newFixedThreadPool(8)
        val gate = CountDownLatch(1)
        try {
            val results = (1..32).map { pool.submit<AnalysisTicket?> { gate.await(); coordinator.retryFrom(shown) } }
            gate.countDown()
            val started = results.mapNotNull { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, started.size)
            assertEquals(AnalysisState.Pending(started.single()), coordinator.snapshot())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `recovery exposes no draft or source identities in diagnostics`() {
        val recovery = analysisRecovery(failedWith(AnalysisFailure.NOT_FOUND).second)!!
        val text = recovery.toString()
        for (secret in listOf("draft", "catalog-v1", "graph-v1", "rules-v1", "prices-v1")) {
            assertFalse(text.contains(secret), text)
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (recovery.actions as MutableList<AnalysisRecoveryAction>).add(RETRY)
        }
    }
}
