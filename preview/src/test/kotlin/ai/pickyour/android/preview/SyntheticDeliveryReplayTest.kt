package ai.pickyour.android.preview

import ai.pickyour.core.analysis.AnalysisCoordinator
import ai.pickyour.core.analysis.AnalysisFailure
import ai.pickyour.core.analysis.AnalysisIdentity
import ai.pickyour.core.analysis.AnalysisState
import ai.pickyour.core.analysis.AnalysisTicket
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.EnumMap

/**
 * Plays the four pinned synthetic delivery scripts against the packaged samples through the real
 * [AnalysisCoordinator], on a virtual clock. The player below is test-only: it is not a scheduler,
 * worker, repository or screen, and nothing here waits, retries automatically or opens a network.
 * It shows what the coordinator accepts and rejects for each script; it is not a screen transition,
 * lifecycle, accessibility or installed-device result.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SyntheticDeliveryReplayTest {
    private fun asset(path: String) = RuntimeEnvironment.getApplication().assets.open(path).use { it.readBytes() }
    private val manifest by lazy { asset(SyntheticScenarioPins.MANIFEST_PATH) }
    private val inputs by lazy { SyntheticScenarioAsset.entries.associateWith { asset(it.assetPath) } }
    private val samples = EnumMap<SyntheticScenarioId, SyntheticScenarioReception.Accepted>(SyntheticScenarioId::class.java)
    /** Each packaged sample is admitted once through the real readers, then reused as an immutable report. */
    private fun sample(id: SyntheticScenarioId): SyntheticScenarioReception.Accepted = samples.getOrPut(id) {
        SyntheticScenarioData.admit(id, manifest, inputs) as SyntheticScenarioReception.Accepted
    }

    /** Identity built only from fixture pins, so every coordinator state carries the synthetic labels. */
    private fun identity(sample: SyntheticScenarioReception.Accepted) = AnalysisIdentity(
        draftId = "${sample.identity.classification}/${sample.identity.descriptor}",
        revision = 0,
        catalog = SyntheticScenarioAsset.CATALOG.sha256,
        graph = SyntheticScenarioAsset.GRAPH.sha256,
        ruleset = SyntheticScenarioAsset.RULESET.sha256,
        pricebook = SyntheticScenarioAsset.PRICEBOOK.sha256,
    )

    private fun isSynthetic(identity: AnalysisIdentity) =
        identity.draftId.startsWith("synthetic/android-preview-scenarios-1/")

    private data class Delivery(val slot: SyntheticAttemptSlot, val atMillis: Long, val accepted: Boolean)

    /** Test-only virtual-time player. It stops at RequireExplicitRetry until [explicitRetry] is called. */
    private inner class Player(script: SyntheticDeliveryScript, private val selected: SyntheticScenarioId) {
        val coordinator = AnalysisCoordinator<SyntheticScenarioReception.Accepted>()
        val tickets = EnumMap<SyntheticAttemptSlot, AnalysisTicket>(SyntheticAttemptSlot::class.java)
        val deliveries = mutableListOf<Delivery>()
        val states = mutableListOf<AnalysisState<SyntheticScenarioReception.Accepted>>()
        var virtualMillis = 0L
            private set
        var waitingForExplicitRetry = false
            private set
        private val remaining = ArrayDeque(script.steps)

        private fun target(value: SyntheticScenarioTarget) = when (value) {
            SyntheticScenarioTarget.CORE_BUILD -> SyntheticScenarioId.CORE_BUILD
            SyntheticScenarioTarget.SELECTED -> selected
        }

        /** Runs steps until the script ends or an explicit retry is required. */
        fun play(cancelSelectedAtMillis: Long? = null): Player {
            while (!waitingForExplicitRetry && remaining.isNotEmpty()) {
                when (val step = remaining.removeFirst()) {
                    is SyntheticDeliveryStep.Start -> {
                        tickets[step.slot] = coordinator.start(identity(sample(target(step.target))))
                    }
                    is SyntheticDeliveryStep.AdvanceVirtualTime -> {
                        val cancelAt = cancelSelectedAtMillis
                        if (cancelAt != null && cancelAt in virtualMillis until virtualMillis + step.milliseconds) {
                            assertTrue(coordinator.cancel(tickets.getValue(SyntheticAttemptSlot.SELECTED)))
                        }
                        virtualMillis += step.milliseconds
                    }
                    is SyntheticDeliveryStep.Deliver -> {
                        val ticket = tickets.getValue(step.slot)
                        val accepted = when (step.outcome) {
                            SyntheticDeliveryOutcome.SUCCESS ->
                                coordinator.succeed(ticket, sample(selectedFor(step.slot)))
                            // Simulated unavailability is a typed failure, never a parser/provider message.
                            SyntheticDeliveryOutcome.SIMULATED_UNAVAILABLE ->
                                coordinator.fail(ticket, AnalysisFailure.SERVICE_UNAVAILABLE)
                        }
                        deliveries += Delivery(step.slot, virtualMillis, accepted)
                    }
                    SyntheticDeliveryStep.RequireExplicitRetry -> waitingForExplicitRetry = true
                }
                states += coordinator.snapshot()
            }
            return this
        }

        private fun selectedFor(slot: SyntheticAttemptSlot) =
            if (slot == SyntheticAttemptSlot.OLDER) SyntheticScenarioId.CORE_BUILD else selected

        /** Stands for the user's or test's explicit retry action. */
        fun explicitRetry(): Player {
            check(waitingForExplicitRetry)
            waitingForExplicitRetry = false
            return play()
        }
    }

    private fun play(script: SyntheticDeliveryScript, selected: SyntheticScenarioId): Player {
        val player = Player(script, selected).play()
        if (player.waitingForExplicitRetry) player.explicitRetry()
        return player
    }

    @Test fun everyScriptAndSampleEndsOnTheSelectedSyntheticResultThroughTheRealCoordinator() {
        for (script in SyntheticDeliveryScript.entries) for (selected in SyntheticScenarioId.entries) {
            val player = play(script, selected)
            val visible = player.coordinator.snapshot()
            assertTrue("${script.wireName}/${selected.wireName}", visible is AnalysisState.Succeeded)
            visible as AnalysisState.Succeeded
            assertEquals(selected, visible.report.identity.scenario)
            assertEquals("synthetic", visible.report.identity.classification)
            assertEquals(sample(selected).identity.descriptor, visible.report.identity.descriptor)
            val last = if (script == SyntheticDeliveryScript.FAILURE_THEN_EXPLICIT_RETRY) SyntheticAttemptSlot.RETRY
                else SyntheticAttemptSlot.SELECTED
            assertSame(player.tickets.getValue(last), visible.ticket)
        }
    }

    @Test fun delayedScriptStaysPendingUntilVirtualTimeAdvancesWithoutAnyWait() {
        val player = Player(SyntheticDeliveryScript.DELAYED, SyntheticScenarioId.UNKNOWN_EVIDENCE).play()
        assertEquals(listOf(AnalysisState.Pending::class, AnalysisState.Pending::class, AnalysisState.Succeeded::class),
            player.states.map { it::class })
        assertEquals(listOf(Delivery(SyntheticAttemptSlot.SELECTED, 750, true)), player.deliveries)
        assertEquals(750, player.virtualMillis)
        // The other scripts never advance the virtual clock.
        for (script in SyntheticDeliveryScript.entries - SyntheticDeliveryScript.DELAYED)
            assertEquals(0, play(script, SyntheticScenarioId.CORE_BUILD).virtualMillis)
    }

    @Test fun simulatedUnavailabilityStopsAtTheExplicitRetryAndTheRetryGetsAFreshTicket() {
        val player = Player(SyntheticDeliveryScript.FAILURE_THEN_EXPLICIT_RETRY, SyntheticScenarioId.FAILED_RULE).play()
        assertTrue(player.waitingForExplicitRetry)
        val failed = player.coordinator.snapshot()
        assertTrue(failed is AnalysisState.Failed)
        failed as AnalysisState.Failed
        assertEquals(AnalysisFailure.SERVICE_UNAVAILABLE, failed.failure)
        assertSame(player.tickets.getValue(SyntheticAttemptSlot.SELECTED), failed.ticket)
        assertTrue(isSynthetic(failed.ticket.identity))
        // Nothing starts again until the explicit action: no retry ticket exists yet.
        assertFalse(player.tickets.containsKey(SyntheticAttemptSlot.RETRY))
        assertSame(failed, player.coordinator.snapshot())

        player.explicitRetry()
        val first = player.tickets.getValue(SyntheticAttemptSlot.SELECTED)
        val retry = player.tickets.getValue(SyntheticAttemptSlot.RETRY)
        assertNotSame(first, retry)
        assertTrue(retry.sequence > first.sequence)
        assertEquals(first.identity, retry.identity)
        assertEquals(listOf(SyntheticAttemptSlot.SELECTED to true, SyntheticAttemptSlot.RETRY to true),
            player.deliveries.map { it.slot to it.accepted })
        // The retired failed ticket can no longer complete or replace the retried result.
        val succeeded = player.coordinator.snapshot() as AnalysisState.Succeeded
        assertFalse(player.coordinator.succeed(first, sample(SyntheticScenarioId.CORE_BUILD)))
        assertFalse(player.coordinator.fail(first, AnalysisFailure.SERVICE_UNAVAILABLE))
        assertSame(succeeded, player.coordinator.snapshot())
        assertSame(retry, succeeded.ticket)
    }

    @Test fun newerFirstRejectsTheOlderSuccessAndKeepsTheSelectedResultVisible() {
        for (selected in SyntheticScenarioId.entries) {
            val player = play(SyntheticDeliveryScript.NEWER_FIRST, selected)
            assertEquals(listOf(SyntheticAttemptSlot.SELECTED to true, SyntheticAttemptSlot.OLDER to false),
                player.deliveries.map { it.slot to it.accepted })
            val visible = player.coordinator.snapshot() as AnalysisState.Succeeded
            assertSame(player.tickets.getValue(SyntheticAttemptSlot.SELECTED), visible.ticket)
            assertEquals(selected, visible.report.identity.scenario)
            // Matching identity alone cannot let the older attempt complete, even for the core sample.
            assertFalse(player.coordinator.succeed(player.tickets.getValue(SyntheticAttemptSlot.OLDER),
                sample(SyntheticScenarioId.CORE_BUILD)))
            assertSame(visible, player.coordinator.snapshot())
        }
    }

    @Test fun cancellationDuringTheDelayRetiresTheAttemptAndRejectsItsLateDelivery() {
        val player = Player(SyntheticDeliveryScript.DELAYED, SyntheticScenarioId.PARTIAL_QUOTE)
            .play(cancelSelectedAtMillis = 300)
        assertEquals(listOf(Delivery(SyntheticAttemptSlot.SELECTED, 750, false)), player.deliveries)
        val visible = player.coordinator.snapshot()
        assertTrue(visible is AnalysisState.Cancelled)
        visible as AnalysisState.Cancelled
        assertSame(player.tickets.getValue(SyntheticAttemptSlot.SELECTED), visible.ticket)
        assertTrue(isSynthetic(visible.ticket.identity))
        // A later cancellation or failure of the same retired ticket changes nothing.
        assertFalse(player.coordinator.cancel(visible.ticket))
        assertFalse(player.coordinator.fail(visible.ticket, AnalysisFailure.SERVICE_UNAVAILABLE))
        assertSame(visible, player.coordinator.snapshot())
    }

    @Test fun everyRecordedStateKeepsTheSyntheticFixtureIdentity() {
        for (script in SyntheticDeliveryScript.entries) for (selected in SyntheticScenarioId.entries) {
            val player = play(script, selected)
            assertTrue(player.states.isNotEmpty())
            for (state in player.states) {
                val ticket = when (state) {
                    is AnalysisState.Pending -> state.ticket
                    is AnalysisState.Succeeded -> state.ticket.also {
                        assertEquals("synthetic", state.report.identity.classification)
                        assertEquals("android-preview-scenarios-1", state.report.identity.fixtureSet)
                        assertEquals("1.0.0", state.report.identity.schemaVersion)
                    }
                    is AnalysisState.Failed -> state.ticket
                    is AnalysisState.Cancelled -> state.ticket
                    is AnalysisState.Idle -> throw AssertionError("A started script never returns to idle")
                }
                assertTrue("${script.wireName}/${selected.wireName}", isSynthetic(ticket.identity))
            }
        }
    }
}
