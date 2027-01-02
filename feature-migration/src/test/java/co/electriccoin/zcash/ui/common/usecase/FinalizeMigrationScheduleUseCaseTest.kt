package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.PreparationStep
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.TransferProposal
import co.electriccoin.zcash.work.MigrationScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class FinalizeMigrationScheduleUseCaseTest {
    private fun schedule() =
        MigrationSchedule(
            transfers =
                listOf(
                    TransferProposal(
                        id = 11L,
                        amountZatoshi = 100_000L,
                        anchorHeight = 100L,
                        nextExecutableAfterHeight = 200L,
                        expiryHeight = 300L,
                    )
                ),
            estimatedDurationHours = 1,
            proposalHandle = 0L,
        )

    private fun mockEngine(
        restarted: Boolean = true,
        statuses: StateFlow<Synchronizer.Status> = MutableStateFlow(Synchronizer.Status.SYNCING),
    ): Synchronizer = mockk {
        every { status } returns statuses
        coEvery { restartSyncSession() } returns restarted
    }

    private fun useCase(
        scheduler: MigrationScheduler = mockk(relaxed = true),
        engine: Synchronizer = mockEngine(),
        engines: MutableStateFlow<Synchronizer?> = MutableStateFlow(engine),
        actual: () -> Synchronizer? = { engines.value },
    ) =
        FinalizeMigrationScheduleUseCase(
            migrationScheduler = scheduler,
            synchronizerProvider = mockk {
                every { synchronizer } returns engines
                every { isCurrentSynchronizer(any()) } answers { firstArg<Synchronizer>() === actual() }
            },
        )

    private suspend fun FinalizeMigrationScheduleUseCase.arm(sdk: OrchardMigrationSdk = mockk(relaxed = true)) =
        finalizeCommittedSchedule(schedule(), sdk, "owner", awaitAnchorEngine()) { true }

    @Test
    fun approvalArmsTheMigrationWorkerForTheReviewedAccount() =
        runTest {
            // The single worker chain is armed at commit; its first run asks the engine
            // (nextStep/syncWakeupSchedule) and computes every subsequent wake itself. Nothing is
            // persisted app-side anymore — the engine's committed state is the only record.
            val scheduler = mockk<MigrationScheduler>(relaxed = true)

            val engine = mockEngine()
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
            useCase(scheduler, engine).arm(sdk)
            coVerify(exactly = 0) { sdk.getMigrationTransferStates() }

            coVerifyOrder {
                engine.restartSyncSession()
                scheduler.scheduleAndAwait("owner", any())
            }
        }

    @Test
    fun firstWakeOnlyWaitsForBlocksStillAheadAtSigning() = runTest {
        val cases = listOf(205L to 0L, 180L to 20L, 90L to 100L, 0L to 100L, -1L to 100L)
        for ((tip, remaining) in cases) {
            val scheduler = mockk<MigrationScheduler>(relaxed = true)
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
                coEvery { estimatedChainTip() } returns tip
                coEvery { estimatedSecondsPerBlock() } returns 75L
                every { nu7ActivationHeight } returns null
            }
            useCase(scheduler).arm(sdk)
            coVerify(exactly = 1) { scheduler.scheduleAndAwait("owner", (remaining * 75L).seconds) }
        }
    }

    @Test
    fun refusedAnchorRestartKeepsCommittedPlanRetryable() = runTest {
        val engine = mockEngine(restarted = false)
        val scheduler = mockk<MigrationScheduler>(relaxed = true)

        assertFailsWith<IllegalStateException> { useCase(scheduler, engine).arm() }

        coVerify(exactly = 1) { engine.restartSyncSession() }
        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any()) }
    }

    @Test
    fun disconnectedEngineIsNotReadyForMigrationWrites() = runTest {
        val statuses = MutableStateFlow(Synchronizer.Status.DISCONNECTED)
        val engine = mockEngine(statuses = statuses)
        val scheduler = mockk<MigrationScheduler>(relaxed = true)

        assertFailsWith<IllegalStateException> { useCase(scheduler, engine).awaitAnchorEngine() }

        coVerify(exactly = 0) { engine.restartSyncSession() }
        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any()) }
    }

    @Test
    fun engineLosingReadinessBeforeAdmissionCanRetryWithoutRebindingItsPlan() = runTest {
        val statuses = MutableStateFlow(Synchronizer.Status.SYNCED)
        val engine = mockEngine(statuses = statuses)
        val finalize = useCase(engine = engine)
        assertEquals(engine, finalize.awaitAnchorEngine())

        statuses.value = Synchronizer.Status.DISCONNECTED
        assertFailsWith<IllegalStateException> { finalize.requireRunningAnchorEngine(engine) }
        coVerify(exactly = 0) { engine.restartSyncSession() }

        statuses.value = Synchronizer.Status.SYNCING
        finalize.requireRunningAnchorEngine(engine)
    }

    @Test
    fun waitsForTheCurrentEngineBeforeArmingTheCommittedPlan() = runTest {
        val scheduler = mockk<MigrationScheduler>(relaxed = true)
        val statuses = MutableStateFlow(Synchronizer.Status.INITIALIZING)
        val engine = mockEngine(statuses = statuses)
        val engines = MutableStateFlow<Synchronizer?>(null)
        val pending = async { useCase(scheduler, engines = engines).arm() }
        runCurrent()

        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any()) }
        engines.value = engine
        runCurrent()
        coVerify(exactly = 0) { engine.restartSyncSession() }
        statuses.value = Synchronizer.Status.SYNCED
        pending.await()
        coVerifyOrder {
            engine.restartSyncSession()
            scheduler.scheduleAndAwait(any(), any())
        }
    }

    @Test
    fun anUnavailableEngineLeavesFinalizationRetryableWithoutAnUnboundedWait() = runTest {
        val scheduler = mockk<MigrationScheduler>(relaxed = true)
        val engines = MutableStateFlow<Synchronizer?>(null)

        assertFailsWith<IllegalStateException> {
            useCase(scheduler, engines = engines).arm()
        }
        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any()) }
    }

    @Test
    fun replacedEngineCannotEnqueueAfterSuspendingSdkRead() = runTest {
        val engine = mockEngine()
        val replacement = mockEngine()
        var actual = engine
        val scheduler = mockk<MigrationScheduler>(relaxed = true)
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { estimatedSecondsPerBlock() } coAnswers {
                actual = replacement
                75L
            }
        }

        assertFailsWith<IllegalStateException> {
            useCase(scheduler, engine, actual = { actual }).arm(sdk)
        }

        coVerify(exactly = 1) { engine.restartSyncSession() }
        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any()) }
    }

    @Test
    fun revokedOwnerCannotRestartEngine() = runTest {
        val engine = mockEngine()
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val scheduler = mockk<MigrationScheduler>(relaxed = true)

        assertFailsWith<IllegalStateException> {
            useCase(scheduler, engine).finalizeCommittedSchedule(schedule(), sdk, "owner", engine) { false }
        }

        coVerify(exactly = 0) { engine.restartSyncSession() }
        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any()) }
    }

    @Test
    fun `delay targets earliest step including preparations`() {
        val sched =
            MigrationSchedule(
                transfers =
                    listOf(
                        TransferProposal(
                            id = 4,
                            amountZatoshi = 1,
                            anchorHeight = 4219036,
                            nextExecutableAfterHeight = 4219108,
                            expiryHeight = 9_999_999
                        )
                    ),
                preparations =
                    listOf(
                        PreparationStep(
                            id = 1,
                            layer = 0,
                            index = 1,
                            broadcastHeight = 4219043,
                            dependsOn = emptyList()
                        )
                    ),
                estimatedDurationHours = 1,
                proposalHandle = 1,
            )
        val d =
            useCase().delayUntilFirstStep(
                sched,
                secondsPerBlock = 28,
                nu7ActivationHeight = null,
                tipHeight = 4219036
            )
        assertEquals((7 * 28).seconds, d) // 4219043-4219036 = 7 blocks
    }

    // ── NU7 characterization pins (MOB-2287): pre-NU7 behaviour at the 75 s/block rate. ──

    @Test
    fun `characterization pin of pre-NU7 75s - delay is block delta times 75 for a transfer-only schedule`() {
        // NU7: revisit - spans activation once helper is height-aware
        // schedule(): anchor 100, nextExecutableAfter 200 -> 100 blocks * 75 s.
        val d =
            useCase().delayUntilFirstStep(
                schedule(),
                secondsPerBlock = 75L,
                nu7ActivationHeight = null,
                tipHeight = 100L
            )
        assertEquals((100 * 75).seconds, d)
    }

    @Test
    fun `characterization pin of pre-NU7 75s - preparation before the first transfer wins`() {
        // NU7: revisit - spans activation once helper is height-aware
        val sched =
            schedule().copy(
                preparations =
                    listOf(
                        PreparationStep(id = 1, layer = 0, index = 0, broadcastHeight = 110L, dependsOn = emptyList())
                    )
            )
        val d =
            useCase().delayUntilFirstStep(
                sched,
                secondsPerBlock = 75L,
                nu7ActivationHeight = null,
                tipHeight = 100L
            )
        assertEquals((10 * 75).seconds, d)
    }

    @Test
    fun `characterization pin of pre-NU7 75s - earliest step already due yields zero delay`() {
        // NU7: revisit - spans activation once helper is height-aware
        val d =
            useCase().delayUntilFirstStep(
                schedule(),
                secondsPerBlock = 75L,
                nu7ActivationHeight = null,
                tipHeight = 250L
            )
        assertEquals(0.seconds, d)
    }

    @Test
    fun `characterization pin of pre-NU7 75s - empty schedule yields zero delay`() {
        val empty = MigrationSchedule(transfers = emptyList(), estimatedDurationHours = 0, proposalHandle = 0L)
        assertEquals(
            0.seconds,
            useCase().delayUntilFirstStep(
                empty,
                secondsPerBlock = 75L,
                nu7ActivationHeight = null,
                tipHeight = 0L
            )
        )
    }

    @Test
    fun `NU7 - delay splits at the activation height`() {
        // schedule(): anchor 100, first step at 200. Activation at 140: 39 blocks at 75 s, 61 at 25 s.
        val d =
            useCase().delayUntilFirstStep(
                schedule(),
                secondsPerBlock = 75L,
                tipHeight = 100L,
                nu7ActivationHeight = 140L,
            )
        assertEquals((39 * 75 + 61 * 25).seconds, d)
    }

    @Test
    fun `NU7 - a rate read past activation is not priced as a pre-NU7 rate for an anchor before it`() {
        // schedule(): anchor 100, first step at 200. Activation at 150, rate 25 s measured at the tip 160 (post-NU7).
        // Blocks 101..149 are pre-NU7 at 75 s, blocks 150..200 post-NU7 at 25 s.
        val d =
            useCase().delayUntilFirstStep(
                schedule(),
                secondsPerBlock = 25L,
                tipHeight = 100L,
                nu7ActivationHeight = 150L,
                rateHeight = 160L,
            )
        assertEquals((49 * 75 + 51 * 25).seconds, d)
    }

    @Test
    fun `NU7 - delay after activation uses the post-NU7 rate`() {
        val d =
            useCase().delayUntilFirstStep(
                schedule(),
                secondsPerBlock = 25L,
                tipHeight = 100L,
                nu7ActivationHeight = 50L,
            )
        assertEquals((100 * 25).seconds, d)
    }
}
