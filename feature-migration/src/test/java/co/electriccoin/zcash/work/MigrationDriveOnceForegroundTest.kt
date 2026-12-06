package co.electriccoin.zcash.work

import co.electriccoin.zcash.ui.common.usecase.fixtureSubmissionTransport
import cash.z.ecc.android.sdk.CloseableSynchronizer
import cash.z.ecc.android.sdk.MigrationAdvanceResult
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.TransferAttemptOutcome
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.TransferResult
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.migrationRecoveryStorage
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.repository.MigrationTransferStateRepository
import co.electriccoin.zcash.ui.common.usecase.MigrationSubmissionTransport
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationDecisionBoundaryTest {
    @Test
    fun supersededDecisionNotifiesOnceAtEveryBroadcastReadBoundary() = runTest {
        val owner = "superseded-recovery"
        val broadcast = MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(7), null)
        val replan = MigrationAdvanceResult(MigrationAdvanceStep.Replan, null)
        for (priorReads in 0..2) {
            val notifier = mockk<MigrationNotifier>(relaxed = true)
            val readouts = mockk<MigrationTransferStateRepository>(relaxed = true)
            val sdk = mockk<OrchardMigrationSdk> {
                coEvery { nextStep() } returnsMany (List(priorReads) { broadcast } + listOf(replan, null))
                val crossing = MigrationTransferState(
                    id = 7, isTransfer = true, isSent = false, isProved = true,
                    scheduledHeight = 10L, anchorBoundaryHeight = 5L,
                )
                coEvery { getMigrationTransferStates() } returns MigrationTransferStates(listOf(crossing), 20L)
                coEvery { estimatedChainTip() } returns 20L
                coEvery { estimatedSecondsPerBlock() } returns 75L
                every { nu7ActivationHeight } returns null
                coEvery { privacySyncBufferDuration() } returns 15.seconds
                coEvery { executeNextPendingTransfer(any(), true) } returns TransferAttemptOutcome.AwaitingProof(7)
            }
            val sync = mockk<Synchronizer> {
                every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
            }
            val drive = drive(sync, notifier, readouts, submissionSdk = sdk)

            assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
            verify(exactly = 1) { notifier.notifyRetiredPlan(owner) }
            verify(exactly = 1) { readouts.clear(owner) }
            coVerify(exactly = priorReads + 1) { sdk.nextStep() }
            coVerify(exactly = if (priorReads == 2) 1 else 0) { sdk.executeNextPendingTransfer(any(), true) }
        }
    }

    @Test
    fun cancellationCannotDropAnAcknowledgedReplanBeforeInvalidatingItsReadout() = runTest {
        val entered = CompletableDeferred<Unit>()
        val nativeDecision = CompletableDeferred<MigrationAdvanceResult>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { nextStep() } coAnswers {
                entered.complete(Unit)
                nativeDecision.await()
            }
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val readouts = mockk<MigrationTransferStateRepository>(relaxed = true)
        val drive = drive(mockk(), notifier, readouts)
        val owner = "canceled-decision"
        val work = launch { drive.run(sdk, owner) }
        entered.await()
        work.cancel()
        nativeDecision.complete(MigrationAdvanceResult(MigrationAdvanceStep.Replan, null))
        work.join()

        verify(exactly = 1) { notifier.notifyRetiredPlan(owner) }
        verify(exactly = 1) { readouts.clear(owner) }
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun walletWideSyncRejectionDoesNotStampNetworkActivityOrEnterProof() = runTest {
        val refusals = listOf(
            Synchronizer.SyncBurstResult.PRIVACY_BLOCKED,
            Synchronizer.SyncBurstResult.UNAVAILABLE,
        )
        for (rejection in refusals) {
            val sync = mockk<Synchronizer> { coEvery { syncToTip(any()) } returns rejection }
            val sdk = mockk<OrchardMigrationSdk> {
                coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Reevaluate, null)
                coEvery { isSyncBlocked() } returns flowOf(false)
            }
            val activity = mockk<LastNetworkActivityStorageProvider>()
            val drive = drive(sync, mockk(), mockk(), activity, submissionSdk = sdk)

            assertIs<DriveOnceResult.NextWake>(drive.run(sdk, "rejected-sync"))
            coVerify(exactly = 1) { sync.syncToTip(any()) }
            coVerify(exactly = 0) { activity.stampNow() }
            coVerify(exactly = 0) { sdk.finalizeReadyTransfers() }
            coVerify(exactly = 0) { sdk.reconcileInvalidations() }
            coVerify(exactly = 1) { sdk.nextStep() }
        }
    }

    @Test
    fun migrationSyncWaitsForTransportAndUsesTheSdkResolvedInsideTheLease() = runTest {
        val currentEngine = mockk<Synchronizer> {
            coEvery { syncToTip(any()) } returns Synchronizer.SyncBurstResult.UNAVAILABLE
        }
        val priorSdk = mockk<OrchardMigrationSdk> {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Reevaluate, null)
        }
        val currentSdk = mockk<OrchardMigrationSdk> {
            coEvery { isSyncBlocked() } returns flowOf(false)
        }
        var leaseAvailable = false
        var engineRetired = false
        val transport = mockk<WalletTransportAccess> {
            coEvery { withStableEndpoint<DriveOnceResult?>(any()) } coAnswers {
                if (leaseAvailable) firstArg<suspend () -> DriveOnceResult?>()() else null
            }
            every { isRetired(currentEngine) } answers { engineRetired }
        }
        val activity = mockk<LastNetworkActivityStorageProvider>()
        val drive = drive(currentEngine, mockk(), mockk(), activity,
            transport = MigrationSubmissionTransport(transport) { currentSdk })

        assertIs<DriveOnceResult.NextWake>(drive.run(priorSdk, "transport-sync"))
        coVerify(exactly = 0) { currentSdk.isSyncBlocked() }
        leaseAvailable = true
        engineRetired = true
        assertIs<DriveOnceResult.NextWake>(drive.run(priorSdk, "transport-sync"))
        coVerify(exactly = 0) { currentEngine.syncToTip(any()) }
        engineRetired = false
        assertIs<DriveOnceResult.NextWake>(drive.run(priorSdk, "transport-sync"))
        coVerify(exactly = 1) { currentEngine.syncToTip(any()) }
        coVerify(exactly = 0) { priorSdk.isSyncBlocked() }
        coVerify(exactly = 1) { currentSdk.isSyncBlocked() }
        coVerify(exactly = 0) { activity.stampNow() }
        coVerify(exactly = 0) { currentSdk.finalizeReadyTransfers() }
    }

    @Test
    fun retirementClearsTheOldTorHoldAndAcceptedSubmissionInvalidatesTheOwnerReadout() = runTest {
        val owner = "retired-held-plan"
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val readouts = mockk<MigrationTransferStateRepository>(relaxed = true)
        val activity = mockk<LastNetworkActivityStorageProvider>(relaxed = true)
        val pending = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { readRecovery(owner) } returns MigrationBroadcastRecovery.legacy
            coEvery { readRecovery("other-owner") } returns MigrationBroadcastRecovery.legacy
        }
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Replan, null)
        }
        val drive = drive(mockk(), notifier, readouts, activity, pendingTorFailure = pending)

        assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
        coVerify(exactly = 1) { pending.retireRecovery(owner) }
        verify(exactly = 1) { readouts.clear(owner) }
        verify(exactly = 1) { notifier.notifyRetiredPlan(owner) }
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }

        val originalRequest = MigrationDriveOnce.captureRecoveryPlan("other-owner")
        val unrelatedRequest = MigrationDriveOnce.captureRecoveryPlan(owner)
        val outcome = TransferAttemptOutcome.Executed(TransferResult.Success(TransactionId.new(ByteArray(32))))
        val held = MigrationBroadcastRecovery.begin(
            MigrationTransferState(
                id = 7, isTransfer = true, isSent = false, isProved = true,
                scheduledHeight = 100, anchorBoundaryHeight = null,
            ),
        )
        coEvery { pending.readRecovery("other-owner") } returns held
        assertTrue(drive.verifyAcknowledgedBroadcast(sdk, outcome, null))
        drive.recordCrossingOutcome("other-owner", outcome, held, recoveryResolved = true)
        assertFalse(originalRequest())
        assertTrue(unrelatedRequest())
        coVerify(exactly = 1) { pending.writeRecovery("other-owner", null) }
        verify(exactly = 1) { notifier.cancelTorFailure("other-owner") }
        verify(exactly = 1) { readouts.clear("other-owner") }
        verify(exactly = 1) { readouts.clear(owner) }
        coVerify(exactly = 1) { activity.stampNow() }
    }

    @Test
    fun startingANewPlanRetiresTheOwnersActiveRecovery() = runTest {
        val pending = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true)
        val drive = drive(mockk(), mockk(), mockk(), pendingTorFailure = pending)

        drive.clearRetiredPlanReminder("retired-plan")

        coVerify(exactly = 1) { pending.retireRecovery("retired-plan") }
        coVerify(exactly = 0) { pending.writeRecovery(any(), any()) }
    }

    @Test
    fun anUpgradeCancellationClearsOnlyTheRetiredOwnersHold() = runTest {
        val owner = "upgrade-retirement"
        val pending = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { readRecovery(owner) } returns MigrationBroadcastRecovery.legacy
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } returns
                MigrationAdvanceResult(MigrationAdvanceStep.InterruptedByNetworkUpgrade(2_000_000L), null)
        }
        val readouts = mockk<MigrationTransferStateRepository>(relaxed = true)
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val drive = drive(mockk(), notifier, readouts, pendingTorFailure = pending)

        assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
        coVerify(exactly = 1) { sdk.cancelMigrationRun() }
        coVerify(exactly = 1) { pending.retireRecovery(owner) }
        verify(exactly = 1) { notifier.cancelTorFailure(owner) }
        verify(exactly = 1) { readouts.clear(owner) }
    }

    private fun drive(
        sync: Synchronizer,
        notifier: MigrationNotifier,
        readouts: MigrationTransferStateRepository,
        activity: LastNetworkActivityStorageProvider = mockk {
            coEvery { get() } returns Instant.EPOCH
            every { latestObserved } returns null
        },
        submissionSdk: OrchardMigrationSdk? = null,
        pendingTorFailure: PendingMigrationTorFailureStorageProvider = noSavedRecovery(),
        transport: MigrationSubmissionTransport = fixtureSubmissionTransport { submissionSdk },
    ) = MigrationDriveOnce(
        applicationContext = mockk(relaxed = true),
        migrationNotifier = notifier,
        isMigrationTorEnabledStorageProvider = mockk { coEvery { this@mockk.get(any<String>()) } returns true },
        pendingMigrationTorFailureStorageProvider = pendingTorFailure,
        synchronizerProvider = mockk {
            every { synchronizer } returns MutableStateFlow(sync)
            every { isCurrentEngine(sync) } returns true
            every { hasRecordedSync(sync) } returns true
        },
        lastNetworkActivity = activity,
        migrationUpgradeNotice = mockk(relaxed = true),
        resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
        migrationTransferStateRepository = readouts,
        submissionTransport = transport,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationDriveOnceForegroundTest {
    @Test
    fun theSdkPauseIsNotUsedToCreateANetworkQuietWindow() = runTest {
        val transport = mockk<CloseableSynchronizer>(relaxed = true) {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCING)
        }
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(7), null)
            coEvery { getMigrationTransferStates() } returns null
            coEvery { estimatedChainTip() } returns 20L
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(relaxed = true),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(transport)
                every { isCurrentEngine(transport) } returns true
            },
            lastNetworkActivity = mockk {
                coEvery { get() } returns Instant.EPOCH
                every { latestObserved } returns null
            },
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertEquals(DriveOnceResult.NextWake(15.seconds), drive.run(sdk, "quiet-window-owner"))
        verify(exactly = 0) { transport.pause() }
        verify(exactly = 0) { transport.resume() }
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun synchronizationDuringTransportPreparationIsRecheckedBeforeNativeSubmission() = runTest {
        val status = MutableStateFlow(Synchronizer.Status.SYNCED)
        val sync = mockk<Synchronizer> { every { this@mockk.status } returns status }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(7), null)
            coEvery { getMigrationTransferStates() } returns null
            coEvery { estimatedChainTip() } returns 20L
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(relaxed = true),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk {
                coEvery { this@mockk.get("transport-owner") } coAnswers {
                    status.value = Synchronizer.Status.SYNCING
                    true
                }
            },
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(sync)
                every { isCurrentEngine(sync) } returns true
                every { hasRecordedSync(sync) } returns true
            },
            lastNetworkActivity = mockk {
                coEvery { get() } returns Instant.EPOCH
                every { latestObserved } returns null
            },
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertIs<DriveOnceResult.NextWake>(drive.run(sdk, "transport-owner"))
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun directBroadcastRechecksTheQuietWindowAfterReadingRetiredHistory() = runTest {
        val owner = "direct-journal-owner"
        val status = MutableStateFlow(Synchronizer.Status.SYNCED)
        val sync = mockk<Synchronizer> { every { this@mockk.status } returns status }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(7), null)
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val reading = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val pending = noSavedRecovery().apply {
            coEvery { retiredTransfers(owner) } coAnswers {
                reading.complete(Unit)
                returned.await()
                emptySet()
            }
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(relaxed = true),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk { coEvery { this@mockk.get(owner) } returns false },
            pendingMigrationTorFailureStorageProvider = pending,
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(sync)
                every { isCurrentEngine(sync) } returns true
                every { hasRecordedSync(sync) } returns true
            },
            lastNetworkActivity = mockk {
                coEvery { get() } returns Instant.EPOCH
                every { latestObserved } returns null
            },
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )
        val scheduled = async { drive.run(sdk, owner) }
        reading.await()
        status.value = Synchronizer.Status.SYNCING
        returned.complete(Unit)

        assertIs<DriveOnceResult.NextWake>(scheduled.await())
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun aNamedPreparationCannotExemptTheSdkFromTheQuietWindow() = runTest {
        val sync = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCING)
        }
        val preparation = MigrationTransferState(
            id = 7, isTransfer = false, isSent = false, isProved = true,
            scheduledHeight = 10L, anchorBoundaryHeight = null,
        )
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } returns MigrationTransferStates(listOf(preparation), 20L)
            coEvery { estimatedChainTip() } returns 20L
            coEvery { estimatedSecondsPerBlock() } returns 75L
            coEvery { privacySyncBufferDuration() } returns 15.seconds
            coEvery { executeNextPendingTransfer(any(), true) } returns TransferAttemptOutcome.AwaitingProof(7L)
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(relaxed = true),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk(relaxed = true),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(sync)
                every { isCurrentEngine(sync) } returns true
            },
            lastNetworkActivity = mockk(relaxed = true),
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )
        val named = MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(7), null)
        val replaced = MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(8), null)
        coEvery { sdk.nextStep() } returnsMany listOf(named, replaced, replaced)
        assertIs<DriveOnceResult.NextWake>(drive.run(sdk, "replace-preparation"))
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), true) }

        coEvery { sdk.nextStep() } returns named
        assertIs<DriveOnceResult.NextWake>(drive.run(sdk, "keep-preparation"))
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), true) }
    }

    @Test
    fun walletSyncStartingDuringTheQuietPeriodReadBlocksManualCrossing() = runTest {
        val status = MutableStateFlow(Synchronizer.Status.SYNCED)
        val sync = mockk<Synchronizer> { every { this@mockk.status } returns status }
        val activity = mockk<LastNetworkActivityStorageProvider> {
            coEvery { get() } coAnswers {
                status.value = Synchronizer.Status.SYNCING
                null
            }
            every { latestObserved } returns null
        }
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(sync)
                every { isCurrentEngine(sync) } returns true
            },
            lastNetworkActivity = activity,
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk(),
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertFalse(drive.mayBroadcastCrossing(sdk))
    }

    @Test
    fun aSyncRecordedDuringTheStatusReadKeepsManualCrossingInTheQuietWindow() = runTest {
        val started = CompletableDeferred<Unit>()
        val idle = CompletableDeferred<Unit>()
        val transport = mockk<Synchronizer> {
            every { status } returns flow {
                started.complete(Unit)
                idle.await()
                emit(Synchronizer.Status.SYNCED)
            }
        }
        var latest: Instant? = null
        val activity = mockk<LastNetworkActivityStorageProvider> {
            coEvery { get() } returns Instant.EPOCH
            every { latestObserved } answers { latest }
        }
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(transport)
                every { isCurrentEngine(transport) } returns true
                every { hasRecordedSync(transport) } returns true
            },
            lastNetworkActivity = activity,
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk(),
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )
        val admitted = async { drive.mayBroadcastCrossing(sdk) }

        started.await()
        latest = Instant.now()
        idle.complete(Unit)

        assertFalse(admitted.await())
    }

    @Test
    fun aSyncedStatusWithoutItsObservationCannotAdmitACrossing() = runTest {
        val sync = mockk<Synchronizer> { every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED) }
        val activity = mockk<LastNetworkActivityStorageProvider> {
            coEvery { get() } returns Instant.EPOCH
            every { latestObserved } returns null
        }
        var recorded = false
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(sync)
                every { isCurrentEngine(sync) } returns true
                every { hasRecordedSync(sync) } answers { recorded }
            },
            lastNetworkActivity = activity,
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk(),
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertFalse(drive.mayBroadcastCrossing(sdk))
        recorded = true
        assertTrue(drive.mayBroadcastCrossing(sdk))
    }

    @Test
    fun aMissingOrRetiredProjectionCannotEstablishTheQuietWindow() = runTest {
        val retired = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.STOPPED)
        }
        val replacementStatus = MutableStateFlow(Synchronizer.Status.SYNCING)
        val replacement = mockk<Synchronizer> { every { status } returns replacementStatus }
        val projection = MutableStateFlow<Synchronizer?>(retired)
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk {
                every { synchronizer } returns projection
                every { isCurrentEngine(any()) } answers { firstArg<Synchronizer>() === replacement }
            },
            lastNetworkActivity = mockk {
                coEvery { get() } returns Instant.EPOCH
                every { latestObserved } returns null
            },
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk(),
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertFalse(drive.mayBroadcastCrossing(sdk))
        projection.value = null
        assertFalse(drive.mayBroadcastCrossing(sdk))
        projection.value = replacement
        assertFalse(drive.mayBroadcastCrossing(sdk))
        replacementStatus.value = Synchronizer.Status.STOPPED
        assertTrue(drive.mayBroadcastCrossing(sdk))
    }

    @Test
    fun aFailedNativeSyncBurstRecordsNetworkActivity() = runTest {
        val sync = mockk<Synchronizer> {
            coEvery { syncToTip(any()) } throws IOException("Synthetic sync failure")
        }
        val activity = mockk<LastNetworkActivityStorageProvider>(relaxed = true)
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Reevaluate, null)
            coEvery { isSyncBlocked() } returns flowOf(false)
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(sync)
                every { isCurrentEngine(sync) } returns true
            },
            lastNetworkActivity = activity,
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertFailsWith<IOException> { drive.run(sdk, "sync-burst-owner") }
        coVerify(exactly = 1) { activity.stampNow() }
        coVerify(exactly = 0) { sdk.finalizeReadyTransfers() }
    }

    @Test
    fun currentEngineWithdrawalDoesNotReenterNativeMigration() = runTest {
        for (point in WithdrawalPoint.entries) {
            assertWithdrawalDefersNativeWork(point)
        }
    }

    private enum class WithdrawalPoint(
        val proofCalls: Int = 0,
        val decisionCalls: Int = 1,
        val replanNotices: Int = 0,
        val result: DriveOnceResult = DriveOnceResult.NextWake(30.seconds),
    ) {
        START,
        PRIVACY,
        UNREADABLE_PRIVACY,
        SYNC,
        RECONCILED(proofCalls = 1),
        INVALIDATED(proofCalls = 1),
        NEXT_STEP(proofCalls = 1, decisionCalls = 2),
        WAKE_READOUT(proofCalls = 1, decisionCalls = 2),
        REPLAN(proofCalls = 1, decisionCalls = 2, replanNotices = 1, result = DriveOnceResult.Terminal),
    }

    private suspend fun assertWithdrawalDefersNativeWork(point: WithdrawalPoint) {
        val projection = MutableStateFlow<Synchronizer?>(null)
        var decisions = 0
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } coAnswers {
                val decision = when {
                    ++decisions != 2 -> MigrationAdvanceStep.Reevaluate
                    point == WithdrawalPoint.REPLAN -> {
                        projection.value = null
                        MigrationAdvanceStep.Replan
                    }
                    else -> {
                        if (point == WithdrawalPoint.NEXT_STEP) projection.value = null
                        MigrationAdvanceStep.Reevaluate
                    }
                }
                MigrationAdvanceResult(decision, null)
            }
            coEvery { isSyncBlocked() } coAnswers {
                if (point == WithdrawalPoint.PRIVACY) projection.value = null
                if (point == WithdrawalPoint.UNREADABLE_PRIVACY) {
                    flow { awaitCancellation() }
                } else {
                    flowOf(point == WithdrawalPoint.PRIVACY)
                }
            }
            coEvery { reconcileInvalidations() } coAnswers {
                if (point in setOf(WithdrawalPoint.RECONCILED, WithdrawalPoint.INVALIDATED)) projection.value = null
                point == WithdrawalPoint.INVALIDATED
            }
            coEvery { getMigrationTransferStates() } coAnswers {
                if (point == WithdrawalPoint.WAKE_READOUT) projection.value = null
                null
            }
        }
        val sync = mockk<Synchronizer> {
            coEvery { syncToTip(any()) } coAnswers {
                if (point == WithdrawalPoint.SYNC) projection.value = null
                Synchronizer.SyncBurstResult.SYNCED_TO_TIP
            }
        }
        if (point != WithdrawalPoint.START) projection.value = sync
        val synchronizer = mockk<co.electriccoin.zcash.ui.common.provider.SynchronizerProvider> {
            every { this@mockk.synchronizer } returns projection
            every { isCurrentEngine(sync) } answers { projection.value === sync }
            coEvery { getSynchronizerOrNull() } coAnswers { awaitCancellation() }
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val drive = MigrationDriveOnce(
            applicationContext = mockk(),
            migrationNotifier = notifier,
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = synchronizer,
            lastNetworkActivity = mockk(relaxed = true),
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertEquals(point.result, drive.run(sdk, "cold-sync-burst-owner"))
        verify(exactly = point.replanNotices) { notifier.notifyRetiredPlan("cold-sync-burst-owner") }
        drive.awaitIdle()
        coVerify(exactly = 0) { synchronizer.getSynchronizerOrNull() }
        coVerify(exactly = point.proofCalls) { sdk.finalizeReadyTransfers() }
        coVerify(exactly = point.decisionCalls) { sdk.nextStep() }
    }

    @Test
    fun resetDrainsAnEnteredForegroundMutationAndRefusesNewWork() = runTest {
        val pending = MutableStateFlow(false)
        val reset = mockk<ResetProgressStore> { every { isPending } returns pending }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(),
            migrationNotifier = mockk(),
            isMigrationTorEnabledStorageProvider = mockk(),
            pendingMigrationTorFailureStorageProvider = noSavedRecovery(),
            synchronizerProvider = mockk(),
            lastNetworkActivity = mockk(),
            migrationUpgradeNotice = mockk(),
            resetProgress = reset,
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { null },
        )
        val entered = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val operation = launch {
            drive.withExclusiveAccess("foreground-fixture") {
                entered.complete(Unit)
                returned.await()
            }
        }
        runCurrent()
        assertTrue(entered.isCompleted)

        pending.value = true
        val resetDrain = launch { drive.awaitIdle() }
        runCurrent()
        assertFalse(resetDrain.isCompleted)
        assertNull(drive.withExclusiveAccess<Unit>("foreground-fixture") { error("A second operation was admitted") })

        returned.complete(Unit)
        operation.join()
        resetDrain.join()
        assertNull(drive.withExclusiveAccess<Unit>("foreground-fixture") { error("Work began during pending reset") })
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationBroadcastJournalTest {
    @Test
    fun successorArmsItsOwnRecoveryAndNeverExecutesTheRetiredTransfer() = runTest {
        val owner = "0000000000000000000000000000000c"
        val original = crossing(7)
        val successor = crossing(8)
        val prior = MigrationBroadcastRecovery.begin(original)
        val pending = migrationRecoveryStorage()
        pending.writeRecovery(owner, prior)
        val sync = mockk<Synchronizer>(relaxed = true) {
            every { status } returns MutableStateFlow(Synchronizer.Status.STOPPED)
        }
        var due = original
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } answers { MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(due.id), null) }
            coEvery { getMigrationTransferStates() } answers { MigrationTransferStates(listOf(due), 20L) }
            coEvery { privacySyncBufferDuration() } returns 15.seconds
            coEvery { executeNextPendingTransfer(any(), any()) } coAnswers {
                assertEquals(successor.id, pending.readRecovery(owner)?.transfer?.id)
                TransferAttemptOutcome.NothingDue
            }
        }
        val drive = torDrive(sync, sdk, pending, mockk(relaxed = true), useRealStorage = true)
        drive.clearRetiredPlanReminder(owner)

        drive.run(sdk, owner)
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        due = successor
        drive.run(sdk, owner)
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
        assertEquals(setOf(prior.transfer), pending.retiredTransfers(owner))
    }

    @Test
    fun explicitReplanWaitsForTheJournalToBeCleared() = runTest {
        val owner = "synthetic-retired-migration"
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val pending = mockk<PendingMigrationTorFailureStorageProvider> {
            coEvery { retireRecovery(owner) } throws IOException("Synthetic journal write failure")
        }
        val drive = torDrive(mockk(), mockk(), pending, notifier)

        assertFailsWith<IOException> { drive.recordRetiredPlan(owner, requireDurableClear = true) }
        verify(exactly = 0) { notifier.cancelTorFailure(owner) }

        coEvery { pending.retireRecovery(owner) } returns Unit
        drive.recordRetiredPlan(owner, requireDurableClear = true)
        coVerify(exactly = 2) { pending.retireRecovery(owner) }
        verify(exactly = 1) { notifier.cancelTorFailure(owner) }
    }

    @Test
    fun aTerminalTorFailureHoldsTheScheduledBroadcastAndAnAdmittedCrossingKeepsItsRoute() = runTest {
        val txId = TransactionId.new(ByteArray(32))
        val sync = mockk<Synchronizer>(relaxed = true) {
            every { status } returns MutableStateFlow(Synchronizer.Status.STOPPED)
        }
        val original = crossing(7)
        val successor = crossing(8)
        var scheduled = original
        var readout = MigrationTransferStates(listOf(original, successor), 20L)
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } answers {
                MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(scheduled.id), null)
            }
            coEvery { getMigrationTransferStates() } answers { readout }
            coEvery { privacySyncBufferDuration() } returns 15.seconds
            coEvery { executeNextPendingTransfer(any(), true) } answers {
                readout = MigrationTransferStates(
                    listOf(original.copy(isSent = true), successor.copy(isSent = true)), 20L,
                )
                TransferAttemptOutcome.Executed(TransferResult.Success(txId))
            }
        }
        val activity = mockk<LastNetworkActivityStorageProvider>(relaxed = true) {
            coEvery { get() } returns Instant.EPOCH
            every { latestObserved } returns null
        }
        val notifier = mockk<co.electriccoin.zcash.ui.common.provider.MigrationNotifier>(relaxed = true)
        var marker = MigrationBroadcastRecovery.begin(original).copy(submissionUncertain = false)
        val pending = mockk<PendingMigrationTorFailureStorageProvider> {
            coEvery { readRecovery("crossing-owner") } answers { marker }
            coEvery { retiredTransfers("crossing-owner") } returns emptySet()
            coEvery { writeRecovery("crossing-owner", null) } throws IOException("preference cleanup unavailable")
            coEvery { writeRecovery("crossing-owner", ofType(MigrationBroadcastRecovery::class)) } answers {
                marker = checkNotNull(secondArg())
            }
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk(relaxed = true),
            migrationNotifier = notifier,
            isMigrationTorEnabledStorageProvider = mockk { coEvery { this@mockk.get("crossing-owner") } returns true },
            pendingMigrationTorFailureStorageProvider = pending,
            synchronizerProvider = mockk {
                every { synchronizer } returns MutableStateFlow(sync)
                every { isCurrentEngine(sync) } returns true
                coEvery { getSynchronizerOrNull() } returns sync
            },
            lastNetworkActivity = activity,
            migrationUpgradeNotice = mockk(),
            resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
            migrationTransferStateRepository = mockk(relaxed = true),
            submissionTransport = fixtureSubmissionTransport { sdk },
        )

        assertEquals(DriveOnceResult.Terminal, drive.run(sdk, "crossing-owner"))
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), true) }
        coVerify(exactly = 0) { pending.writeRecovery(any(), any()) }

        readout = MigrationTransferStates(listOf(original.copy(isSent = true), successor), 20L)
        scheduled = successor
        assertIs<DriveOnceResult.NextWake>(drive.run(sdk, "crossing-owner"))
        coVerify(exactly = 1) {
            sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), true)
        }
        coVerify(exactly = 1) { activity.stampNow() }
        coVerify(exactly = 2) { pending.writeRecovery("crossing-owner", null) }
        assertTrue(marker.permitsRetry(successor))
        assertFalse(marker.permitsRetry(original))
        coVerify(exactly = 0) { sync.enhanceTransaction(txId) }
        verify(exactly = 0) { notifier.notifyMigrationComplete(any()) }
    }

    @Test
    fun torAttemptRequiresItsJournalAndTheNetworkErrorKeepsItUncertain() = runTest {
        val owner = "tor-journal-owner"
        val row = crossing(7)
        var written: MigrationBroadcastRecovery? = null
        var rejectWrites = true
        val pending = mockk<PendingMigrationTorFailureStorageProvider> {
            coEvery { readRecovery(owner) } answers { written }
            coEvery { writeRecovery(owner, any()) } answers {
                val record = secondArg<MigrationBroadcastRecovery?>()
                if (rejectWrites) throw IOException("storage unavailable")
                written = record
            }
        }
        val sync = mockk<Synchronizer>(relaxed = true) {
            every { status } returns MutableStateFlow(Synchronizer.Status.STOPPED)
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(row.id), null)
            coEvery { getMigrationTransferStates() } returns MigrationTransferStates(listOf(row), 20L)
            coEvery { privacySyncBufferDuration() } returns 15.seconds
            coEvery { executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), true) } answers {
                assertTrue(written?.permitsRetry(row) == true && written?.submissionUncertain == true)
                TransferAttemptOutcome.Executed(TransferResult.NetworkError(retryable = false, isTorFailure = true))
            }
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val drive = torDrive(sync, sdk, pending, notifier)

        assertFailsWith<IOException> { drive.run(sdk, owner) }
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }

        rejectWrites = false
        assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
        assertTrue(written?.submissionUncertain == true)
        verify(exactly = 1) { notifier.notifyMigrationTorFailure(owner) }

        val restoredDrive = torDrive(sync, sdk, pending, notifier)
        assertEquals(DriveOnceResult.Terminal, restoredDrive.run(sdk, owner))
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
        coVerify(exactly = 2) { pending.writeRecovery(owner, any()) }
    }

    @Test
    fun aLaterRetryResultCannotResolveAnEarlierPossiblySubmittedBroadcast() = runTest {
        val laterOutcomes = listOf(
            TransferAttemptOutcome.NothingDue,
            TransferAttemptOutcome.AwaitingProof(7),
            TransferAttemptOutcome.Executed(TransferResult.NetworkError(retryable = false, isTorFailure = false)),
        )
        for ((index, result) in laterOutcomes.withIndex()) {
            val owner = "uncertain-retry-$index"
            val row = crossing(7)
            var written: MigrationBroadcastRecovery? = null
            val pending = mockk<PendingMigrationTorFailureStorageProvider> {
                coEvery { readRecovery(owner) } answers { written }
                coEvery { writeRecovery(owner, any()) } answers { written = secondArg() }
            }
            val sync = mockk<Synchronizer> {
                every { status } returns MutableStateFlow(Synchronizer.Status.STOPPED)
            }
            val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
                coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(row.id), null)
                coEvery { getMigrationTransferStates() } returns MigrationTransferStates(listOf(row), 20L)
                coEvery { privacySyncBufferDuration() } returns 15.seconds
                coEvery { executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), true) } returnsMany listOf(
                    TransferAttemptOutcome.Executed(TransferResult.NetworkError(retryable = true, isTorFailure = true)),
                    result,
                )
            }
            val notifier = mockk<MigrationNotifier>(relaxed = true)
            val drive = torDrive(sync, sdk, pending, notifier)

            drive.run(sdk, owner)

            assertTrue(written?.permitsRetry(row) == true && written?.submissionUncertain == true)
            assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
            verify(exactly = 1) { notifier.notifyMigrationRecoveryRequired(owner) }
            coVerify(exactly = 2) { sdk.executeNextPendingTransfer(any(), any()) }
        }
    }

    @Test
    fun genericSuccessOnAnotherRowDoesNotResolveTheHeldTransfer() = runTest {
        val owner = "unconfirmed-broadcast-owner"
        val held = crossing(7)
        val other = crossing(8)
        var readout: MigrationTransferStates? = MigrationTransferStates(listOf(held, other), 20L)
        var recovery: MigrationBroadcastRecovery? = null
        val pending = mockk<PendingMigrationTorFailureStorageProvider> {
            coEvery { readRecovery(owner) } answers { recovery }
            coEvery { writeRecovery(owner, any()) } answers { recovery = secondArg() }
        }
        val sync = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.STOPPED)
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(held.id), null)
            coEvery { getMigrationTransferStates() } answers { readout }
            coEvery { privacySyncBufferDuration() } returns 15.seconds
            coEvery { executeNextPendingTransfer(any(), true) } answers {
                readout = MigrationTransferStates(listOf(held, other.copy(isSent = true)), 20L)
                TransferAttemptOutcome.Executed(TransferResult.Success(TransactionId.new(ByteArray(32))))
            }
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val drive = torDrive(sync, sdk, pending, notifier)

        assertIs<DriveOnceResult.NextWake>(drive.run(sdk, owner))
        assertTrue(recovery?.permitsRetry(held) == true && recovery?.submissionUncertain == true)
        coVerify(exactly = 0) { pending.writeRecovery(owner, null) }
        verify(exactly = 0) { notifier.notifyMigrationComplete(owner) }
        readout = null
        assertEquals(DriveOnceResult.NextWake(REARM_FLOOR), drive.run(sdk, owner))
        verify(exactly = 0) { notifier.notifyMigrationRecoveryRequired(owner) }
        readout = MigrationTransferStates(listOf(held, other.copy(isSent = true)), 20L)
        assertEquals(DriveOnceResult.Terminal, drive.run(sdk, owner))
        verify(exactly = 1) { notifier.notifyMigrationRecoveryRequired(owner) }
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun verificationTimeoutPreservesTheAcknowledgedBroadcastAndQuietWindow() = runTest {
        verifyAcknowledgementAfterInterruption(cancelParent = false)
    }

    @Test
    fun cancellingTheWorkerPreservesTheAcknowledgedBroadcastAndQuietWindow() = runTest {
        verifyAcknowledgementAfterInterruption(cancelParent = true)
    }

    private suspend fun TestScope.verifyAcknowledgementAfterInterruption(cancelParent: Boolean) {
        val owner = "broadcast-acknowledged-before-timeout"
        val held = crossing(7)
        var verifying = false
        val verifierStarted = CompletableDeferred<Unit>()
        var recovery: MigrationBroadcastRecovery? = null
        val pending = mockk<PendingMigrationTorFailureStorageProvider> {
            coEvery { readRecovery(owner) } answers { recovery }
            coEvery { writeRecovery(owner, any()) } answers { recovery = secondArg() }
        }
        val sync = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.STOPPED)
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(held.id), null)
            coEvery { getMigrationTransferStates() } coAnswers {
                if (verifying) {
                    verifying = false
                    verifierStarted.complete(Unit)
                    awaitCancellation()
                }
                MigrationTransferStates(listOf(held), 20L)
            }
            coEvery { privacySyncBufferDuration() } returns 15.seconds
            coEvery { executeNextPendingTransfer(any(), true) } answers {
                verifying = true
                TransferAttemptOutcome.Executed(TransferResult.Success(TransactionId.new(ByteArray(32))))
            }
        }
        val activity = mockk<LastNetworkActivityStorageProvider>(relaxed = true) {
            coEvery { get() } returns Instant.EPOCH
            every { latestObserved } returns null
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        val drive = torDrive(sync, sdk, pending, notifier, activity)

        val worker = async { drive.run(sdk, owner) }
        verifierStarted.await()
        if (cancelParent) {
            worker.cancel()
            worker.join()
            assertTrue(worker.isCancelled)
        } else {
            assertEquals(DriveOnceResult.NextWake(REARM_FLOOR), worker.await())
        }
        assertTrue(recovery?.permitsRetry(held) == true && recovery?.submissionUncertain == true)
        coVerify(exactly = 1) { activity.stampNow() }
        coVerify(exactly = 1) { sdk.executeNextPendingTransfer(any(), any()) }
    }

    @Test
    fun syncStartingWhileTheTorJournalIsWrittenDefersTheScheduledBroadcast() = runTest {
        val owner = "deferred-tor-owner"
        val row = crossing(7)
        val statusUpdates = MutableStateFlow(Synchronizer.Status.STOPPED)
        val sync = mockk<Synchronizer> { every { status } returns statusUpdates }
        val writeStarted = CompletableDeferred<Unit>()
        val completeWrite = CompletableDeferred<Unit>()
        var written: MigrationBroadcastRecovery? = null
        val pending = mockk<PendingMigrationTorFailureStorageProvider> {
            coEvery { readRecovery(owner) } answers { written }
            coEvery { writeRecovery(owner, any()) } coAnswers {
                val value = secondArg<MigrationBroadcastRecovery?>()
                if (value != null) {
                    writeStarted.complete(Unit)
                    completeWrite.await()
                }
                written = value
            }
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(row.id), null)
            coEvery { getMigrationTransferStates() } returns MigrationTransferStates(listOf(row), 20L)
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val drive = torDrive(sync, sdk, pending, mockk(relaxed = true))
        val outcome = async { drive.run(sdk, owner) }

        writeStarted.await()
        statusUpdates.value = Synchronizer.Status.SYNCING
        completeWrite.complete(Unit)

        assertIs<DriveOnceResult.NextWake>(outcome.await())
        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        assertNull(written)
    }

    @Test
    fun cancellationAfterTheJournalCommitClearsAnUnsubmittedBroadcast() = runTest {
        val owner = "canceled-tor-owner"
        val row = crossing(7)
        val sync = mockk<Synchronizer> {
            every { status } returns MutableStateFlow(Synchronizer.Status.STOPPED)
        }
        val persisted = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        var written: MigrationBroadcastRecovery? = null
        val pending = mockk<PendingMigrationTorFailureStorageProvider> {
            coEvery { readRecovery(owner) } answers { written }
            coEvery { writeRecovery(owner, any()) } coAnswers {
                written = secondArg<MigrationBroadcastRecovery?>()
                if (written != null) {
                    persisted.complete(Unit)
                    finishWrite.await()
                }
            }
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { nextStep() } returns MigrationAdvanceResult(MigrationAdvanceStep.Broadcast(row.id), null)
            coEvery { getMigrationTransferStates() } returns MigrationTransferStates(listOf(row), 20L)
            coEvery { privacySyncBufferDuration() } returns 15.seconds
        }
        val drive = torDrive(sync, sdk, pending, mockk(relaxed = true))
        val work = launch { drive.run(sdk, owner) }

        persisted.await()
        work.cancel()
        finishWrite.complete(Unit)
        work.join()

        coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), any()) }
        assertNull(written)
    }

    private fun torDrive(
        synchronizer: Synchronizer,
        sdk: OrchardMigrationSdk,
        pending: PendingMigrationTorFailureStorageProvider,
        notifier: MigrationNotifier,
        activity: LastNetworkActivityStorageProvider = mockk {
            coEvery { get() } returns Instant.EPOCH
            every { latestObserved } returns null
        },
        useRealStorage: Boolean = false,
    ) = MigrationDriveOnce(
        applicationContext = mockk(relaxed = true),
        migrationNotifier = notifier,
        isMigrationTorEnabledStorageProvider = mockk { coEvery { this@mockk.get(any<String>()) } returns true },
        pendingMigrationTorFailureStorageProvider = pending,
        synchronizerProvider = mockk {
            every { this@mockk.synchronizer } returns MutableStateFlow(synchronizer)
            every { isCurrentEngine(synchronizer) } returns true
        },
        lastNetworkActivity = activity,
        migrationUpgradeNotice = mockk(),
        resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
        migrationTransferStateRepository = mockk(relaxed = true),
        submissionTransport = fixtureSubmissionTransport { sdk },
    ).also {
        if (!useRealStorage) coEvery { pending.retiredTransfers(any()) } returns emptySet()
    }

    private fun crossing(id: Long) = MigrationTransferState(
        id = id,
        isTransfer = true,
        isSent = false,
        isProved = true,
        scheduledHeight = 10L,
        anchorBoundaryHeight = 5L,
        ready = true,
        action = MigrationNextAction.BROADCAST,
    )
}

private fun noSavedRecovery(): PendingMigrationTorFailureStorageProvider =
    mockk(relaxed = true) { coEvery { readRecovery(any()) } returns null }

internal fun migrationReviewDrive(storage: PendingMigrationTorFailureStorageProvider): MigrationDriveOnce =
    MigrationDriveOnce(
        applicationContext = mockk(),
        migrationNotifier = mockk(relaxed = true),
        isMigrationTorEnabledStorageProvider = mockk(),
        pendingMigrationTorFailureStorageProvider = storage,
        synchronizerProvider = mockk(),
        lastNetworkActivity = mockk(),
        migrationUpgradeNotice = mockk(),
        resetProgress = mockk { every { isPending } returns MutableStateFlow(false) },
        migrationTransferStateRepository = mockk(relaxed = true),
        submissionTransport = fixtureSubmissionTransport { null },
    )
