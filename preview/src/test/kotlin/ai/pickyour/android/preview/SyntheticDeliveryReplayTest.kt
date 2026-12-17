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

    private data class Delivery(val slot: SyntheticAttemptSlot, val atMillis: Long, val accepted: Boolean)

    /** A coordinator snapshot and the attempt that, by the script, should own it. */
    private data class Recorded(
        val state: AnalysisState<SyntheticScenarioReception.Accepted>,
        val owner: SyntheticAttemptSlot,
    )

    /** Test-only virtual-time player. It stops at RequireExplicitRetry until [explicitRetry] is called. */
    private inner class Player(script: SyntheticDeliveryScript, private val selected: SyntheticScenarioId) {
        val coordinator = AnalysisCoordinator<SyntheticScenarioReception.Accepted>()
        val tickets = EnumMap<SyntheticAttemptSlot, AnalysisTicket>(SyntheticAttemptSlot::class.java)
        val deliveries = mutableListOf<Delivery>()
        val states = mutableListOf<Recorded>()
        /** The sample each started slot asked for, to compare with the ticket the coordinator reports. */
        val startedSample = EnumMap<SyntheticAttemptSlot, SyntheticScenarioId>(SyntheticAttemptSlot::class.java)
        private var owner: SyntheticAttemptSlot? = null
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
                        startedSample[step.slot] = target(step.target)
                        tickets[step.slot] = coordinator.start(identity(sample(target(step.target))))
                        owner = step.slot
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
                        if (accepted) owner = step.slot
                    }
                    SyntheticDeliveryStep.RequireExplicitRetry -> waitingForExplicitRetry = true
                }
                states += Recorded(coordinator.snapshot(), checkNotNull(owner))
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
            player.states.map { it.state::class })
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
        assertEquals(identity(sample(SyntheticScenarioId.FAILED_RULE)), failed.ticket.identity)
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
        // Probe while a newer attempt with the same identity is pending, so only the ticket check can refuse.
        val probe = player.coordinator.start(first.identity)
        assertFalse(player.coordinator.succeed(first, sample(SyntheticScenarioId.FAILED_RULE)))
        assertFalse(player.coordinator.fail(first, AnalysisFailure.SERVICE_UNAVAILABLE))
        assertSame(probe, (player.coordinator.snapshot() as AnalysisState.Pending).ticket)
    }

    @Test fun newerFirstRejectsTheOlderSuccessAndKeepsTheSelectedResultVisible() {
        for (selected in SyntheticScenarioId.entries) {
            val player = play(SyntheticDeliveryScript.NEWER_FIRST, selected)
            assertEquals(listOf(SyntheticAttemptSlot.SELECTED to true, SyntheticAttemptSlot.OLDER to false),
                player.deliveries.map { it.slot to it.accepted })
            val visible = player.coordinator.snapshot() as AnalysisState.Succeeded
            assertSame(player.tickets.getValue(SyntheticAttemptSlot.SELECTED), visible.ticket)
            assertEquals(selected, visible.report.identity.scenario)
            // Probe while a newer attempt with the older attempt's own identity is pending: matching identity
            // alone cannot let the older ticket complete, so only the ticket check can refuse it.
            val older = player.tickets.getValue(SyntheticAttemptSlot.OLDER)
            val probe = player.coordinator.start(older.identity)
            assertFalse(player.coordinator.succeed(older, sample(SyntheticScenarioId.CORE_BUILD)))
            assertSame(probe, (player.coordinator.snapshot() as AnalysisState.Pending).ticket)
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
        assertEquals(identity(sample(SyntheticScenarioId.PARTIAL_QUOTE)), visible.ticket.identity)
        // A later cancellation or failure of the same retired ticket changes nothing.
        assertFalse(player.coordinator.cancel(visible.ticket))
        assertFalse(player.coordinator.fail(visible.ticket, AnalysisFailure.SERVICE_UNAVAILABLE))
        assertSame(visible, player.coordinator.snapshot())
        // Even with a newer attempt of the same identity pending, the cancelled ticket cannot complete.
        val probe = player.coordinator.start(visible.ticket.identity)
        assertFalse(player.coordinator.succeed(visible.ticket, sample(SyntheticScenarioId.PARTIAL_QUOTE)))
        assertSame(probe, (player.coordinator.snapshot() as AnalysisState.Pending).ticket)
    }

    @Test fun everyRecordedStateKeepsTheSyntheticFixtureIdentity() {
        val seen = mutableSetOf<kotlin.reflect.KClass<*>>()
        for (selected in SyntheticScenarioId.entries) {
            val players = SyntheticDeliveryScript.entries.map { play(it, selected) } +
                Player(SyntheticDeliveryScript.DELAYED, selected).play(cancelSelectedAtMillis = 300)
            for (player in players) for ((state, owner) in player.states) {
                seen += state::class
                val ticket = when (state) {
                    is AnalysisState.Pending -> state.ticket
                    is AnalysisState.Succeeded -> state.ticket.also {
                        assertEquals(player.startedSample.getValue(owner), state.report.identity.scenario)
                        assertEquals("${state.report.identity.classification}/${state.report.identity.descriptor}",
                            it.identity.draftId)
                    }
                    is AnalysisState.Failed -> state.ticket
                    is AnalysisState.Cancelled -> state.ticket
                    is AnalysisState.Idle -> throw AssertionError("A started script never returns to idle")
                }
                // The coordinator must report the attempt the script expects, carrying that sample's synthetic identity.
                assertSame(player.tickets.getValue(owner), ticket)
                val expected = identity(sample(player.startedSample.getValue(owner)))
                assertEquals(expected, ticket.identity)
                assertTrue(ticket.identity.draftId.startsWith("synthetic/android-preview-scenarios-1/"))
            }
        }
        assertEquals(setOf(AnalysisState.Pending::class, AnalysisState.Succeeded::class,
            AnalysisState.Failed::class, AnalysisState.Cancelled::class), seen)
    }
}
